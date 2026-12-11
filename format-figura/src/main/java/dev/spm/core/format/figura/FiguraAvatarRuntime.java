package dev.spm.core.format.figura;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.JsonArray;
import dev.spm.core.api.ModelDocument.JsonObject;
import dev.spm.core.api.ModelDocument.JsonString;
import dev.spm.core.api.ModelDocument.JsonValue;
import dev.spm.core.format.figura.FiguraAnimationSupport.ClipInstance;
import dev.spm.core.format.figura.FiguraVectorApi.Vec;
import dev.spm.core.lua.LuaBudget;
import dev.spm.core.lua.LuaFunction;
import dev.spm.core.lua.LuaTable;
import dev.spm.core.lua.LuaValue;
import dev.spm.core.lua.LuaValues;
import dev.spm.core.lua.LuaVm;
import dev.spm.core.scene.ScriptBudget;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Stateful, bounded Pure-Java Figura avatar Lua &amp; animation runtime bound to an imported Figura avatar.
 * Produces immutable per-frame {@link BonePose}s, vanilla part overrides, and queued host effects.
 */
public final class FiguraAvatarRuntime {
    public record HostSnapshot(
            double x, double y, double z,
            double velX, double velY, double velZ,
            float yaw, float pitch, float bodyYaw,
            float health, float maxHealth,
            boolean crouching, boolean sprinting, boolean swimming, boolean flying,
            boolean onGround, boolean swingingArm,
            String playerName, String playerUuid, boolean isHost,
            double worldTime, float rainGradient, float fps,
            String mainHandItem, String offHandItem) {

        public static HostSnapshot idle(String playerName) {
            return new HostSnapshot(
                    0, 0, 0, 0, 0, 0,
                    0f, 0f, 0f,
                    20f, 20f,
                    false, false, false, false, true, false,
                    Objects.requireNonNull(playerName), "00000000-0000-0000-0000-000000000000", true,
                    0.0, 0f, 60f, "minecraft:air", "minecraft:air");
        }

        public static Builder builder() {
            return new Builder();
        }

        public Builder toBuilder() {
            return new Builder()
                    .position(x, y, z)
                    .velocity(velX, velY, velZ)
                    .rotation(yaw, pitch, bodyYaw)
                    .health(health, maxHealth)
                    .crouching(crouching).sprinting(sprinting).swimming(swimming).flying(flying)
                    .onGround(onGround).swingingArm(swingingArm)
                    .playerName(playerName).playerUuid(playerUuid).isHost(isHost)
                    .worldTime(worldTime).rainGradient(rainGradient).fps(fps)
                    .mainHandItem(mainHandItem).offHandItem(offHandItem);
        }

        /** Transitional builder for {@link HostSnapshot} while keeping the 25-argument record constructor intact. */
        public static final class Builder {
            private double x, y, z;
            private double velX, velY, velZ;
            private float yaw, pitch, bodyYaw;
            private float health = 20f, maxHealth = 20f;
            private boolean crouching, sprinting, swimming, flying;
            private boolean onGround = true, swingingArm;
            private String playerName = "Player";
            private String playerUuid = "00000000-0000-0000-0000-000000000000";
            private boolean isHost = true;
            private double worldTime;
            private float rainGradient;
            private float fps = 60f;
            private String mainHandItem = "minecraft:air";
            private String offHandItem = "minecraft:air";

            public Builder position(double x, double y, double z) { this.x = x; this.y = y; this.z = z; return this; }
            public Builder x(double x) { this.x = x; return this; }
            public Builder y(double y) { this.y = y; return this; }
            public Builder z(double z) { this.z = z; return this; }
            public Builder velocity(double vx, double vy, double vz) { this.velX = vx; this.velY = vy; this.velZ = vz; return this; }
            public Builder velX(double velX) { this.velX = velX; return this; }
            public Builder velY(double velY) { this.velY = velY; return this; }
            public Builder velZ(double velZ) { this.velZ = velZ; return this; }
            public Builder rotation(float yaw, float pitch, float bodyYaw) { this.yaw = yaw; this.pitch = pitch; this.bodyYaw = bodyYaw; return this; }
            public Builder yaw(float yaw) { this.yaw = yaw; return this; }
            public Builder pitch(float pitch) { this.pitch = pitch; return this; }
            public Builder bodyYaw(float bodyYaw) { this.bodyYaw = bodyYaw; return this; }
            public Builder health(float health, float maxHealth) { this.health = health; this.maxHealth = maxHealth; return this; }
            public Builder health(float health) { this.health = health; return this; }
            public Builder maxHealth(float maxHealth) { this.maxHealth = maxHealth; return this; }
            public Builder crouching(boolean crouching) { this.crouching = crouching; return this; }
            public Builder sprinting(boolean sprinting) { this.sprinting = sprinting; return this; }
            public Builder swimming(boolean swimming) { this.swimming = swimming; return this; }
            public Builder flying(boolean flying) { this.flying = flying; return this; }
            public Builder onGround(boolean onGround) { this.onGround = onGround; return this; }
            public Builder swingingArm(boolean swingingArm) { this.swingingArm = swingingArm; return this; }
            public Builder playerName(String playerName) { this.playerName = Objects.requireNonNull(playerName); return this; }
            public Builder playerUuid(String playerUuid) { this.playerUuid = Objects.requireNonNull(playerUuid); return this; }
            public Builder isHost(boolean isHost) { this.isHost = isHost; return this; }
            public Builder worldTime(double worldTime) { this.worldTime = worldTime; return this; }
            public Builder rainGradient(float rainGradient) { this.rainGradient = rainGradient; return this; }
            public Builder fps(float fps) { this.fps = fps; return this; }
            public Builder mainHandItem(String mainHandItem) { this.mainHandItem = Objects.requireNonNull(mainHandItem); return this; }
            public Builder offHandItem(String offHandItem) { this.offHandItem = Objects.requireNonNull(offHandItem); return this; }

            public HostSnapshot build() {
                return new HostSnapshot(
                        x, y, z, velX, velY, velZ, yaw, pitch, bodyYaw,
                        health, maxHealth, crouching, sprinting, swimming, flying, onGround, swingingArm,
                        playerName, playerUuid, isHost, worldTime, rainGradient, fps, mainHandItem, offHandItem);
            }
        }
    }

    public record VanillaPartState(boolean visible, float[] rotDeg, float[] posPixels, float[] scale) {
        public VanillaPartState {
            rotDeg = rotDeg.clone();
            posPixels = posPixels.clone();
            scale = scale.clone();
        }
    }

