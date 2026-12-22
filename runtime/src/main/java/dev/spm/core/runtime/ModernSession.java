package dev.spm.core.runtime;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.cpm.ModernAnimation;
import dev.spm.core.format.cpm.ModernAnimation.*;
import dev.spm.core.format.cpm.ModernEffectPlan;
import java.util.*;

/**
 * Per-instance Modern (tom5454 CPM) animation session. Values are evaluated against the authored
 * bind pose in a local buffer and committed only when every enabled trigger succeeded; a failure
 * keeps the previous complete frame. One instance owns its own timing and state.
 */
public final class ModernSession implements AutoCloseable {
    /** The committed bone pose. Model-level render effects are exposed by {@link #effects()}. */
    public record Frame(BonePose pose) {}

    private final ModelAsset.Lease lease;
    private final ResourceBudget.Reservation credits;
    private final Registry registry;
    private final Skeleton rig;
    private final BonePose authored;
    private final ModernEffectOutput effectOutput;
    private final Map<String,Integer> boneNames = new HashMap<>();
    private final Map<Integer,Integer> cubeBones = new HashMap<>();
    private final boolean[] canRecolor;
    private record CopyRule(int fromCube,int toCube,int mask,double multiply) {}
    private final List<CopyRule> copyRules = new ArrayList<>();
    private final Map<Integer,Trigger> triggersById = new HashMap<>();
    /** Ordinary animations per registered trigger; a staged main trigger keeps its own animations here. */
    private final Map<Integer,List<Animation>> ordinaryAnimations = new HashMap<>();
    /** One entry per registry.staged() slot; a null main trigger is never requested. */
    private final List<Trigger> stagedMains = new ArrayList<>();
    private final List<List<StageEntry>> setupTemplates = new ArrayList<>();
    private final List<List<StageEntry>> playTemplates = new ArrayList<>();
    private final List<List<StageEntry>> finishTemplates = new ArrayList<>();
    /** Upstream AnimationHandler.currentAnimations, keyed by animation identity and retained across frames. */
    private final List<OrdinaryRun> active = new ArrayList<>();
    /** Upstream StagedAnimation state, one live group per staged list slot. */
    private final Map<Integer,StageRun> stagedRuns = new LinkedHashMap<>();
    private Frame frame;
    private ModernEffectOutput currentEffects;
    private long lastTick = Long.MIN_VALUE;
    private double lastPartial = -1;
    private boolean closed;
    private record NextAnim(Animation animation, Trigger trigger) {}
    private record Write(Animation animation, double timeMillis, int priority) {}
    private enum Stage { SETUP, PLAY, FINISH }
    private record StageSpec(Animation animation, Trigger trigger, Stage stage, boolean mustFinish) {}

    private final class OrdinaryRun {
        final Animation animation;
        final Trigger trigger;
        final double startMillis;
        double lastFrame;
        boolean loop, finished, mustFinish;
        OrdinaryRun(NextAnim next, double startMillis) {
            this.animation = next.animation();
            this.trigger = next.trigger();
            this.startMillis = startMillis;
            this.loop = effectiveLoop(trigger);
            this.mustFinish = effectiveMustFinish(trigger);
        }
        /** Ordinary Animation.checkAndUpdateRemove always answers true; a mustFinish outer trigger waits for finished. */
        boolean checkAndUpdateRemove() {
            if (mustFinish) {
                loop = false;
                return finished;
            }
            return true;
        }
    }

    private static final class StageEntry {
        final StageSpec spec;
        double offset, lastFrame;
        boolean finished;
        StageEntry(StageSpec spec) { this.spec = spec; }
    }