    public record EffectCommand(String kind, Map<String, Object> arguments) {
        public EffectCommand {
            Objects.requireNonNull(kind);
            arguments = Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        }
    }

    public record FiguraFrame(
            Map<String, BonePose> modelPoses,
            Map<String, VanillaPartState> vanillaOverrides,
            List<EffectCommand> effects,
            List<String> logs) {}

    private static final class MutableBoneOverride {
        final float[] rotDeg = new float[3];
        final float[] posPx = new float[3];
        final float[] scale = {1f, 1f, 1f};
        boolean hasRot;
        boolean hasPos;
        boolean hasScale;
        Boolean visible;
        int colorRgba = 0xFFFFFFFF;
        String renderType;
        String parentType;
    }

    private static final class ModelState {
        final String modelKey;
        final String shortName;
        final ModelDocument document;
        final MutableBoneOverride[] boneOverrides;
        final Map<String, ClipInstance> animations;

        ModelState(String modelKey, String shortName, ModelDocument document) {
            this.modelKey = modelKey;
            this.shortName = shortName;
            this.document = document;
            int n = document.skeleton().boneCount();
            this.boneOverrides = new MutableBoneOverride[n];
            for (int i = 0; i < n; i++) this.boneOverrides[i] = new MutableBoneOverride();
            this.animations = FiguraAnimationSupport.compile(document);
        }
    }

    private static final class MutableVanillaPart {
        boolean visible = true;
        final float[] rotDeg = new float[3];
        final float[] posPx = new float[3];
        final float[] scale = {1f, 1f, 1f};

        VanillaPartState snapshot() {
            return new VanillaPartState(visible, rotDeg, posPx, scale);
        }
    }

    private static final List<String> VANILLA_PART_NAMES = List.of(
            "ALL", "PLAYER", "HEAD", "BODY", "LEFT_ARM", "RIGHT_ARM", "LEFT_LEG", "RIGHT_LEG",
            "HAT", "JACKET", "LEFT_SLEEVE", "RIGHT_SLEEVE", "LEFT_PANTS", "RIGHT_PANTS",
            "CAPE", "ELYTRA", "ARMOR", "HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS");

    private static final List<String> STANDARD_EVENTS = List.of(
            "ENTITY_INIT", "TICK", "WORLD_TICK", "RENDER", "POST_RENDER",
            "WORLD_RENDER", "POST_WORLD_RENDER", "CHAT_SEND_MESSAGE", "CHAT_RECEIVE_MESSAGE",
            "SKULL_RENDER", "MOUSE_SCROLL", "MOUSE_MOVE", "MOUSE_PRESS", "KEY_PRESS",
            "CHAR_TYPED", "USE_ITEM", "ITEM_RENDER", "ARROW_RENDER", "TRIDENT_RENDER",
            "ON_PLAY_SOUND", "RESOURCE_RELOAD", "DAMAGE", "TOTEM", "FALL_DAMAGE");

    private static final int COSMETIC_STATE_MAX_ENTRIES = 256;
    private static final int COSMETIC_STATE_MAX_ENTRY_BYTES = 4096;
    private static final int COSMETIC_STATE_MAX_TOTAL_BYTES = 65536;

    private record EventEntry(LuaFunction fn, String name) {}

    private final LuaBudget budget;
    private final ScriptBudget animBudget;
    private final LuaVm vm;
    private final Map<String, String> scripts;
    private final List<String> autoScripts;
    private final List<ModelState> models;
    private final Map<String, MutableVanillaPart> vanillaParts = new LinkedHashMap<>();
    private final Map<String, List<EventEntry>> events = new LinkedHashMap<>();
    private final Map<String, LuaTable> eventProxies = new LinkedHashMap<>();
    private final Map<String, LuaValue> cosmeticState = new LinkedHashMap<>();
    private int cosmeticStateBytes;
    private final Map<String, LuaFunction> pingHandlers = new LinkedHashMap<>();
    private final List<EffectCommand> pendingEffects = new ArrayList<>();
    private final List<String> pendingLogs = new ArrayList<>();
    private HostSnapshot currentSnapshot;
    private boolean initialized;

    private FiguraAvatarRuntime(
            LuaBudget budget,
            ScriptBudget animBudget,
            Map<String, String> scripts,
            List<String> autoScripts,
            List<ModelState> models,
            HostSnapshot initialSnapshot) {
        this.budget = Objects.requireNonNull(budget);
        this.animBudget = Objects.requireNonNull(animBudget);
        this.scripts = Map.copyOf(scripts);
        this.autoScripts = List.copyOf(autoScripts);
        this.models = List.copyOf(models);
        this.currentSnapshot = Objects.requireNonNull(initialSnapshot);
        this.vm = new LuaVm(budget, this::resolveModule, pendingLogs::add);
        installBindings();
    }

    public static FiguraAvatarRuntime create(ImportResult imported, LuaBudget budget, HostSnapshot initialSnapshot)
            throws IOException {
        Objects.requireNonNull(imported);
        Objects.requireNonNull(budget);
        Objects.requireNonNull(initialSnapshot);

        var scripts = new LinkedHashMap<String, String>();
        var modelStates = new ArrayList<ModelState>();
        List<String> explicitAuto = null;

        if (imported.resources() instanceof ResourceCatalog catalog) {
            var sorted = new ArrayList<>(catalog.entries());
            sorted.sort(Comparator.comparing(ResourceKey::path));
            for (ResourceKey key : sorted) {
                if (key.path().toLowerCase(Locale.ROOT).endsWith(".lua")) {
                    try (InputStream in = catalog.open(key)) {
                        String src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        scripts.put(normalizeScriptKey(key.path()), src);
                    }
                }
            }
        }

        for (ImportResult.Model m : imported.models()) {
            ModelDocument doc = m.asset().document();
            String shortName = stripExtension(m.key());
            modelStates.add(new ModelState(m.key(), shortName, doc));
            if (explicitAuto == null && doc.metadata().values().get("figuraAvatar") instanceof JsonObject av) {
                if (av.values().get("autoScripts") instanceof JsonArray arr) {
                    explicitAuto = new ArrayList<>();
                    for (JsonValue v : arr.values()) {
                        if (v instanceof JsonString s) explicitAuto.add(normalizeScriptKey(s.value()));
                    }
                }
            }
        }

        List<String> toRun;
        if (explicitAuto != null) {
            toRun = explicitAuto;
        } else {
            toRun = new ArrayList<>(scripts.keySet());
        }
        var animBudget = new ScriptBudget(100_000L, 32, CancellationTokenHolder.from(budget));
        return new FiguraAvatarRuntime(budget, animBudget, scripts, toRun, modelStates, initialSnapshot);
    }