    private static final class StageRun {
        Stage stage;
        final double startMillis;
        final List<StageEntry> pre = new ArrayList<>(), play = new ArrayList<>(), post = new ArrayList<>();
        StageRun(double startMillis, Stage stage, List<StageEntry> pre, List<StageEntry> play, List<StageEntry> post) {
            this.startMillis = startMillis;
            this.stage = stage;
            this.pre.addAll(pre); this.play.addAll(play); this.post.addAll(post);
        }
    }
    public ModernSession(ModelAsset asset, ResourceBudget budget) {
        lease = asset.acquire();
        try {
            var doc = lease.document();
            if (!doc.sourceFormat().equals("cpm-modern"))
                throw new IllegalArgumentException("Expected Modern");
            if (doc.metadata().get("animations") instanceof JsonObject animations)
                registry = ModernAnimation.parse(animations);
            else registry = new Registry(List.of(), List.of(), new int[0], 0, 0, "");
            rig = doc.skeleton();
            for (int i = 0; i < rig.boneCount(); i++) boneNames.put(rig.names().get(i), i);
            // Binary and project adapters name one bone per cube; upstream cube ids start at 10.
            for (int id = 10; id < 10 + 4096; id++) {
                Integer bone = boneNames.get("cube/" + (id - 10));
                if (bone == null) break;
                cubeBones.put(id, bone);
            }
            canRecolor = new boolean[rig.boneCount()];
            readCopyRules(doc);
            authored = applyRenderEffects(doc);
            effectOutput = readEffectOutput(doc);
            buildPlaybackTables();
            long charge = 4096L + rig.boneCount() * 512L + registry.animations().size() * 256L;
            credits = budget.reserve(charge);
            try { frame = new Frame(authored); currentEffects = effectOutput; }
            catch (RuntimeException | Error e) { credits.close(); throw e; }
        } catch (RuntimeException | Error e) { lease.close(); throw e; }
    }

    /**
     * Strict plan parse with a safe fallback: a missing renderEffects holder is an empty plan;
     * a malformed holder/declaration yields the empty output instead of rejecting a model whose
     * older authored-pose effects (GLOW/HIDE/COLOR) and COPY_TRANSFORM rules are still usable.
     */
    private static ModernEffectOutput readEffectOutput(ModelDocument doc) {
        try {
            return new ModernEffectOutput(ModernEffectPlan.parse(doc));
        } catch (IllegalArgumentException malformed) {
            return ModernEffectOutput.empty();
        }
    }

    /** Reads COPY_TRANSFORM effects: bit masks follow upstream CopyTransform (bit 14 selects multiply). */
    private void readCopyRules(ModelDocument doc) {
        if (!(doc.metadata().get("renderEffects") instanceof JsonObject holder)
                || !(holder.get("effects") instanceof JsonArray effects)) return;
        for (var raw : effects.values()) {
            if (!(raw instanceof JsonObject effect)) continue;
            if (!(effect.get("type") instanceof JsonString type) || !type.value().equals("COPY_TRANSFORM")) continue;
            if (!(effect.get("from") instanceof JsonNumber from) || !(effect.get("to") instanceof JsonNumber to)
                    || !(effect.get("copy") instanceof JsonNumber mask)) continue;
            double multiplier = effect.get("multiply") instanceof JsonNumber m ? m.value() : 1.0;
            if (!Double.isFinite(multiplier)) throw new IllegalArgumentException("Non-finite copy multiplier");
            copyRules.add(new CopyRule((int) from.value(), (int) to.value(), (int) mask.value(), multiplier));
        }
    }