    private static final class CancellationTokenHolder {
        static CancellationToken from(LuaBudget budget) {
            budget.checkCancelled();
            return new CancellationToken();
        }
    }

    public void initialize() {
        if (initialized) return;
        initialized = true;
        for (String name : autoScripts) {
            String src = scripts.get(name);
            if (src != null) {
                vm.execute(name + ".lua", src);
            }
        }
        fireEvent("ENTITY_INIT");
    }

    public void tick(HostSnapshot snapshot) {
        if (!initialized) initialize();
        this.currentSnapshot = Objects.requireNonNull(snapshot);
        for (ModelState m : models) {
            for (ClipInstance clip : m.animations.values()) {
                clip.advance(1.0 / 20.0);
            }
        }
        fireEvent("WORLD_TICK");
        fireEvent("TICK");
    }

    public FiguraFrame render(float tickDelta, HostSnapshot snapshot) {
        if (!initialized) initialize();
        this.currentSnapshot = Objects.requireNonNull(snapshot);
        LuaValue[] renderArgs = {LuaValue.of(tickDelta), LuaValue.of("RENDER")};
        fireEvent("WORLD_RENDER", renderArgs);
        fireEvent("RENDER", renderArgs);

        var modelPoses = new LinkedHashMap<String, BonePose>();
        for (ModelState m : models) {
            modelPoses.put(m.modelKey, buildBonePose(m));
        }

        fireEvent("POST_RENDER", renderArgs);

        var vanillaSnap = new LinkedHashMap<String, VanillaPartState>();
        vanillaParts.forEach((k, v) -> vanillaSnap.put(k, v.snapshot()));

        var effectsSnap = List.copyOf(pendingEffects);
        pendingEffects.clear();
        var logsSnap = List.copyOf(pendingLogs);
        pendingLogs.clear();
        return new FiguraFrame(Collections.unmodifiableMap(modelPoses),
                Collections.unmodifiableMap(vanillaSnap), effectsSnap, logsSnap);
    }

    public void dispatchEvent(String eventName, LuaValue... args) {
        if (!initialized) initialize();
        fireEvent(eventName.toUpperCase(Locale.ROOT), args);
    }

    public LuaVm vm() { return vm; }

    private BonePose buildBonePose(ModelState m) {
        BonePose bind = m.document.bindPose();
        int n = m.document.skeleton().boneCount();
        float[] rots = bind.rotations();
        float[] trans = bind.translations();
        float[] scales = bind.scales();
        boolean[] ownHidden = bind.ownHidden();
        boolean[] childHidden = bind.childrenHidden();
        int[] glow = bind.glow();
        int[] colors = bind.colorsRgba();

        FiguraAnimationSupport.evaluateAll(m.animations.values(), rots, trans, scales, animBudget);

        for (int i = 0; i < n; i++) {
            MutableBoneOverride ov = m.boneOverrides[i];
            int i3 = i * 3;
            if (ov.hasRot) {
                rots[i3] += (float) Math.toRadians(ov.rotDeg[0]);
                rots[i3 + 1] += (float) Math.toRadians(ov.rotDeg[1]);
                rots[i3 + 2] += (float) Math.toRadians(ov.rotDeg[2]);
            }
            if (ov.hasPos) {
                trans[i3] += ov.posPx[0] / 16f;
                trans[i3 + 1] += ov.posPx[1] / 16f;
                trans[i3 + 2] += ov.posPx[2] / 16f;
            }
            if (ov.hasScale) {
                scales[i3] *= ov.scale[0];
                scales[i3 + 1] *= ov.scale[1];
                scales[i3 + 2] *= ov.scale[2];
            }
            if (ov.visible != null) {
                ownHidden[i] = !ov.visible;
                childHidden[i] = !ov.visible;
            }
            if (ov.colorRgba != 0xFFFFFFFF) {
                colors[i] = ov.colorRgba;
            }
        }
        return new BonePose(rots, trans, scales, ownHidden, childHidden, glow, colors);
    }

    private void fireEvent(String name, LuaValue... args) {
        List<EventEntry> listeners = events.get(name);
        if (listeners == null || listeners.isEmpty()) return;
        for (EventEntry entry : List.copyOf(listeners)) {
            budget.step();
            vm.invoke(entry.fn(), args);
        }
    }

    private String resolveModule(String modName) {
        String key = normalizeScriptKey(modName);
        if (scripts.containsKey(key)) return scripts.get(key);
        String slash = normalizeScriptKey(modName.replace('.', '/'));
        return scripts.get(slash);
    }

    private void installBindings() {
        LuaTable g = vm.globals();
        FiguraVectorApi.install(vm, g);
        installGlobalHelpers(g);
        installEvents(g);
        installModelsAndAnimations(g);
        installVanillaModel(g);
        installCosmeticState(g);
        installPlayerWorldClientRendererSoundsParticlesPings(g);
    }

    private void installGlobalHelpers(LuaTable g) {
        g.rawSet("listFiles", LuaFunction.nativeFn("listFiles", (v, a) -> {
            String rawPrefix = LuaValues.arg(a, 0) == LuaValue.NIL ? "" : LuaValues.arg(a, 0).asString();
            boolean recursive = LuaValues.arg(a, 1) != LuaValue.NIL && LuaValues.arg(a, 1).isTruthy();
            String prefix = rawPrefix.replace('\\', '/').replace('.', '/');
            while (prefix.startsWith("/")) prefix = prefix.substring(1);
            while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
            List<String> matches = new ArrayList<>();
            for (String scriptKey : scripts.keySet()) {
                v.budget().step();
                if (prefix.isEmpty()) {
                    if (recursive || !scriptKey.contains("/")) {
                        matches.add(scriptKey.replace('/', '.'));
                    }
                } else if (scriptKey.startsWith(prefix + "/")) {
                    String rest = scriptKey.substring(prefix.length() + 1);
                    if (recursive || !rest.contains("/")) {
                        matches.add(scriptKey.replace('/', '.'));
                    }
                }
            }
            Collections.sort(matches);
            LuaTable out = new LuaTable(budget);
            for (int i = 0; i < matches.size(); i++) {
                out.rawSet(i + 1, LuaValue.of(matches.get(i)));
            }
            return LuaValues.single(out);
        }));

        LuaFunction logJsonFn = LuaFunction.nativeFn("logJson", (v, a) -> {
            LuaValue toJson = v.globals().rawGet("toJson");
            LuaValue res = LuaValues.first(v.invoke(toJson, LuaValues.arg(a, 0)));
            pendingLogs.add(res.asString());
            return LuaValues.empty();
        });
        g.rawSet("logJson", logJsonFn);
        g.rawSet("printJson", logJsonFn);

        LuaFunction logTableFn = LuaFunction.nativeFn("logTable", (v, a) -> {
            LuaValue target = LuaValues.arg(a, 0);
            int maxDepth = LuaValues.arg(a, 1) == LuaValue.NIL ? 2 : Math.max(0, Math.min(8, (int) LuaValues.arg(a, 1).asDouble()));
            boolean silent = LuaValues.arg(a, 2) != LuaValue.NIL && LuaValues.arg(a, 2).isTruthy();
            String formatted = formatTable(target, maxDepth, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
            if (!silent) pendingLogs.add(formatted);
            return LuaValues.single(LuaValue.of(formatted));
        });
        g.rawSet("logTable", logTableFn);
        g.rawSet("printTable", logTableFn);
    }

    private String luaToString(LuaValue val) {
        LuaValue fn = vm.globals().rawGet("tostring");
        if (fn instanceof LuaFunction) {
            return LuaValues.first(vm.invoke(fn, val)).asString();
        }
        return val == null ? "nil" : val.toString();
    }

    private String formatTable(LuaValue val, int maxDepth, int depth, Set<LuaTable> visiting) {
        budget.step();
        if (!(val instanceof LuaTable tbl)) return luaToString(val);
        if (!visiting.add(tbl)) return "{<circular>}";
        if (depth >= maxDepth) {
            visiting.remove(tbl);
            return "{...}";
        }
        try {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (var entry : tbl.snapshotEntries()) {
                budget.step();
                if (!first) sb.append(", ");
                first = false;
                sb.append(luaToString(entry.getKey())).append(" = ");
                sb.append(formatTable(entry.getValue(), maxDepth, depth + 1, visiting));
                if (sb.length() > 8192) {
                    sb.append(", ...");
                    break;
                }
            }
            sb.append("}");
            return sb.toString();
        } finally {
            visiting.remove(tbl);
        }
    }

    private void installCosmeticState(LuaTable g) {
        LuaTable cs = new LuaTable(budget);
        cs.rawSet("get", LuaFunction.nativeFn("cosmetic_state:get", (v, a) -> {
            int idx = a.length >= 2 && a[0] == cs ? 1 : 0;
            String key = LuaValues.arg(a, idx).asString();
            return LuaValues.single(cosmeticState.getOrDefault(key, LuaValue.NIL));
        }));
        cs.rawSet("set", LuaFunction.nativeFn("cosmetic_state:set", (v, a) -> {
            int idx = a.length >= 2 && a[0] == cs ? 1 : 0;
            String key = LuaValues.arg(a, idx).asString();
            LuaValue val = LuaValues.arg(a, idx + 1);
            if (val == LuaValue.NIL) {
                throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.RUNTIME,
                        "cosmetic_state:set does not accept nil");
            }
            if (val instanceof LuaValue.Num n) {
                if (!Double.isFinite(n.value())) {
                    throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.RUNTIME,
                            "cosmetic_state:set requires a finite number");
                }
            } else if (!(val instanceof LuaValue.Bool || val instanceof LuaValue.Str)) {
                throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.RUNTIME,
                        "cosmetic_state:set accepts only boolean, finite number, or string");
            }
            int keyBytes = key.getBytes(StandardCharsets.UTF_8).length;
            int valBytes = val instanceof LuaValue.Str s ? s.value().getBytes(StandardCharsets.UTF_8).length : 8;
            int entryBytes = keyBytes + valBytes;
            if (entryBytes > COSMETIC_STATE_MAX_ENTRY_BYTES) {
                throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.MEMORY,
                        "cosmetic_state entry exceeds UTF-8 byte limit");
            }
            LuaValue prev = cosmeticState.get(key);
            int prevBytes = prev == null ? 0 : keyBytes + (prev instanceof LuaValue.Str ps ? ps.value().getBytes(StandardCharsets.UTF_8).length : 8);
            if (prev == null && cosmeticState.size() >= COSMETIC_STATE_MAX_ENTRIES) {
                throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.MEMORY,
                        "cosmetic_state entry count limit exceeded");
            }
            int nextTotal = cosmeticStateBytes - prevBytes + entryBytes;
            if (nextTotal > COSMETIC_STATE_MAX_TOTAL_BYTES) {
                throw new dev.spm.core.lua.LuaException(dev.spm.core.lua.LuaException.Reason.MEMORY,
                        "cosmetic_state total byte quota exceeded");
            }
            cosmeticState.put(key, val);
            cosmeticStateBytes = nextTotal;
            return LuaValues.single(cs);
        }));
        g.rawSet("cosmetic_state", cs);
    }

    private void installEvents(LuaTable g) {
        LuaTable eventsTbl = new LuaTable(budget);
        for (String standard : STANDARD_EVENTS) {
            events.computeIfAbsent(standard, ignored -> new ArrayList<>());
            eventProxies.put(standard, createEventProxy(standard));
        }
        eventsTbl.rawSet("getEvents", LuaFunction.nativeFn("events:getEvents", (v, a) -> {
            LuaTable map = new LuaTable(budget);
            for (var entry : eventProxies.entrySet()) {
                map.rawSet(entry.getKey(), entry.getValue());
            }
            return LuaValues.single(map);
        }));
        LuaTable eventsMeta = new LuaTable(budget);
        eventsMeta.rawSet("__index", LuaFunction.nativeFn("events.__index", (v, a) -> {
            String key = a[1].asString().toUpperCase(Locale.ROOT);
            return LuaValues.single(eventProxies.computeIfAbsent(key, this::createEventProxy));
        }));
        eventsMeta.rawSet("__newindex", LuaFunction.nativeFn("events.__newindex", (v, a) -> {
            String key = a[1].asString().toUpperCase(Locale.ROOT);
            if (a[2] instanceof LuaFunction fn) {
                events.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new EventEntry(fn, null));
            }
            return LuaValues.empty();
        }));
        eventsTbl.setMetatable(eventsMeta);
        g.rawSet("events", eventsTbl);
    }

    private LuaTable createEventProxy(String eventName) {
        LuaTable proxy = new LuaTable(budget);
        proxy.rawSet("register", LuaFunction.nativeFn("event:register", (v, a) -> {
            if (a.length >= 2 && a[1] instanceof LuaFunction fn) {
                String name = a.length >= 3 && a[2] != LuaValue.NIL ? a[2].asString() : null;
                events.computeIfAbsent(eventName, ignored -> new ArrayList<>()).add(new EventEntry(fn, name));
            }
            return LuaValues.empty();
        }));
        proxy.rawSet("remove", LuaFunction.nativeFn("event:remove", (v, a) -> {
            List<EventEntry> list = events.get(eventName);
            if (list == null || list.isEmpty() || a.length < 2 || a[1] == LuaValue.NIL) {
                return LuaValues.single(LuaValue.of(0L));
            }
            LuaValue target = a[1];
            int removed = 0;
            Iterator<EventEntry> it = list.iterator();
            if (target instanceof LuaFunction fn) {
                while (it.hasNext()) {
                    if (it.next().fn() == fn) {
                        it.remove();
                        removed++;
                    }
                }
            } else {
                String targetName = target.asString();
                while (it.hasNext()) {
                    if (targetName.equals(it.next().name())) {
                        it.remove();
                        removed++;
                    }
                }
            }
            return LuaValues.single(LuaValue.of((long) removed));
        }));
        proxy.rawSet("clear", LuaFunction.nativeFn("event:clear", (v, a) -> {
            List<EventEntry> list = events.get(eventName);
            if (list != null) list.clear();
            return LuaValues.empty();
        }));
        proxy.rawSet("getRegisteredCount", LuaFunction.nativeFn("event:count", (v, a) -> {
            List<EventEntry> list = events.get(eventName);
            if (list == null || list.isEmpty()) return LuaValues.single(LuaValue.of(0L));
            if (a.length >= 2 && a[1] != LuaValue.NIL) {
                String targetName = a[1].asString();
                long count = 0;
                for (EventEntry entry : list) {
                    if (targetName.equals(entry.name())) count++;
                }
                return LuaValues.single(LuaValue.of(count));
            }
            return LuaValues.single(LuaValue.of((long) list.size()));
        }));
        LuaTable proxyMeta = new LuaTable(budget);
        proxyMeta.rawSet("__len", LuaFunction.nativeFn("event.__len", (v, a) -> {
            List<EventEntry> list = events.get(eventName);
            return LuaValues.single(LuaValue.of((long) (list == null ? 0 : list.size())));
        }));
        proxy.setMetatable(proxyMeta);
        return proxy;
    }

    private void installModelsAndAnimations(LuaTable g) {
        LuaTable modelsTbl = new LuaTable(budget);
        LuaTable animsTbl = new LuaTable(budget);
        List<LuaTable> allClipProxies = new ArrayList<>();
        List<ClipInstance> allClipInstances = new ArrayList<>();
        for (ModelState ms : models) {
            LuaTable rootParts = buildModelPartTree(ms);
            modelsTbl.rawSet(ms.shortName, rootParts);
            if (!ms.modelKey.equals(ms.shortName)) modelsTbl.rawSet(ms.modelKey, rootParts);

            LuaTable clipGroup = new LuaTable(budget);
            for (var e : ms.animations.entrySet()) {
                LuaTable proxy = buildClipProxy(ms, e.getValue());
                clipGroup.rawSet(e.getKey(), proxy);
                allClipProxies.add(proxy);
                allClipInstances.add(e.getValue());
            }
            animsTbl.rawSet(ms.shortName, clipGroup);
            if (!ms.modelKey.equals(ms.shortName)) animsTbl.rawSet(ms.modelKey, clipGroup);
        }
        animsTbl.rawSet("getAnimations", LuaFunction.nativeFn("animations:getAnimations", (v, a) -> {
            LuaTable list = new LuaTable(budget);
            for (int i = 0; i < allClipProxies.size(); i++) {
                list.rawSet(i + 1, allClipProxies.get(i));
            }
            return LuaValues.single(list);
        }));
        animsTbl.rawSet("getPlaying", LuaFunction.nativeFn("animations:getPlaying", (v, a) -> {
            LuaTable list = new LuaTable(budget);
            int idx = 1;
            for (int i = 0; i < allClipInstances.size(); i++) {
                ClipInstance clip = allClipInstances.get(i);
                if (clip.playing && !clip.paused) {
                    list.rawSet(idx++, allClipProxies.get(i));
                }
            }
            return LuaValues.single(list);
        }));
        animsTbl.rawSet("stopAll", LuaFunction.nativeFn("animations:stopAll", (v, a) -> {
            for (ClipInstance clip : allClipInstances) {
                clip.stop();
            }
            return LuaValues.empty();
        }));
        g.rawSet("models", modelsTbl);
        g.rawSet("animations", animsTbl);
    }

    private LuaTable buildModelPartTree(ModelState ms) {
        Skeleton skel = ms.document.skeleton();
        int n = skel.boneCount();
        LuaTable[] partTables = new LuaTable[n];
        for (int i = 0; i < n; i++) {
            partTables[i] = buildBonePartProxy(ms, i, skel.names().get(i));
        }
        LuaTable container = new LuaTable(budget);
        for (int i = 0; i < n; i++) {
            int parent = skel.parent(i);
            String name = skel.names().get(i);
            if (parent < 0) {
                container.rawSet(name, partTables[i]);
            } else {
                partTables[parent].rawSet(name, partTables[i]);
            }
            container.rawSet(name, partTables[i]); // allow direct lookup too if root-skipped
        }
        return container;
    }

    private LuaTable buildBonePartProxy(ModelState ms, int boneIdx, String name) {
        LuaTable t = new LuaTable(budget);
        MutableBoneOverride ov = ms.boneOverrides[boneIdx];
        t.rawSet("getName", LuaFunction.nativeFn("part:getName", (v, a) -> LuaValues.single(LuaValue.of(name))));
        t.rawSet("setRot", LuaFunction.nativeFn("part:setRot", (v, a) -> {
            Vec r = FiguraVectorApi.extractVec3(a, 1);
            ov.rotDeg[0] = (float) r.x; ov.rotDeg[1] = (float) r.y; ov.rotDeg[2] = (float) r.z;
            ov.hasRot = true;
            return LuaValues.single(a[0]);
        }));
        t.rawSet("getRot", LuaFunction.nativeFn("part:getRot", (v, a) -> LuaValues.single(vecTuple(ov.rotDeg))));
        t.rawSet("setPos", LuaFunction.nativeFn("part:setPos", (v, a) -> {
            Vec p = FiguraVectorApi.extractVec3(a, 1);
            ov.posPx[0] = (float) p.x; ov.posPx[1] = (float) p.y; ov.posPx[2] = (float) p.z;
            ov.hasPos = true;
            return LuaValues.single(a[0]);
        }));
        t.rawSet("getPos", LuaFunction.nativeFn("part:getPos", (v, a) -> LuaValues.single(vecTuple(ov.posPx))));
        t.rawSet("setScale", LuaFunction.nativeFn("part:setScale", (v, a) -> {
            Vec s = a.length == 2 && a[1] instanceof LuaValue.Num num
                    ? new Vec(3, num.value(), num.value(), num.value(), 0)
                    : FiguraVectorApi.extractVec3(a, 1);
            ov.scale[0] = (float) s.x; ov.scale[1] = (float) s.y; ov.scale[2] = (float) s.z;
            ov.hasScale = true;
            return LuaValues.single(a[0]);
        }));
        t.rawSet("getScale", LuaFunction.nativeFn("part:getScale", (v, a) -> LuaValues.single(vecTuple(ov.scale))));
        t.rawSet("setVisible", LuaFunction.nativeFn("part:setVisible", (v, a) -> {
            ov.visible = LuaValues.arg(a, 1).isTruthy();
            return LuaValues.single(a[0]);
        }));
        t.rawSet("getVisible", LuaFunction.nativeFn("part:getVisible", (v, a) ->
                LuaValues.single(LuaValue.of(ov.visible == null || ov.visible))));
        t.rawSet("setColor", LuaFunction.nativeFn("part:setColor", (v, a) -> {
            Vec c = FiguraVectorApi.extractVec3(a, 1);
            int r = clampByte(c.x * 255.0), gg = clampByte(c.y * 255.0), b = clampByte(c.z * 255.0);
            int alpha = (ov.colorRgba >>> 24) & 0xFF;
            ov.colorRgba = (alpha << 24) | (b << 16) | (gg << 8) | r;
            return LuaValues.single(a[0]);
        }));
        t.rawSet("setOpacity", LuaFunction.nativeFn("part:setOpacity", (v, a) -> {
            int alpha = clampByte(LuaValues.arg(a, 1).asDouble() * 255.0);
            ov.colorRgba = (alpha << 24) | (ov.colorRgba & 0x00FFFFFF);
            return LuaValues.single(a[0]);
        }));
        t.rawSet("setPrimaryRenderType", LuaFunction.nativeFn("part:setPrimaryRenderType", (v, a) -> {
            ov.renderType = LuaValues.arg(a, 1) == LuaValue.NIL ? null : LuaValues.arg(a, 1).asString();
            return LuaValues.single(a[0]);
        }));
        t.rawSet("setParentType", LuaFunction.nativeFn("part:setParentType", (v, a) -> {
            ov.parentType = LuaValues.arg(a, 1) == LuaValue.NIL ? null : LuaValues.arg(a, 1).asString();
            return LuaValues.single(a[0]);
        }));
        return t;
    }

    private LuaTable buildClipProxy(ModelState ms, ClipInstance clip) {
        LuaTable t = new LuaTable(budget);
        t.rawSet("getName", LuaFunction.nativeFn("anim:getName", (v, a) -> LuaValues.single(LuaValue.of(clip.name))));
        t.rawSet("play", LuaFunction.nativeFn("anim:play", (v, a) -> { clip.play(); return LuaValues.single(a[0]); }));
        t.rawSet("stop", LuaFunction.nativeFn("anim:stop", (v, a) -> { clip.stop(); return LuaValues.single(a[0]); }));
        t.rawSet("pause", LuaFunction.nativeFn("anim:pause", (v, a) -> { clip.pause(); return LuaValues.single(a[0]); }));
        t.rawSet("restart", LuaFunction.nativeFn("anim:restart", (v, a) -> { clip.restart(); return LuaValues.single(a[0]); }));
        t.rawSet("setPlaying", LuaFunction.nativeFn("anim:setPlaying", (v, a) -> {
            if (LuaValues.arg(a, 1).isTruthy()) clip.play(); else clip.stop();
            return LuaValues.single(a[0]);
        }));
        t.rawSet("isPlaying", LuaFunction.nativeFn("anim:isPlaying", (v, a) -> LuaValues.single(LuaValue.of(clip.playing && !clip.paused))));
        t.rawSet("isPaused", LuaFunction.nativeFn("anim:isPaused", (v, a) -> LuaValues.single(LuaValue.of(clip.paused))));
        t.rawSet("isStopped", LuaFunction.nativeFn("anim:isStopped", (v, a) -> LuaValues.single(LuaValue.of(clip.isStopped()))));
        t.rawSet("isHolding", LuaFunction.nativeFn("anim:isHolding", (v, a) -> LuaValues.single(LuaValue.of(clip.isHolding()))));
        t.rawSet("getPlayState", LuaFunction.nativeFn("anim:getPlayState", (v, a) -> LuaValues.single(LuaValue.of(clip.playState()))));
        t.rawSet("setSpeed", LuaFunction.nativeFn("anim:setSpeed", (v, a) -> { clip.speed = LuaValues.arg(a, 1).asDouble(); return LuaValues.single(a[0]); }));
        t.rawSet("getSpeed", LuaFunction.nativeFn("anim:getSpeed", (v, a) -> LuaValues.single(LuaValue.of(clip.speed))));
        t.rawSet("setBlend", LuaFunction.nativeFn("anim:setBlend", (v, a) -> { clip.blend = LuaValues.arg(a, 1).asDouble(); return LuaValues.single(a[0]); }));
        t.rawSet("getBlend", LuaFunction.nativeFn("anim:getBlend", (v, a) -> LuaValues.single(LuaValue.of(clip.blend))));
        t.rawSet("setPriority", LuaFunction.nativeFn("anim:setPriority", (v, a) -> { clip.priority = (int) LuaValues.arg(a, 1).asDouble(); return LuaValues.single(a[0]); }));
        t.rawSet("getPriority", LuaFunction.nativeFn("anim:getPriority", (v, a) -> LuaValues.single(LuaValue.of((long) clip.priority))));
        t.rawSet("setLoop", LuaFunction.nativeFn("anim:setLoop", (v, a) -> { clip.loopMode = FiguraAnimationSupport.parseLoop(LuaValues.arg(a, 1).asString()); return LuaValues.single(a[0]); }));
        t.rawSet("getLoop", LuaFunction.nativeFn("anim:getLoop", (v, a) -> LuaValues.single(LuaValue.of(clip.loopMode.name()))));
        t.rawSet("setTime", LuaFunction.nativeFn("anim:setTime", (v, a) -> { clip.time = LuaValues.arg(a, 1).asDouble(); return LuaValues.single(a[0]); }));
        t.rawSet("getTime", LuaFunction.nativeFn("anim:getTime", (v, a) -> LuaValues.single(LuaValue.of(clip.time))));
        t.rawSet("getLength", LuaFunction.nativeFn("anim:getLength", (v, a) -> LuaValues.single(LuaValue.of(clip.length))));
        t.rawSet("sample", LuaFunction.nativeFn("anim:sample", (v, a) -> {
            String boneName = extractBoneName(a, 1);
            double sampleTime = a.length >= 3 && a[2] != LuaValue.NIL ? a[2].asDouble() : clip.time;
            int boneIdx = boneName == null ? -1 : ms.document.skeleton().names().indexOf(boneName);
            FiguraAnimationSupport.SampledBone sampled = boneIdx >= 0
                    ? clip.sample(boneIdx, sampleTime, animBudget)
                    : new FiguraAnimationSupport.SampledBone(new double[]{0, 0, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1}, false);
            LuaTable out = new LuaTable(budget);
            out.rawSet("pos", makeVec(sampled.posPx()[0], sampled.posPx()[1], sampled.posPx()[2]));
            out.rawSet("rot", makeVec(sampled.rotDeg()[0], sampled.rotDeg()[1], sampled.rotDeg()[2]));
            out.rawSet("scale", makeVec(sampled.scale()[0], sampled.scale()[1], sampled.scale()[2]));
            out.rawSet("driven", LuaValue.of(sampled.driven()));
            return LuaValues.single(out);
        }));
        return t;
    }

    private String extractBoneName(LuaValue[] args, int idx) {
        LuaValue raw = LuaValues.arg(args, idx);
        if (raw == LuaValue.NIL) return null;
        if (raw instanceof LuaValue.Str s) return s.value();
        if (raw instanceof LuaTable partTbl) {
            LuaValue getNameFn = partTbl.rawGet("getName");
            if (getNameFn instanceof LuaFunction) {
                LuaValue res = LuaValues.first(vm.invoke(getNameFn, partTbl));
                return res == LuaValue.NIL ? null : res.asString();
            }
        }
        return raw.asString();
    }

    private void installVanillaModel(LuaTable g) {
        LuaTable vmTbl = new LuaTable(budget);
        for (String name : VANILLA_PART_NAMES) {
            var state = new MutableVanillaPart();
            vanillaParts.put(name, state);
            LuaTable pt = new LuaTable(budget);
            pt.rawSet("setVisible", LuaFunction.nativeFn("vanilla:setVisible", (v, a) -> { state.visible = LuaValues.arg(a, 1).isTruthy(); return LuaValues.single(a[0]); }));
            pt.rawSet("getVisible", LuaFunction.nativeFn("vanilla:getVisible", (v, a) -> LuaValues.single(LuaValue.of(state.visible))));
            pt.rawSet("setRot", LuaFunction.nativeFn("vanilla:setRot", (v, a) -> {
                Vec r = FiguraVectorApi.extractVec3(a, 1);
                state.rotDeg[0] = (float) r.x; state.rotDeg[1] = (float) r.y; state.rotDeg[2] = (float) r.z;
                return LuaValues.single(a[0]);
            }));
            pt.rawSet("getRot", LuaFunction.nativeFn("vanilla:getRot", (v, a) -> LuaValues.single(vecTuple(state.rotDeg))));
            pt.rawSet("setPos", LuaFunction.nativeFn("vanilla:setPos", (v, a) -> {
                Vec p = FiguraVectorApi.extractVec3(a, 1);
                state.posPx[0] = (float) p.x; state.posPx[1] = (float) p.y; state.posPx[2] = (float) p.z;
                return LuaValues.single(a[0]);
            }));
            pt.rawSet("getPos", LuaFunction.nativeFn("vanilla:getPos", (v, a) -> LuaValues.single(vecTuple(state.posPx))));
            pt.rawSet("setScale", LuaFunction.nativeFn("vanilla:setScale", (v, a) -> {
                Vec s = FiguraVectorApi.extractVec3(a, 1);
                state.scale[0] = (float) s.x; state.scale[1] = (float) s.y; state.scale[2] = (float) s.z;
                return LuaValues.single(a[0]);
            }));
            pt.rawSet("getScale", LuaFunction.nativeFn("vanilla:getScale", (v, a) -> LuaValues.single(vecTuple(state.scale))));
            vmTbl.rawSet(name, pt);
        }
        g.rawSet("vanilla_model", vmTbl);
    }

    private void installPlayerWorldClientRendererSoundsParticlesPings(LuaTable g) {
        LuaTable player = new LuaTable(budget);
        player.rawSet("isLoaded", LuaFunction.nativeFn("player:isLoaded", (v, a) -> LuaValues.single(LuaValue.TRUE)));
        player.rawSet("getName", LuaFunction.nativeFn("player:getName", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.playerName()))));
        player.rawSet("getUUID", LuaFunction.nativeFn("player:getUUID", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.playerUuid()))));
        player.rawSet("getPos", LuaFunction.nativeFn("player:getPos", (v, a) -> LuaValues.single(makeVec(currentSnapshot.x(), currentSnapshot.y(), currentSnapshot.z()))));
        player.rawSet("getVelocity", LuaFunction.nativeFn("player:getVelocity", (v, a) -> LuaValues.single(makeVec(currentSnapshot.velX(), currentSnapshot.velY(), currentSnapshot.velZ()))));
        player.rawSet("getRot", LuaFunction.nativeFn("player:getRot", (v, a) -> LuaValues.single(makeVec(currentSnapshot.pitch(), currentSnapshot.yaw()))));
        player.rawSet("getBodyYaw", LuaFunction.nativeFn("player:getBodyYaw", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.bodyYaw()))));
        player.rawSet("getHealth", LuaFunction.nativeFn("player:getHealth", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.health()))));
        player.rawSet("getMaxHealth", LuaFunction.nativeFn("player:getMaxHealth", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.maxHealth()))));
        player.rawSet("isCrouching", LuaFunction.nativeFn("player:isCrouching", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.crouching()))));
        player.rawSet("isSprinting", LuaFunction.nativeFn("player:isSprinting", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.sprinting()))));
        player.rawSet("isSwimming", LuaFunction.nativeFn("player:isSwimming", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.swimming()))));
        player.rawSet("isFlying", LuaFunction.nativeFn("player:isFlying", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.flying()))));
        player.rawSet("isOnGround", LuaFunction.nativeFn("player:isOnGround", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.onGround()))));
        player.rawSet("isSwingingArm", LuaFunction.nativeFn("player:isSwingingArm", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.swingingArm()))));
        player.rawSet("getHeldItem", LuaFunction.nativeFn("player:getHeldItem", (v, a) -> {
            boolean offhand = LuaValues.arg(a, 1).isTruthy();
            String id = offhand ? currentSnapshot.offHandItem() : currentSnapshot.mainHandItem();
            LuaTable item = new LuaTable(budget);
            item.rawSet("id", LuaValue.of(id));
            item.rawSet("getName", LuaFunction.nativeFn("item:getName", (vv, aa) -> LuaValues.single(LuaValue.of(id))));
            return LuaValues.single(item);
        }));
        g.rawSet("player", player);

        LuaTable world = new LuaTable(budget);
        world.rawSet("getTime", LuaFunction.nativeFn("world:getTime", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.worldTime()))));
        world.rawSet("getRainGradient", LuaFunction.nativeFn("world:getRainGradient", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.rainGradient()))));
        g.rawSet("world", world);

        LuaTable client = new LuaTable(budget);
        client.rawSet("getFPS", LuaFunction.nativeFn("client:getFPS", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.fps()))));
        g.rawSet("client", client);

        LuaTable host = new LuaTable(budget);
        host.rawSet("isHost", LuaFunction.nativeFn("host:isHost", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.isHost()))));
        host.rawSet("setActionbar", LuaFunction.nativeFn("host:setActionbar", (v, a) -> {
            pendingEffects.add(new EffectCommand("ACTIONBAR", Map.of("text", LuaValues.arg(a, 1).asString())));
            return LuaValues.single(a[0]);
        }));
        g.rawSet("host", host);

        LuaTable renderer = new LuaTable(budget);
        renderer.rawSet("setShadowRadius", LuaFunction.nativeFn("renderer:setShadowRadius", (v, a) -> {
            pendingEffects.add(new EffectCommand("RENDERER", Map.of("shadowRadius", LuaValues.arg(a, 1).asDouble())));
            return LuaValues.single(a[0]);
        }));
        renderer.rawSet("setRenderHUD", LuaFunction.nativeFn("renderer:setRenderHUD", (v, a) -> {
            pendingEffects.add(new EffectCommand("RENDERER", Map.of("renderHud", LuaValues.arg(a, 1).isTruthy())));
            return LuaValues.single(a[0]);
        }));
        g.rawSet("renderer", renderer);

        LuaTable sounds = new LuaTable(budget);
        sounds.rawSet("playSound", LuaFunction.nativeFn("sounds:playSound", (v, a) -> {
            String id = LuaValues.arg(a, 1).asString();
            Vec pos = a.length >= 3 && a[2] != LuaValue.NIL ? FiguraVectorApi.extractVec3(a, 2)
                    : new Vec(3, currentSnapshot.x(), currentSnapshot.y(), currentSnapshot.z(), 0);
            double vol = LuaValues.arg(a, 3) == LuaValue.NIL ? 1.0 : LuaValues.arg(a, 3).asDouble();
            double pitch = LuaValues.arg(a, 4) == LuaValue.NIL ? 1.0 : LuaValues.arg(a, 4).asDouble();
            pendingEffects.add(new EffectCommand("SOUND", Map.of(
                    "id", id, "x", pos.x, "y", pos.y, "z", pos.z, "volume", vol, "pitch", pitch)));
            return LuaValues.single(a[0]);
        }));
        sounds.rawSet("stopSound", LuaFunction.nativeFn("sounds:stopSound", (v, a) -> {
            String id = LuaValues.arg(a, 1) == LuaValue.NIL ? "" : LuaValues.arg(a, 1).asString();
            pendingEffects.add(new EffectCommand("STOP_SOUND", Map.of("id", id)));
            return LuaValues.single(a[0]);
        }));
        g.rawSet("sounds", sounds);

        LuaTable particles = new LuaTable(budget);
        particles.rawSet("newParticle", LuaFunction.nativeFn("particles:newParticle", (v, a) -> {
            String id = LuaValues.arg(a, 1).asString();
            Vec pos = a.length >= 3 && a[2] != LuaValue.NIL ? FiguraVectorApi.extractVec3(a, 2) : new Vec(3, 0, 0, 0, 0);
            pendingEffects.add(new EffectCommand("PARTICLE", Map.of("id", id, "x", pos.x, "y", pos.y, "z", pos.z)));
            return LuaValues.single(a[0]);
        }));
        g.rawSet("particles", particles);

        LuaTable pings = new LuaTable(budget);
        LuaTable pingsMeta = new LuaTable(budget);
        pingsMeta.rawSet("__newindex", LuaFunction.nativeFn("pings.__newindex", (v, a) -> {
            String name = a[1].asString();
            if (a[2] instanceof LuaFunction fn) {
                pingHandlers.put(name, fn);
            }
            return LuaValues.empty();
        }));
        pingsMeta.rawSet("__index", LuaFunction.nativeFn("pings.__index", (v, a) -> {
            String name = a[1].asString();
            return LuaValues.single(LuaFunction.nativeFn("ping:" + name, (vv, aa) -> {
                pendingEffects.add(new EffectCommand("PING", Map.of("name", name, "argCount", aa.length)));
                LuaFunction handler = pingHandlers.get(name);
                return handler != null ? vm.invoke(handler, aa) : LuaValues.empty();
            }));
        }));
        pings.setMetatable(pingsMeta);
        g.rawSet("pings", pings);

        LuaTable avatar = new LuaTable(budget);
        avatar.rawSet("getEntityName", LuaFunction.nativeFn("avatar:getEntityName", (v, a) -> LuaValues.single(LuaValue.of(currentSnapshot.playerName()))));
        g.rawSet("avatar", avatar);
    }

    private LuaValue makeVec(double x, double y, double z) {
        LuaValue fn = vm.globals().rawGet("vec");
        return LuaValues.first(vm.invoke(fn, LuaValue.of(x), LuaValue.of(y), LuaValue.of(z)));
    }

    private LuaValue makeVec(double x, double y) {
        LuaValue fn = vm.globals().rawGet("vec");
        return LuaValues.first(vm.invoke(fn, LuaValue.of(x), LuaValue.of(y)));
    }

    private LuaValue vecTuple(float[] arr) {
        return makeVec(arr[0], arr[1], arr[2]);
    }

    private static String normalizeScriptKey(String path) {
        String s = path.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        if (s.toLowerCase(Locale.ROOT).endsWith(".lua")) s = s.substring(0, s.length() - 4);
        return s;
    }

    private static String stripExtension(String path) {
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = file.lastIndexOf('.');
        return dot > 0 ? file.substring(0, dot) : file;
    }

    private static int clampByte(double v) {
        return Math.max(0, Math.min(255, (int) Math.round(v)));
    }
}