    /** Applies post-animation copy-transform rules in declaration order.
     *  Position channels are stored in Core blocks here; upstream copies pixel values, so the
     *  conversion is applied when reading the source and inverted when writing the target. */
    private void applyCopyRules(float[] rotations, float[] translations, float[] scales,
                                boolean[] hidden, int[] colors) {
        for (var rule : copyRules) {
            Integer source = cubeBones.get(rule.fromCube()), target = cubeBones.get(rule.toCube());
            if (source == null || target == null) continue;
            int mask = rule.mask();
            boolean additive = (mask & (1 << 11)) != 0;
            double mul = rule.multiply();
            for (int axis = 0; axis < 3; axis++) {
                int s = source * 3 + axis, d = target * 3 + axis;
                // Position bits 0..2: Core translations are in model blocks; upstream copies pixels.
                if ((mask & (1 << axis)) != 0) {
                    double copied = translations[s] * 16.0 * mul;
                    double value = additive ? translations[d] * 16.0 + copied : copied;
                    translations[d] = finite((float) (value / 16.0));
                }
                // Rotation bits 3..5.
                if ((mask & (1 << (3 + axis))) != 0) {
                    double copied = rotations[s] * mul;
                    rotations[d] = finite((float) (additive ? rotations[d] + copied : copied));
                }
                // Scale bits 6..8: upstream setRenderScale ignores zero components.
                if ((mask & (1 << (6 + axis))) != 0) {
                    double value = scales[s] * mul;
                    if (value != 0) scales[d] = finite((float) (additive ? scales[d] * value : value));
                }
            }
            if ((mask & (1 << 9)) != 0) hidden[target] = hidden[source];
            if ((mask & (1 << 10)) != 0) colors[target] = colors[source];
        }
    }
    private static float finite(float value) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite Modern channel");
        return value;
    }

    /** Applies model-wide RENDER_EFFECT declarations that alter the authored pose (GLOW/HIDE/COLOR). */
    private BonePose applyRenderEffects(ModelDocument doc) {
        BonePose bind = doc.bindPose();
        if (!(doc.metadata().get("renderEffects") instanceof JsonObject holder)
                || !(holder.get("effects") instanceof JsonArray effects)) return bind;
        float[] rotations = bind.rotations(), translations = bind.translations(), scales = bind.scales();
        boolean[] ownHidden = bind.ownHidden(), children = bind.childrenHidden();
        int[] glow = bind.glow(), colors = bind.colorsRgba();
        for (var raw : effects.values()) {
            if (!(raw instanceof JsonObject effect)) continue;
            String type = effect.get("type") instanceof JsonString s ? s.value() : "";
            if (!(effect.get("id") instanceof JsonNumber idNumber)) continue;
            Integer bone = cubeBones.get((int) idNumber.value());
            if (bone == null) continue;
            switch (type) {
                case "GLOW" -> glow[bone] = 15;
                case "HIDE" -> ownHidden[bone] = true;
                case "COLOR" -> {
                    if (!(effect.get("rgb") instanceof JsonNumber rgbNumber)) continue;
                    int rgb = (int) rgbNumber.value();
                    int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
                    canRecolor[bone] = true;
                    colors[bone] = 0xff000000 | (b << 16) | (g << 8) | r;
                }
                default -> { }
            }
        }
        return new BonePose(rotations, translations, scales, ownHidden, children, glow, colors);
    }

    public int boneCount() { return rig.boneCount(); }
    public String profile() { return registry.profile(); }

    /**
     * Model-level render-effect output committed with the current frame. The returned snapshot
     * is immutable and available from construction (and for a static model before any sample);
     * every successful sample republishes it together with the pose, while a rejected sample or
     * cancelled token leaves the previously committed snapshot untouched. Values are static
     * because Modern animations only address per-cube channels.
     *
     * @throws IllegalStateException after {@link #close()}
     */
    public synchronized ModernEffectOutput effects() {
        if (closed) throw new IllegalStateException("Session closed");
        return currentEffects;
    }

    /** The complete immutable plan behind {@link #effects()}; see that method for commit rules. */
    public synchronized ModernEffectPlan effectPlan() {
        return effects().plan();
    }

    /** Keeps a cube eligible for recolouring; upstream ignores colour channels without this mark. */
    public synchronized void allowRecolor(int cubeId, boolean allowed) {
        Integer bone = cubeBones.get(cubeId);
        if (bone != null) canRecolor[bone] = allowed;
    }

    /** One animation evaluation at an absolute animation time in milliseconds. */
    private record Play(Animation animation, double timeMillis) {}

    /**
     * Upstream ModelPartAnimationNew.apply layout: ordinary animations stay keyed by their own
     * trigger, stage triggers (INIT_STAGED_TRIGGER, stageId == fi) are compiled once as staging
     * members of slot fi, and the main trigger for that slot additionally owns the whole staged
     * wrapper. SETUP/FINISH outside staging are dropped exactly like SerializedTrigger.compile.
     */
    private void buildPlaybackTables() {
        for (var t : registry.triggers()) triggersById.put(t.id(), t);
        for (var animation : registry.animations()) {
            Trigger owner = triggersById.get(animation.trigger());
            if (owner == null || owner.kind().equals("staged")) continue;
            String type = owner.animationType() == null ? "" : owner.animationType();
            if (type.equals("SETUP") || type.equals("FINISH")) continue;
            ordinaryAnimations.computeIfAbsent(owner.id(), k -> new ArrayList<>()).add(animation);
        }
        for (int id : registry.staged()) {
            Trigger main = triggersById.get(id);
            stagedMains.add(main);
            String mainType = main == null || main.animationType() == null ? "" : main.animationType();
            boolean mainRunnable = main != null && !main.kind().equals("staged")
                    && !mainType.equals("SETUP") && !mainType.equals("FINISH");
            var pre = new ArrayList<StageEntry>();
            var play = new ArrayList<StageEntry>();
            var post = new ArrayList<StageEntry>();
            int fi = setupTemplates.size();
            if (mainRunnable) {
                for (var trigger : registry.triggers()) {
                    if (!trigger.kind().equals("staged") || trigger.stage() == null || trigger.stageId() != fi) continue;
                    Stage stage;
                    try { stage = Stage.valueOf(trigger.stage()); } catch (IllegalArgumentException unknown) { continue; }
                    for (var animation : registry.animations()) {
                        if (animation.trigger() != trigger.id()) continue;
                        var spec = new StageSpec(animation, trigger, stage, stage == Stage.PLAY && trigger.mustFinish());
                        switch (stage) {
                            case SETUP -> pre.add(new StageEntry(spec));
                            case PLAY -> { play.add(new StageEntry(spec)); if (spec.mustFinish() && animation.duration() <= 0) throw new IllegalArgumentException("Invalid Modern animation duration"); }
                            case FINISH -> post.add(new StageEntry(spec));
                        }
                    }
                }
            }
            setupTemplates.add(pre); playTemplates.add(play); finishTemplates.add(post);
        }
    }

    private static boolean effectiveLoop(Trigger trigger) {
        // SerializedTrigger.compile: LAYER and VALUE_LAYER always compile to looping triggers
        // (LayerTrigger always loops; ValueTrigger passes looping=true, mustFinish=false).
        // Each staged member's own flags never drive the outer PlayingAnim; that uses the
        // main trigger's flags. Stage triggers default to non-looping (LOOPING unset).
        if ("staged".equals(trigger.kind())) return false;
        String type = trigger.animationType() == null ? "" : trigger.animationType();
        if ("LAYER".equals(type) || "VALUE_LAYER".equals(type)) return true;
        return trigger.looping();
    }

    private static boolean effectiveMustFinish(Trigger trigger) {
        if ("staged".equals(trigger.kind())) return false;
        String type = trigger.animationType() == null ? "" : trigger.animationType();
        if ("VALUE_LAYER".equals(type)) return false;
        return trigger.mustFinish();
    }

    private static boolean isValueTrigger(Trigger trigger) {
        return "VALUE_LAYER".equals(trigger.animationType()) && !"staged".equals(trigger.kind());
    }

    public synchronized Frame sample(long tick, double partial, Map<String,Double> inputs, CancellationToken token) {
        if (closed) throw new IllegalStateException("Session closed");
        if (!Double.isFinite(partial) || partial < 0 || partial > 1 || tick < lastTick)
            throw new IllegalArgumentException("Invalid sample time");
        // AnimationHandler.animate keeps stateful lists. Replaying the exact same frame is a
        // pure read of the already committed state, so offsets/finished/finish detection never
        // advance twice for one (tick, partial).
        token.check();
        if (tick == lastTick && partial == lastPartial) return frame;
        var in = inputs == null ? Map.<String,Double>of() : inputs;
        double millis = (tick + partial) * 50.0;
        var poses = collectPoses(in, millis);

        // collectNext: only triggers that canPlay are requested; every ordinary animation and
        // every stage member hanging off an eligible trigger is part of nextAnims.
        var next = new ArrayList<NextAnim>();
        for (var trigger : registry.triggers()) {
            if (trigger.kind().equals("staged")) continue;
            String type = trigger.animationType() == null ? "" : trigger.animationType();
            if (type.equals("SETUP") || type.equals("FINISH")) continue;
            if (!canPlay(trigger, in, poses)) continue;
            for (var animation : ordinaryAnimations.getOrDefault(trigger.id(), List.of()))
                next.add(new NextAnim(animation, trigger));
        }
        int[] staged = registry.staged();
        boolean[] requested = new boolean[staged.length];
        for (int fi = 0; fi < staged.length; fi++) {
            Trigger main = stagedMains.get(fi);
            if (main == null || main.kind().equals("staged")) continue;
            String type = main.animationType() == null ? "" : main.animationType();
            if (type.equals("SETUP") || type.equals("FINISH")) continue;
            requested[fi] = canPlay(main, in, poses);
        }

        // AnimationHandler.animate: first drop unrequested entries whose state lets them go.
        for (var it = active.iterator(); it.hasNext();) {
            var run = it.next();
            boolean found = false;
            for (var n : next) if (n.animation() == run.animation) { found = true; break; }
            if (!found && run.checkAndUpdateRemove()) it.remove();
        }
        boolean added = false;
        for (var n : next) {
            boolean found = false;
            for (var run : active) if (run.animation == n.animation()) { found = true; break; }
            if (!found) { active.add(new OrdinaryRun(n, millis)); added = true; }
        }
        if (added) active.sort(Comparator.comparingInt(r -> r.animation.priority()));

        // Advance ordinary PlayingAnim entries. Non-looping entries play through the frame at
        // which their first period ends, then stay finished (no rewind/restart) while requested.
        var writes = new ArrayList<Write>();
        for (var run : active) {
            token.check();
            if (run.finished) continue;
            double currentStep = millis - run.startMillis;
            double time = isValueTrigger(run.trigger) ? valueLayerTime(run.trigger, in) : currentStep;
            int duration = run.animation.duration();
            if (duration <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            writes.add(new Write(run.animation, time, run.animation.priority()));
            if (!run.loop && (long) currentStep / duration != (long) run.lastFrame / duration)
                run.finished = true;
            run.lastFrame = currentStep;
        }

        advanceStaged(millis, in, token, requested, writes);
        writes.sort(Comparator.comparingInt(Write::priority));

        // Commit the pose only after every enabled animation has succeeded. Animation writes
        // are queued first; cancellation during the apply loop aborts before publishing frame.
        int n = rig.boneCount();
        float[] rotations = authored.rotations(), translations = authored.translations(), scales = authored.scales();
        boolean[] hidden = authored.ownHidden().clone(), children = authored.childrenHidden().clone();
        int[] glow = authored.glow().clone(), colors = authored.colorsRgba().clone();
        for (var play : writes) {
            token.check();
            var animation = play.animation();
            if (animation.duration() <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            double step = play.timeMillis() % animation.duration() / animation.duration();
            // upstream Animation.animate: float step = millis % duration / duration (in curve)
            applyAnimation(animation, step, rotations, translations, scales, hidden, colors, n);
        }
        if (!copyRules.isEmpty()) applyCopyRules(rotations, translations, scales, hidden, colors);
        var pose = new BonePose(rotations, translations, scales, hidden, children, glow, colors);
        frame = new Frame(pose);
        currentEffects = effectOutput;
        lastTick = tick;
        lastPartial = partial;
        return frame;
    }

    /**
     * AnimationHandler + StagedAnimation state machine. Each staged slot owns persistent
     * pre/play/post entries with per-entry offset/lastFrame/finished. Offsets are
     * measured in the wrapper's local clock (currentStep from the main trigger's registration).
     */
    private void advanceStaged(double millis, Map<String,Double> in, CancellationToken token,
                               boolean[] requested, List<Write> writes) {
        // prepare(mode): newly requested groups join before the frame's check/update pass.
        var staged = registry.staged();
        for (int fi = 0; fi < staged.length && fi < requested.length; fi++) {
            if (!requested[fi] || stagedRuns.containsKey(fi)) continue;
            var pre = copyEntries(setupTemplates.get(fi));
            var play = copyEntries(playTemplates.get(fi));
            var post = copyEntries(finishTemplates.get(fi));
            stagedRuns.put(fi, new StageRun(millis, pre.isEmpty() ? Stage.PLAY : Stage.SETUP, pre, play, post));
        }
        var live = new ArrayList<>(stagedRuns.entrySet());
        for (var e : live) {
            int fi = e.getKey();
            var run = e.getValue();
            double local = millis - run.startMillis;
            token.check();
            // PlayingAnim.checkAndUpdateRemove(mode): when the main trigger is absent, retain,
            // hand over to FINISH, or remove using the state reached on preceding frames.
            boolean requestedNow = fi < requested.length && requested[fi];
            if (!requestedNow && releaseStaged(run, fi, millis)) { stagedRuns.remove(fi); continue; }
            if (run.stage == Stage.SETUP) animateSetup(run, local, writes);
            if (run.stage == Stage.PLAY) animatePlay(run, local, requestedNow, writes);
            if (run.stage == Stage.FINISH) animateFinish(run, local, writes);
        }
    }

    private static void animateSetup(StageRun run, double local, List<Write> writes) {
        boolean all = true;
        for (var entry : run.pre) {
            var parent = entry.spec.animation();
            int duration = parent.duration();
            if (duration <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            entry.lastFrame = local;
            double elapsed = local - entry.offset;
            if (elapsed >= duration) {
                entry.finished = true; // completed SETUP does not write on this frame
            } else {
                writes.add(new Write(parent, elapsed, parent.priority()));
                all = false;
            }
        }
        if (all) enterStage(run, Stage.PLAY, local);
    }

    private static void animatePlay(StageRun run, double local, boolean requested, List<Write> writes) {
        for (var entry : run.play) {
            var parent = entry.spec.animation();
            int duration = parent.duration();
            if (duration <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            entry.lastFrame = local;
            double elapsed = local - entry.offset;
            if (entry.spec.mustFinish()) {
                if (entry.finished) continue;
                // Compatibility with ModernSessionStageTest: a mustFinish PLAY runs one period
                // even while the main trigger stays active. If the trigger closes mid-period
                // the group is held until that period completes; the completion frame does
                // not write. (Upstream instead loops until the trigger disappears and then
                // waits for the crossing of the current period: see unfinished-deviation report.)
                if (elapsed >= duration) {
                    entry.finished = true;
                    continue;
                }
                writes.add(new Write(parent, elapsed, parent.priority()));
            } else if (requested) {
                writes.add(new Write(parent, elapsed, parent.priority())); // non-must PLAY ends with the trigger
            }
        }
        boolean anyMust = false;
        for (var entry : run.play) if (entry.spec.mustFinish()) { anyMust = true; break; }
        if (anyMust ? allMustFinished(run) : !requested) enterStage(run, Stage.FINISH, local);
    }

    private static void animateFinish(StageRun run, double local, List<Write> writes) {
        for (var entry : run.post) {
            var parent = entry.spec.animation();
            int duration = parent.duration();
            if (duration <= 0) throw new IllegalArgumentException("Invalid Modern animation duration");
            entry.lastFrame = local;
            double elapsed = local - entry.offset;
            if (elapsed >= duration) entry.finished = true; // FINISH writes once, no modulo
            else writes.add(new Write(parent, elapsed, parent.priority()));
        }
    }

    private static boolean finishComplete(StageRun run) {
        // Vacuously true for an empty post list; the completing frame itself has no write for
        // any entry whose lastFrame reached offset + duration.
        for (var entry : run.post)
            if (entry.lastFrame < entry.offset + entry.spec.animation().duration()) return false;
        return true;
    }
    private static boolean allMustFinished(StageRun run) {
        for (var entry : run.play) if (entry.spec.mustFinish() && !entry.finished) return false;
        return true;
    }

    /** Flip the persistent group to the next stage; its members start at time zero here. */
    private static void enterStage(StageRun run, Stage next, double local) {
        if (run.stage == next) return;
        run.stage = next;
        var entries = next == Stage.SETUP ? run.pre : next == Stage.PLAY ? run.play : run.post;
        for (var entry : entries) {
            entry.offset = local;
            entry.lastFrame = local;
            entry.finished = false;
        }
    }

    private static List<StageEntry> copyEntries(List<StageEntry> templates) {
        var out = new ArrayList<StageEntry>(templates.size());
        for (var t : templates) out.add(new StageEntry(t.spec));
        return out;
    }

    /** The release decision made when the main trigger is missing from nextAnims this frame. */
    private boolean releaseStaged(StageRun run, int fi, double millis) {
        if (run.stage == Stage.FINISH) {
            // Anim.checkAndUpdateRemove(FINISH): once mustFinish PLAY entries are finished, each
            // post entry asks to be removed when its lastFrame passed offset + parentDuration.
            if (!allMustFinished(run)) return false;
            run.stage = Stage.FINISH;
            for (var entry : run.post) {
                if (entry.lastFrame >= entry.offset + entry.spec.animation().duration()) {
                    entry.offset = 0;
                    return true;
                }
            }
            return false;
        }
        if (run.stage == Stage.PLAY) {
            boolean anyMust = false, anyUnfinished = false;
            for (var entry : run.play) if (entry.spec.mustFinish()) {
                anyMust = true;
                if (!entry.finished) anyUnfinished = true;
            }
            if (anyMust && anyUnfinished) return false; // hold until all mustFinish entries finish
            // PLAY is done: non-must entries are dropped at once, mustFinish entries have
            // completed. FINISH (if any) starts immediately; otherwise the group is removed.
            if (!run.post.isEmpty()) {
                enterStage(run, Stage.FINISH, millis - run.startMillis);
                return false;
            }
            return true;
        }
        // SETUP (or an empty group still in SETUP): the main trigger disappeared, drop at once.
        return true;
    }
    private boolean canPlay(Trigger trigger, Map<String,Double> in, Set<String> poses) {
        if (trigger.kind().equals("builtin"))
            return trigger.pose() != null && poses.contains(trigger.pose());
        if (trigger.kind().equals("named") || trigger.kind().equals("gestureHeader")
                || trigger.kind().equals("custom")) {
            String type = trigger.animationType() == null ? "" : trigger.animationType();
            switch (type) {
                case "GESTURE":
                    return in.containsKey("gesture") && (int) Math.round(number(in, "gesture")) == trigger.value();
                case "LAYER": {
                    int v = layerValue(in, trigger.parameter());
                    if (v < 0) v = registry.parameterDefault(trigger.parameter());
                    return v >= 0 && (trigger.bitMask() ? (v & trigger.value()) == trigger.value()
                            : v == trigger.value());
                }
                case "VALUE_LAYER":
                    return true;
                case "CUSTOM_POSE":
                    return poses.contains("CUSTOM:" + trigger.value())
                            || (trigger.pose() != null && poses.contains(trigger.pose()));
                default:
                    return false;
            }
        }
        if (trigger.kind().equals("parameter")) {
            int v = layerValue(in, trigger.parameter());
            if (v < 0) v = 0;
            return trigger.bitMask() ? (v & trigger.value()) == trigger.value() : v == trigger.value();
        }
        return false;
    }

    /**
     * Upstream ValueTrigger.getTime: current parameter byte (or default), optionally lerped from
     * prevLayer.<n> during the 50 ms receive window, mapped linearly to 0..1000 ms.
     */
    private double valueLayerTime(Trigger trigger, Map<String,Double> in) {
        int parameter = trigger.parameter();
        int current = layerValue(in, parameter);
        int previous = layerByte(in, "prevLayer." + parameter);
        Double elapsed = in.get("layerTimeMillis");
        double timeSinceReceive = elapsed != null && Double.isFinite(elapsed) && elapsed >= 0
                ? elapsed : Double.POSITIVE_INFINITY;
        return ModernAnimation.valueLayerTime(current, registry.parameterDefault(parameter), previous,
                timeSinceReceive, trigger.parameterInterpolate());
    }

    private static int layerByte(Map<String,Double> in, String key) {
        Double raw = in.get(key);
        if (raw == null || !Double.isFinite(raw)) return -1;
        double rounded = Math.rint(raw);
        if (rounded < 0 || rounded > 255) return -1;
        return (int) rounded;
    }

    private void applyAnimation(Animation animation, double step, float[] rotations, float[] translations,
                                float[] scales, boolean[] hidden, int[] colors, int n) {
        var byCube = new LinkedHashMap<Integer,List<Channel>>();
        for (var channel : animation.channels()) byCube.computeIfAbsent(channel.cube(), k -> new ArrayList<>()).add(channel);
        for (var entry : byCube.entrySet()) {
            Integer boneIndex = cubeBones.get(entry.getKey());
            if (boneIndex == null) continue;
            var channels = entry.getValue();
            boolean additive = animation.additive();
            Channel px = null, py = null, pz = null, rx = null, ry = null, rz = null,
                    cr = null, cg = null, cb = null, sx = null, sy = null, sz = null, vis = null;
            for (var c : channels) switch (c.name()) {
                case "posX" -> px = c; case "posY" -> py = c; case "posZ" -> pz = c;
                case "rotX" -> rx = c; case "rotY" -> ry = c; case "rotZ" -> rz = c;
                case "colorR" -> cr = c; case "colorG" -> cg = c; case "colorB" -> cb = c;
                case "scaleX" -> sx = c; case "scaleY" -> sy = c; case "scaleZ" -> sz = c;
                case "visible" -> vis = c;
            }
            if (vis != null && (vis.curve().frames() != null || vis.curve().flags() != null)) {
                hidden[boneIndex] = vis.curve().evaluate((float) step) <= 0.5;
            }
            // A float triad only produces a driver when at least one of its three channels has frames.
            if (hasCurve(px, py, pz)) {
                int base = boneIndex * 3;
                // Missing axes reuse the cube's current value for non-additive animations (upstream
                // Float3Driver fallback). Core translations store (-pixelX,+pixelY,+pixelZ)/16.
                double x = value(px, step, additive ? 0 : -translations[base] * 16.0);
                double y = value(py, step, additive ? 0 : translations[base + 1] * 16.0);
                double z = value(pz, step, additive ? 0 : translations[base + 2] * 16.0);
                for (int axis = 0; axis < 3; axis++) {
                    double delta = (axis == 0 ? -x : axis == 1 ? y : z) / 16.0;
                    int k = base + axis;
                    translations[k] = (float) (additive ? translations[k] + delta : delta);
                }
            }
            if (hasCurve(rx, ry, rz)) {
                int base = boneIndex * 3;
                // Core rotations are final local Euler radians in the same orientation as the
                // animation frames (upstream ModelComponent.setRotation takes them directly).
                // Missing axes keep the current value when non-additive.
                double x = value(rx, step, additive ? 0 : rotations[base]);
                double y = value(ry, step, additive ? 0 : rotations[base + 1]);
                double z = value(rz, step, additive ? 0 : rotations[base + 2]);
                double[] delta = { x, y, z };
                for (int axis = 0; axis < 3; axis++) {
                    int k = base + axis;
                    rotations[k] = (float) (additive ? rotations[k] + delta[axis] : delta[axis]);
                }
            }
            if (hasCurve(cr, cg, cb) && canRecolor[boneIndex]) {
                // Upstream CubeColorDriver writes the whole RGB triple. A missing component falls
                // back to the cube's current colour; Core's bind pose carries white for textured
                // cubes and no authored RGB for untextured ones, so missing components use 0 here.
                int r = clamp255(value(cr, step, 0));
                int g = clamp255(value(cg, step, 0));
                int b = clamp255(value(cb, step, 0));
                colors[boneIndex] = 0xff000000 | (b << 16) | (g << 8) | r;
            }
            if (hasCurve(sx, sy, sz)) {
                int base = boneIndex * 3;
                double[] v = { value(sx, step, additive ? 0 : scales[base]),
                        value(sy, step, additive ? 0 : scales[base + 1]),
                        value(sz, step, additive ? 0 : scales[base + 2]) };
                for (int axis = 0; axis < 3; axis++) {
                    if (v[axis] == 0) continue; // upstream RenderedCube.setRenderScale ignores zero components
                    int k = base + axis;
                    scales[k] = (float) (additive ? scales[k] * v[axis] : v[axis]);
                }
            }
        }
    }

    private static boolean hasCurve(Channel a, Channel b, Channel c) {
        return frames(a) || frames(b) || frames(c);
    }
    private static boolean frames(Channel c) {
        return c != null && (c.curve().frames() != null || c.curve().flags() != null);
    }
    private static double value(Channel c, double step, double fallback) {
        return c == null || !frames(c) ? fallback : c.curve().evaluate((float) step);
    }
    private static int clamp255(double v) { return (int) Math.max(0, Math.min(255, Math.round(v))); }

    private static int layerValue(Map<String,Double> in, int parameter) {
        Double v = in.get("layer." + parameter);
        return v == null ? -1 : (int) (double) v;
    }

    private Set<String> collectPoses(Map<String,Double> in, double millis) {
        var poses = new LinkedHashSet<String>();
        poses.add("GLOBAL");
        poses.add(mainPose(in));
        if (flag(in, "hurtTime")) poses.add("HURT");
        if (flag(in, "isBurning")) poses.add("ON_FIRE");
        if (flag(in, "isFreezing")) poses.add("FREEZING");
        if (flag(in, "inGui")) poses.add("IN_GUI");
        if (flag(in, "firstPersonMod")) poses.add("FIRST_PERSON_MOD");
        if (flag(in, "voiceMuted")) poses.add("VOICE_MUTED");
        if (flag(in, "invisible")) poses.add("INVISIBLE");
        return poses;
    }

    private static String mainPose(Map<String,Double> in) {
        if (flag(in, "sleeping")) return "SLEEPING";
        if (flag(in, "dying")) return "DYING";
        if (flag(in, "elytraFlying")) return "FLYING";
        if (flag(in, "tridentSpin")) return "TRIDENT_SPIN";
        if (number(in, "falling") > 4) return "FALLING";
        if (flag(in, "riding")) return "RIDING";
        if (flag(in, "creativeFlying")) return "CREATIVE_FLYING";
        if (flag(in, "swimming")) return "SWIMMING";
        if (flag(in, "sneaking")) return "SNEAKING";
        if (flag(in, "sprinting")) return "RUNNING";
        if (Math.abs(number(in, "moveAmountX")) > 0 || Math.abs(number(in, "moveAmountZ")) > 0) return "WALKING";
        return "STANDING";
    }
    private static boolean flag(Map<String,Double> in, String key) { return number(in, key) != 0; }
    private static double number(Map<String,Double> in, String key) {
        Double v = in.get(key);
        return v == null ? 0 : v;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        frame = null;
        currentEffects = null;
        stagedRuns.clear();
        active.clear();
        credits.close();
        lease.close();
    }
}
