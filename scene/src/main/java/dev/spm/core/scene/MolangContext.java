package dev.spm.core.scene;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** One owner-confined script state; query snapshots are immutable and children share state and budget. */
public final class MolangContext {
    private static final Map<String, MolangValue> CTRL_CONSTANTS = Map.of(
            "ctrl.state_continue", MolangValue.number(2),
            "ctrl.state_stop", MolangValue.number(3),
            "ctrl.state_pause", MolangValue.number(4),
            "ctrl.state_bypass", MolangValue.number(5),
            "ctrl.loop", MolangValue.number(10),
            "ctrl.play_once", MolangValue.number(11),
            "ctrl.hold_on_last_frame", MolangValue.number(12));
    private final Map<String, Double> queries;
    private final Map<String, Double> queryOverrides;
    private final double ovLifeTime;
    private final double ovDeltaTime;
    private final double ovAnimTime;
    private final double ovAllAnimFinished;
    private final double ovAnyAnimFinished;
    private final double ovStateTime;
    private final double ovAnimFinished;
    VarStore varStore;
    private final MolangBindings bindings;
    private MolangPhysics physics;
    /** When an owner advances physics at render cadence, overlays only read the shared clock. */
    private boolean physicsExternallyDriven;
    private final boolean effectsAllowed;
    private static final java.util.Set<String> EFFECTS=java.util.Set.of("ysm.sync","ysm.defer","ysm.play_sound","ysm.stop_sound","ysm.stop_all_sounds","ysm.particle","ysm.abs_particle","ysm.bone_color","ysm.bone_transparency","ysm.bone_glow","ctrl.set_animation","ctrl.set_beginning_transition_length","ctrl.reset","ctrl.indicate_reload");
    private static final java.util.Set<String> SOUND_RESULTS=java.util.Set.of("ysm.play_sound","ysm.stop_sound","ysm.stop_all_sounds");
    static void checkArity(String name,int count) {
        boolean valid=switch(name) {
            case "ysm.play_sound" -> count>=2 && count<=5;
            case "ysm.stop_sound", "ctrl.set_animation" -> count==1 || count==2;
            case "ysm.stop_all_sounds" -> count<=1;
            case "ysm.sync" -> count<=16;
            case "ysm.bone_color" -> count==4;
            case "ysm.bone_transparency", "ysm.bone_glow" -> count==2;
            case "ctrl.reset", "ctrl.indicate_reload" -> count==0;
            case "ctrl.set_beginning_transition_length", "query.position", "query.position_delta" -> count==1;
            case "ysm.particle", "ysm.abs_particle" -> count>=1;
            case "ysm.first_order", "ysm.second_order" -> count>=2;
            case "ysm.perlin_noise" -> count>=2 && count<=3;
            default -> true;
        };
        if(!valid) throw new MolangException(MolangException.Reason.ARITY,"Wrong arity: "+name);
    }
    static boolean isSuppressibleCall(String name) {
        return EFFECTS.contains(name) || codedCommand(name);
    }
    MolangValue suppressedEffect(String name) {
        if (!name.isEmpty() && name.charAt(0) == 'q') return null;
        if(codedCommand(name))return codedControl==null?MolangValue.missing():null;
        if(name.equals("ysm.defer"))return null; // Deferred handlers are local simulation, not Host effects.
        if(name.equals("ysm.sync") && hookState.syncMode==SceneInputs.SyncMode.NONE)return MolangValue.missing();
        if(effectsAllowed || !EFFECTS.contains(name)) return null;
        return SOUND_RESULTS.contains(name)?MolangValue.bool(false):MolangValue.missing();
    }

    private final java.util.List<PendingCall> pending;
    private record PendingCall(long step,String name,String resource,Map<String,Double> parameters,java.util.List<MolangValue> arguments,String scope) { }
    private final Map<String, MolangProgram> functions;
    private final Map<String, MolangValue> parameters;
    private final MolangValue[] positionalArgs;
    private final ScriptBudget budget;
    private RandomState random;
    private HookState hookState=new HookState(MolangHooks.empty(),SceneInputs.SyncMode.HOST);
    private int[] deferredCount={0};
    void retainedDeferred(int count) {
        if(count<0||count>4096-deferredCount[0])throw new MolangException(MolangException.Reason.CAPACITY,"Aggregate deferred capacity exceeded");
        deferredCount[0]+=count;
    }
    private static final class HookState {
        final MolangHooks handlers;
        Map<MolangHooks.Phase,java.util.List<MolangValue>> phaseArguments=Map.of();
        final SceneInputs.SyncMode syncMode;
        final java.util.List<java.util.List<MolangValue>> deferred;
        HookState(MolangHooks handlers,SceneInputs.SyncMode syncMode) {this(handlers,syncMode,new java.util.ArrayList<>());}
        HookState(MolangHooks handlers,SceneInputs.SyncMode syncMode,java.util.List<java.util.List<MolangValue>> deferred) {this.handlers=Objects.requireNonNull(handlers);this.syncMode=Objects.requireNonNull(syncMode);this.deferred=deferred;}
    }
    private CodedControl codedControl;
    private String controllerScope="";
    private int boneScope=-1;
    private Map<String,MolangValue> contextVariables;
    private StepTimelineDedup timelineDedup;
    private TimelineBudget.Planner timelinePlanner;
    private MolangContext shareHooks(MolangContext child) {child.hookState=hookState;child.deferredCount=deferredCount;child.codedControl=codedControl;child.controllerScope=controllerScope;child.boneScope=boneScope;child.contextVariables=contextVariables;child.timelineDedup=timelineDedup;child.timelinePlanner=timelinePlanner;child.physicsExternallyDriven=physicsExternallyDriven;return child;}
    void timelinePlanner(TimelineBudget.Planner planner) {timelinePlanner=planner;}
    TimelineBudget.Planner timelinePlanner() {return timelinePlanner;}
    /** Render-clock owners advance the shared filter state once per evaluation; step overlays must not re-advance it. */
    void physicsExternallyDriven(boolean value) {physicsExternallyDriven=value;}
    boolean physicsExternallyDriven() {return physicsExternallyDriven;}
    void advancePhysics(double seconds) {physics.advance(seconds,budget);}

    /**
     * Owner-private savepoint used to contain a single controller/program failure. It captures the
     * mutable candidate state touched by script evaluation: variable slots, spring filters, random
     * state, queued effects and deferred calls. Engine samples are kept by the caller's candidate
     * copy. Checkpoints are short-lived and never escape a frame.
     */
    static final class Checkpoint {
        private final VarStore variables;
        private final MolangPhysics physics;
        private final long random;
        private final int pendingSize;
        private final java.util.List<java.util.List<MolangValue>> deferred;
        private final int deferredCount;
        private Checkpoint(MolangContext context) {
            this.variables=context.varStore.freezeCopy();
            this.physics=context.physics.copy();
            this.random=context.random.state;
            this.pendingSize=context.pending.size();
            this.deferred=java.util.List.copyOf(context.hookState.deferred);
            this.deferredCount=context.deferredCount[0];
        }
    }
    Checkpoint checkpoint() { return new Checkpoint(this); }
    void restore(Checkpoint checkpoint) {
        // These objects are shared by every overlay of the frame. Restore them in place so the
        // owner and later controllers observe the rollback instead of a detached replacement.
        varStore.restoreFrom(checkpoint.variables);
        physics.restoreFrom(checkpoint.physics);
        random.state=checkpoint.random;
        while (pending.size()>checkpoint.pendingSize) pending.remove(pending.size()-1);
        hookState.deferred.clear();
        for (var call:checkpoint.deferred) hookState.deferred.add(call);
        deferredCount[0]=checkpoint.deferredCount;
    }
    int boneScope() {return boneScope;}
    void boneScope(int value) {boneScope=value;}
    void timelineDedup(StepTimelineDedup dedup) {timelineDedup=dedup;}
    void beginTimelineInvocation() {if (timelineDedup != null) timelineDedup.beginInvocation();}
    boolean claimTimelineEvent(PoseAnimationLibrary.Event event) {return timelineDedup == null || timelineDedup.claim(event);}
    MolangContext memberScope(String name,Map<String,MolangValue> contextState,java.util.List<java.util.List<MolangValue>> deferred) {
        MolangContext child=shareHooks(new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,ovAnimTime,ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
        child.controllerScope=name;child.contextVariables=contextState;child.hookState=new HookState(hookState.handlers,hookState.syncMode,deferred);child.hookState.phaseArguments=hookState.phaseArguments;return child;
    }
    MolangContext overlayMember(String name,Map<String,MolangValue> contextState,java.util.List<java.util.List<MolangValue>> deferred,
                                double lifeTime,double deltaTime,double animTime,boolean finished) {
        double lt = finite(lifeTime);
        if (!physicsExternallyDriven) physics.advance(lt, budget);
        double fin = finished ? 1.0 : 0.0;
        MolangContext child=shareHooks(new MolangContext(queries,queryOverrides,lt,finite(deltaTime),finite(animTime),fin,fin,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
        child.controllerScope=name;child.contextVariables=contextState;child.hookState=new HookState(hookState.handlers,hookState.syncMode,deferred);child.hookState.phaseArguments=hookState.phaseArguments;return child;
    }
    MolangContext overlayStep(double lifeTime, double deltaTime) {
        double lt = finite(lifeTime);
        if (!physicsExternallyDriven) physics.advance(lt, budget);
        return shareHooks(new MolangContext(queries,queryOverrides,lt,finite(deltaTime),ovAnimTime,ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayLifeTime(double lifeTime) {
        double lt = finite(lifeTime);
        if (!physicsExternallyDriven) physics.advance(lt, budget);
        return shareHooks(new MolangContext(queries,queryOverrides,lt,ovDeltaTime,ovAnimTime,ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayEvent(double animTime, double lifeTime, double deltaTime) {
        double lt = finite(lifeTime);
        if (!physicsExternallyDriven) physics.advance(lt, budget);
        return shareHooks(new MolangContext(queries,queryOverrides,lt,finite(deltaTime),finite(animTime),ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayAnimTime(double animTime) {
        return shareHooks(new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,finite(animTime),ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayControllerState(double elapsed, boolean anyFinished, boolean allFinished) {
        double el = finite(elapsed);
        return shareHooks(new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,el,allFinished ? 1.0 : 0.0,anyFinished ? 1.0 : 0.0,el,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayAnimFinished(boolean finished) {
        return shareHooks(new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,ovAnimTime,ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,finished ? 1.0 : 0.0,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayAnimTimeAndFinished(double animTime, boolean finished) {
        return shareHooks(new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,finite(animTime),ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,finished ? 1.0 : 0.0,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangContext overlayPlayerStep(double animTime, double lifeTime, double deltaTime, boolean finished) {
        double lt = finite(lifeTime);
        if (!physicsExternallyDriven) physics.advance(lt, budget);
        return shareHooks(new MolangContext(queries,queryOverrides,lt,finite(deltaTime),finite(animTime),ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,finished ? 1.0 : 0.0,varStore,functions,parameters,positionalArgs,budget,random,bindings,physics,effectsAllowed,pending));
    }
    MolangValue contextVariable(String name) {return contextVariables==null?parameter(name):lookup(contextVariables,name);}
    MolangValue contextVariableSimple(String name) {
        if (contextVariables == null) return parameter(name);
        MolangValue exact = contextVariables.get(name);
        return exact != null ? exact : MolangValue.missing();
    }
    MolangValue contextVariable2(String fullName, String parent, String child) {
        if (contextVariables == null) return parameter(fullName);
        return lookup2(contextVariables, fullName, parent, child);
    }
    void contextVariable(String name,MolangValue value) {if(contextVariables!=null)assignUnindexed(contextVariables,name,value,true,true);}
    void contextVariableSimple(String name,MolangValue value) {if(contextVariables!=null)assignUnindexed(contextVariables,name,value,true,true);}
    void contextVariable2(String fullName,String parent,String child,MolangValue value,int[] depth) {
        if (contextVariables != null) assignUnindexed2(contextVariables, fullName, parent, child, value, true, true, depth);
    }
    static boolean codedCommand(String name) { return name.equals("ctrl.set_animation")||name.equals("ctrl.set_beginning_transition_length")||name.equals("ctrl.reset")||name.equals("ctrl.indicate_reload"); }
    boolean hasCodedControl() {return codedControl!=null;}
    void codedControl(CodedControl value) {codedControl=value;}

    public MolangContext(Map<String, Double> queries, Map<String, Double> variables,
                         Map<String, MolangProgram> functions, ScriptBudget budget) {
        this(queries, variables, functions, budget, 0);
    }
    public MolangContext(Map<String, Double> queries, Map<String, Double> variables,
                         Map<String, MolangProgram> functions, ScriptBudget budget, long randomSeed) {
        this(boundedCopy(queries), VarStore.fromNumericMap(variables), functionCopy(functions), Map.of(), budget, new RandomState(randomSeed), MolangBindings.empty(), new MolangPhysics(),true,new java.util.ArrayList<>());
    }
    private MolangContext(Map<String, Double> queries, VarStore varStore,
                          Map<String, MolangProgram> functions, Map<String, MolangValue> parameters, ScriptBudget budget, RandomState random, MolangBindings bindings, MolangPhysics physics,boolean effectsAllowed,java.util.List<PendingCall> pending) {
        this(Collections.unmodifiableMap(queries), null, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, varStore, functions, parameters, null, budget, random, bindings, physics, effectsAllowed, pending);
    }
    private MolangContext(Map<String, Double> queries, Map<String, Double> queryOverrides,
                          double ovLifeTime, double ovDeltaTime, double ovAnimTime, double ovAllAnimFinished, double ovAnyAnimFinished,
                          double ovStateTime, double ovAnimFinished,
                          VarStore varStore,
                          Map<String, MolangProgram> functions, Map<String, MolangValue> parameters, MolangValue[] positionalArgs, ScriptBudget budget, RandomState random, MolangBindings bindings, MolangPhysics physics,boolean effectsAllowed,java.util.List<PendingCall> pending) {
        this.queries = queries;
        this.queryOverrides = queryOverrides;
        this.ovLifeTime = ovLifeTime;
        this.ovDeltaTime = ovDeltaTime;
        this.ovAnimTime = ovAnimTime;
        this.ovAllAnimFinished = ovAllAnimFinished;
        this.ovAnyAnimFinished = ovAnyAnimFinished;
        this.ovStateTime = ovStateTime;
        this.ovAnimFinished = ovAnimFinished;
        this.varStore = varStore;
        this.functions = functions;
        this.parameters = parameters;
        this.positionalArgs = positionalArgs;
        this.budget = Objects.requireNonNull(budget);
        this.random = random;
        this.bindings=bindings; this.physics=physics; this.effectsAllowed=effectsAllowed; this.pending=pending;
    }
    public MolangContext child(Map<String, Double> childQueries) {
        return shareHooks(new MolangContext(Collections.unmodifiableMap(boundedCopy(childQueries)), null, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, varStore, functions, parameters, positionalArgs, budget, random, bindings, physics,effectsAllowed,pending));
    }
    MolangContext overlay(Map<String, Double> overrides) {
        return overlayKnown(numericCopy(overrides));
    }
    /** Fast overlay for internal callers passing already-lowercase finite double entries. */
    MolangContext overlayKnown(Map<String, Double> lowercaseOverrides) {
        double lt = this.ovLifeTime;
        double dt = this.ovDeltaTime;
        double at = this.ovAnimTime;
        double aaf = this.ovAllAnimFinished;
        double anyf = this.ovAnyAnimFinished;
        double st = this.ovStateTime;
        double af = this.ovAnimFinished;
        Map<String, Double> extra = null;
        for (var entry : lowercaseOverrides.entrySet()) {
            String k = entry.getKey();
            double v = finite(entry.getValue());
            switch (k) {
                case "life_time" -> { lt = v; if (!physicsExternallyDriven) physics.advance(v, budget); }
                case "delta_time" -> dt = v;
                case "anim_time" -> at = v;
                case "all_animations_finished" -> aaf = v;
                case "any_animation_finished" -> anyf = v;
                case "state_time" -> st = v;
                case "animation_finished" -> af = v;
                default -> {
                    if (extra == null) {
                        extra = queryOverrides == null
                                ? new HashMap<>(Math.max(4, lowercaseOverrides.size() * 2))
                                : new HashMap<>(queryOverrides.size() + lowercaseOverrides.size() + 2);
                        if (queryOverrides != null) extra.putAll(queryOverrides);
                    }
                    extra.put(k, v);
                }
            }
        }
        Map<String, Double> nextOverrides = extra != null ? extra : queryOverrides;
        return shareHooks(new MolangContext(queries, nextOverrides, lt, dt, at, aaf, anyf, st, af, varStore, functions, parameters, positionalArgs, budget, random, bindings, physics, effectsAllowed, pending));
    }
    MolangContext sampling(Map<String,Double> overrides) {
        // Random-access library sampling has no persistent simulation clock.
        var context=new MolangContext(queries,queryOverrides,ovLifeTime,ovDeltaTime,ovAnimTime,ovAllAnimFinished,ovAnyAnimFinished,ovStateTime,ovAnimFinished,varStore,functions,parameters,positionalArgs,budget,random,bindings,new MolangPhysics(),false,new java.util.ArrayList<>());
        return context.overlay(overrides);
    }
    MolangContext invocation(Map<String, MolangValue> arguments) {
        return shareHooks(new MolangContext(queries, queryOverrides, ovLifeTime, ovDeltaTime, ovAnimTime, ovAllAnimFinished, ovAnyAnimFinished, ovStateTime, ovAnimFinished, varStore, functions,
                Collections.unmodifiableMap(new HashMap<>(arguments)), null, budget, random, bindings, physics,effectsAllowed,pending));
    }
    MolangContext invocation(MolangValue[] positional) {
        return shareHooks(new MolangContext(queries, queryOverrides, ovLifeTime, ovDeltaTime, ovAnimTime, ovAllAnimFinished, ovAnyAnimFinished, ovStateTime, ovAnimFinished, varStore, functions,
                Map.of(), positional, budget, random, bindings, physics,effectsAllowed,pending));
    }
    public ScriptBudget budget() { return budget; }
    public Map<String, Double> variables() {
        return varStore.toNumericMap();
    }
    public Map<String,MolangValue> typedVariables() { return varStore.toTypedMap(); }
    public MolangContext(SceneInputs inputs,Map<String,MolangValue> variables,Map<String,MolangProgram> functions,ScriptBudget budget) {
        this(inputs.queries(),VarStore.fromTypedMap(variables),functionCopy(functions),Map.of(),budget,new RandomState(0),inputs.bindings(),new MolangPhysics(),inputs.effectsAllowed(),new java.util.ArrayList<>());
        hookState=new HookState(MolangHooks.empty(),inputs.syncMode());hookState.phaseArguments=inputs.hookArguments();
    }
    MolangContext(SceneInputs inputs,MolangState prior,Map<String,MolangProgram> functions,ScriptBudget budget,long seed) {
        this(inputs.queries(),null,Double.NaN,Double.NaN,Double.NaN,Double.NaN,Double.NaN,Double.NaN,Double.NaN,prior.varStore.mutableCopy(),functions,Map.of(),null,budget,new RandomState(seed),inputs.bindings(),prior.physics.copy(),inputs.effectsAllowed(),new java.util.ArrayList<>());
        hookState=new HookState(MolangHooks.empty(),inputs.syncMode());hookState.phaseArguments=inputs.hookArguments();
    }
    MolangContext(SceneInputs inputs,MolangState prior,Map<String,MolangProgram> functions,ScriptBudget budget,long seed,MolangHooks hooks) {
        this(inputs,prior,functions,budget,seed);hookState=new HookState(hooks,inputs.syncMode());hookState.phaseArguments=inputs.hookArguments();
    }
    void initializeHooks() {invokeHooks(hookState.handlers.initialize(),hookState.phaseArguments.getOrDefault(MolangHooks.Phase.INITIALIZE,java.util.List.of()));}
    void beforeStepHooks() {invokeHooks(hookState.handlers.beforeStep(),hookState.phaseArguments.getOrDefault(MolangHooks.Phase.BEFORE_STEP,java.util.List.of()));}
    void afterStepHooks() {invokeHooks(hookState.handlers.afterStep(),hookState.phaseArguments.getOrDefault(MolangHooks.Phase.AFTER_STEP,java.util.List.of()));}
    void afterFrameHooks() {invokeHooks(hookState.handlers.afterFrame(),hookState.phaseArguments.getOrDefault(MolangHooks.Phase.AFTER_FRAME,java.util.List.of()));}
    private void invokeHooks(java.util.List<MolangProgram> programs,java.util.List<MolangValue> arguments) {
        if (programs.isEmpty()) return;
        MolangValue[] positional = arguments.isEmpty() ? EMPTY_ARGS : arguments.toArray(MolangValue[]::new);
        MolangContext invocation=invocation(positional);
        for(MolangProgram program:programs) {
            budget.enterFunction();
            try{program.evaluateValue(invocation);}finally{budget.leaveFunction();}
        }
    }
    private static final MolangValue[] EMPTY_ARGS = new MolangValue[0];
    void flushDeferred() {
        var initial=java.util.List.copyOf(hookState.deferred);hookState.deferred.clear();deferredCount[0]-=initial.size();
        try {
            for(int index=initial.size()-1;index>=0;index--) {
                budget.step();invokeHooks(hookState.handlers.defer(),initial.get(index));
            }
        } finally {deferredCount[0]-=hookState.deferred.size();hookState.deferred.clear();}
    }
    MolangState snapshot() { return new MolangState(varStore,physics); }
    long randomState() { return random.state; }
    private static final class RandomState {
        long state;
        RandomState(long state) { this.state = state; }
        long next() {
            long value = (state += 0x9E3779B97F4A7C15L);
            value = (value ^ (value >>> 30)) * 0xBF58476D1CE4E5B9L;
            value = (value ^ (value >>> 27)) * 0x94D049BB133111EBL;
            return value ^ (value >>> 31);
        }
    }
    double random(double first, double second) {
        double low = Math.min(first, second);
        double high = Math.max(first, second);
        if (low == high) return low;
        budget.step();
        double unit = (random.next() >>> 11) * 0x1.0p-53;
        double result = finite(low * (1 - unit) + high * unit);
        return result >= high ? Math.nextDown(high) : Math.max(low, result);
    }
    double randomInteger(double first, double second) {
        if (first < Integer.MIN_VALUE || first > Integer.MAX_VALUE || second < Integer.MIN_VALUE || second > Integer.MAX_VALUE) {
            throw new MolangException(MolangException.Reason.CAPACITY, "Random integer endpoints must fit int32");
        }
        long low = Math.min((int) first, (int) second);
        long high = Math.max((int) first, (int) second);
        long bound = high - low + 1L;
        if (bound <= 1L) return low;
        long bits;
        long result;
        do {
            budget.step();
            bits = random.next() >>> 1;
            result = bits % bound;
        } while (bits - result + bound - 1 < 0);
        return low + result;
    }
    double roll(double count, double low, double high, boolean integer) {
        long times = integer ? Math.round(Math.max(0, count)) : (long) Math.max(0, count);
        double result = 0;
        for (long i = 0; i < times; i++) {
            budget.step();
            result = finite(result + (integer ? randomInteger(low, high) : random(low, high)));
        }
        return result;
    }
    private double lookupFastOverride(String name) {
        int len = name.length();
        if (len == 9) {
            if (name.equals("life_time")) return ovLifeTime;
            if (name.equals("anim_time")) return ovAnimTime;
            return Double.NaN;
        }
        if (len == 10) {
            if (name.equals("delta_time")) return ovDeltaTime;
            if (name.equals("state_time")) return ovStateTime;
            return Double.NaN;
        }
        if (len == 18 && name.equals("animation_finished")) return ovAnimFinished;
        if (len == 23 && name.equals("all_animations_finished")) return ovAllAnimFinished;
        if (len == 22 && name.equals("any_animation_finished")) return ovAnyAnimFinished;
        return Double.NaN;
    }
    private Double lookupQuery(String name) {
        double fast = lookupFastOverride(name);
        if (!Double.isNaN(fast)) return fast;
        if (queryOverrides != null) {
            Double override = queryOverrides.get(name);
            if (override != null) return override;
        }
        return queries.get(name);
    }
    double queryNumber(String name) {
        double fast = lookupFastOverride(name);
        if (!Double.isNaN(fast)) return fast;
        if (queryOverrides != null) {
            Double override = queryOverrides.get(name);
            if (override != null) return override;
        }
        Double direct = queries.get(name);
        if (direct != null) return direct;
        MolangValue typed = bindings.valueNormalized("query." + name);
        return typed != MolangValue.Missing.INSTANCE ? typed.number() : 0.0;
    }
    MolangValue query(String name) {
        double fast = lookupFastOverride(name);
        if (!Double.isNaN(fast)) return MolangValue.number(fast);
        if (queryOverrides != null) {
            Double override = queryOverrides.get(name);
            if (override != null) return MolangValue.number(override);
        }
        Double direct = queries.get(name);
        if (direct != null) return MolangValue.number(direct);
        MolangValue typed=bindings.valueNormalized("query."+name);
        return typed!=MolangValue.Missing.INSTANCE?typed:MolangValue.Missing.INSTANCE;
    }
    double boundNumber(String name) {
        MolangValue constant = CTRL_CONSTANTS.get(name);
        if (constant != null) return constant.number();
        MolangValue typed = bindings.valueNormalized(name);
        if (typed != MolangValue.Missing.INSTANCE) return typed.number();
        Double direct = lookupQuery(name);
        return direct != null ? direct : 0.0;
    }
    MolangValue boundValue(String name) {
        MolangValue constant = CTRL_CONSTANTS.get(name);
        if (constant != null) return constant;
        MolangValue typed=bindings.valueNormalized(name);
        if (typed!=MolangValue.Missing.INSTANCE) return typed;
        Double direct = lookupQuery(name);
        return direct != null ? MolangValue.number(direct) : MolangValue.Missing.INSTANCE;
    }
    double queryPositionAxisNumber(String binding, int axis) {
        if (axis < 0 || axis > 2) return 0.0;
        MolangValue vector = bindings.valueNormalized(binding);
        if (vector != MolangValue.Missing.INSTANCE) {
            return vector.fieldLowercase(axis == 0 ? "x" : axis == 1 ? "y" : "z").number();
        }
        return bindings.call(binding, java.util.List.of(MolangValue.number(axis)), -1, controllerScope).number();
    }
    double callFirstOrder(String key, double input, double a) {
        if (key == null || key.isEmpty()) return 0.0;
        return physics.first(key, input, a, budget);
    }
    double callSecondOrder(String key, double input, double a, double b, double c) {
        if (key == null || key.isEmpty()) return 0.0;
        return physics.second(boneScope, key, input, a, b, c, budget);
    }
    boolean hasContextVariables() { return contextVariables != null; }
    MolangValue argument(int index) {
        if (positionalArgs != null) {
            return index >= 0 && index < positionalArgs.length ? positionalArgs[index] : MolangValue.missing();
        }
        return parameter("arg" + index);
    }
    MolangValue parameter(String name) {
        if (positionalArgs != null && name.length() >= 4
                && name.charAt(0) == 'a' && name.charAt(1) == 'r' && name.charAt(2) == 'g') {
            int dot = name.indexOf('.', 3);
            int end = dot < 0 ? name.length() : dot;
            int idx = parseNonNegativeInt(name, 3, end);
            if (idx >= 0) {
                MolangValue value = idx < positionalArgs.length ? positionalArgs[idx] : MolangValue.missing();
                return dot < 0 ? value : value.field(name.substring(dot + 1));
            }
        }
        return lookup(parameters, name);
    }
    static int parseNonNegativeInt(String s, int start, int end) {
        if (start >= end || (end - start > 1 && s.charAt(start) == '0')) return -1;
        int value = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            if (value > (Integer.MAX_VALUE - (c - '0')) / 10) return -1;
            value = value * 10 + (c - '0');
        }
        return value;
    }
    static MolangValue lookup(Map<String,MolangValue> values,String name) {
        MolangValue exact=values.get(name);
        if(exact!=null) return exact;
        for(int dot=name.lastIndexOf('.');dot>=0;dot=name.lastIndexOf('.',dot-1)) {
            MolangValue parent=values.get(name.substring(0,dot));
            if(parent!=null) return parent.field(name.substring(dot+1));
        }
        return MolangValue.missing();
    }
    /** Zero-allocation lookup for compile-time 2-segment dotted paths ({@code parent.child}). */
    static MolangValue lookup2(Map<String,MolangValue> values,String fullName,String parent,String child) {
        MolangValue owner = values.get(parent);
        if (owner instanceof MolangValue.StructValue) {
            return owner.fieldLowercase(child);
        }
        MolangValue exact = values.get(fullName);
        return exact != null ? exact : MolangValue.missing();
    }
    MolangValue variable(String name) { return varStore.getDottedValue(name); }
    MolangValue variableSimple(String name) {
        return varStore.getSimpleValue(name, VarStore.mixHash(name));
    }
    MolangValue variable2(String fullName,String parent,String child) {
        return varStore.get2Value(fullName, VarStore.mixHash(fullName), parent, VarStore.mixHash(parent), child);
    }
    void variable(String name,MolangValue value) {
        if (name.indexOf('.') >= 0) varStore.setDottedValue(name, value, this);
        else varStore.setSimpleValue(name, VarStore.mixHash(name), value, budget);
    }
    void variableDotted(String name,MolangValue value) { varStore.setDottedValue(name, value, this); }
    void variableSimple(String name,MolangValue value) { varStore.setSimpleValue(name, VarStore.mixHash(name), value, budget); }
    void variable2(String fullName,String parent,String child,MolangValue value,int[] depth) {
        varStore.set2Value(fullName, VarStore.mixHash(fullName), parent, VarStore.mixHash(parent), child, value, depth, this);
    }
    void temporary(Map<String,MolangValue> values,String name,MolangValue value,boolean mayHaveDotted) {
        assignUnindexed(values,name,value,false,mayHaveDotted);
    }
    void temporary2(Map<String,MolangValue> values,String fullName,String parent,String child,MolangValue value,boolean mayHaveDotted,int[] depth) {
        assignUnindexed2(values, fullName, parent, child, value, false, mayHaveDotted, depth);
    }
    void temporarySimple(Map<String,MolangValue> values,String name,MolangValue value,boolean mayHaveDotted) {
        if(value==MolangValue.missing()) { values.remove(name); return; }
        if(!values.containsKey(name) && values.size()>=4096)
            throw new MolangException(MolangException.Reason.CAPACITY,"Temporary capacity exceeded");
        if(mayHaveDotted && value instanceof MolangValue.StructValue && !values.isEmpty()) {
            removeShadowedDotted(values, name);
        }
        values.put(name,value);
    }
    private void assignUnindexed2(Map<String,MolangValue> values,String fullName,String parent,String child,MolangValue value,boolean persistent,boolean mayHaveDotted,int[] depth) {
        if (values.get(parent) instanceof MolangValue.StructValue owner) {
            values.put(parent, propertySingle(owner, child, value, depth));
            return;
        }
        if (value == MolangValue.missing()) { values.remove(fullName); return; }
        if (!values.containsKey(fullName) && values.size() >= 4096)
            throw new MolangException(MolangException.Reason.CAPACITY, persistent ? "Persistent variable capacity exceeded" : "Temporary capacity exceeded");
        if (mayHaveDotted && value instanceof MolangValue.StructValue && !values.isEmpty()) {
            removeShadowedDotted(values, fullName);
        }
        values.put(fullName, value);
    }
    MolangValue propertySingle(MolangValue.StructValue parent, String lowercaseKey, MolangValue value, int[] depth) {
        if (parent.fields() instanceof SmallFieldMap small) {
            SmallFieldMap updated = small.withFlatLowercase(lowercaseKey, value);
            if (updated != null) {
                budget.stepFast(depth);
                return updated == small ? parent : new MolangValue.StructValue(updated);
            }
        }
        return property(parent, lowercaseKey, value);
    }
    private void assignUnindexed(Map<String,MolangValue> values,String name,MolangValue value,boolean persistent,boolean mayHaveDotted) {
        int lastDot = name.lastIndexOf('.');
        if (lastDot >= 0) {
            for(int dot=lastDot;dot>=0;dot=name.lastIndexOf('.',dot-1)) {
                String prefix = name.substring(0,dot);
                if(values.get(prefix) instanceof MolangValue.StructValue parent) {
                    values.put(prefix,property(parent,name.substring(dot+1),value)); return;
                }
            }
        }
        if(value==MolangValue.missing()) { values.remove(name); return; }
        if(!values.containsKey(name) && values.size()>=4096)
            throw new MolangException(MolangException.Reason.CAPACITY,persistent?"Persistent variable capacity exceeded":"Temporary capacity exceeded");
        if(mayHaveDotted && value instanceof MolangValue.StructValue && !values.isEmpty()) {
            removeShadowedDotted(values, name);
        }
        values.put(name,value);
    }
    private void removeShadowedDotted(Map<String,MolangValue> values,String name) {
        int prefixLen = name.length();
        var it = values.keySet().iterator();
        while (it.hasNext()) {
            String key = it.next();
            if (key.length() > prefixLen && key.charAt(prefixLen) == '.' && key.startsWith(name)) {
                budget.step();
                it.remove();
            }
        }
    }
    MolangValue property(MolangValue parent,String path,MolangValue value) {
        int initialCap = parent instanceof MolangValue.StructValue s ? Math.max(4, s.fields().size() * 2 + 2) : 4;
        Map<String,MolangValue> fields=new HashMap<>(initialCap);
        if(parent instanceof MolangValue.StructValue structure) {
            for(var entry:structure.fields().entrySet()) { budget.step(); fields.put(entry.getKey(),entry.getValue()); }
        }
        int dot=path.indexOf('.'); String key=dot<0?path:path.substring(0,dot);
        MolangValue replacement=dot<0?value:property(fields.getOrDefault(key,MolangValue.missing()),path.substring(dot+1),value);
        if(replacement==MolangValue.missing()) fields.remove(key); else fields.put(key,replacement);
        return MolangValue.struct(fields);
    }
    MolangValue call1(String name, MolangValue arg0) {
        if (!name.isEmpty() && name.charAt(0) == 'q') {
            if (name.equals("query.position_delta") || name.equals("query.position")) {
                int axis = (int) arg0.number();
                if (axis < 0 || axis > 2) return MolangValue.missing();
                MolangValue vector = bindings.valueNormalized(name);
                if (vector != MolangValue.Missing.INSTANCE) return vector.fieldLowercase(axis == 0 ? "x" : axis == 1 ? "y" : "z");
                return bindings.call1Normalized(name, MolangValue.number(axis), -1, controllerScope);
            }
            return bindings.call1Normalized(name, arg0, -1, controllerScope);
        }
        return call(name, java.util.List.of(arg0));
    }
    MolangValue call(String name,java.util.List<MolangValue> arguments) {
        if (!name.isEmpty() && name.charAt(0) == 'q') {
            if (name.equals("query.position_delta") || name.equals("query.position")) {
                if (arguments.size() != 1) throw new MolangException(MolangException.Reason.ARITY, "Position query requires one axis");
                int axis = (int) arguments.get(0).number();
                if (axis < 0 || axis > 2) return MolangValue.missing();
                MolangValue vector = bindings.valueNormalized(name);
                if (vector != MolangValue.Missing.INSTANCE) return vector.fieldLowercase(axis == 0 ? "x" : axis == 1 ? "y" : "z");
                return bindings.callNormalized(name, java.util.List.of(MolangValue.number(axis)), -1, controllerScope);
            }
            return bindings.callNormalized(name, arguments, -1, controllerScope);
        }
        if(codedCommand(name)) {
            if(codedControl==null)return MolangValue.missing();
            checkArity(name,arguments.size());
            switch(name) {
                case "ctrl.set_animation" -> {
                    String animation=arguments.get(0) instanceof MolangValue.TextValue text?text.value():"";
                    if(!animation.isEmpty()) {
                        int mode=arguments.size()>1?(int)arguments.get(1).number():0;
                        codedControl.select(animation,switch(mode){case 10->CodedLoopMode.LOOP;case 11->CodedLoopMode.PLAY_ONCE;case 12->CodedLoopMode.HOLD_ON_LAST_FRAME;default->CodedLoopMode.CLIP_DEFAULT;});
                    }
                }
                case "ctrl.set_beginning_transition_length" -> {double ticks=arguments.get(0).number();if(ticks>=0)codedControl.transition(ticks);}
                case "ctrl.reset" -> codedControl.resetPlayback();
                case "ctrl.indicate_reload" -> codedControl.reload();
                default -> throw new IllegalStateException();
            }
            return MolangValue.missing();
        }

        if(name.equals("ysm.defer")) {
            if(arguments.isEmpty() || !(arguments.get(0) instanceof MolangValue.TextValue text) || text.value().isEmpty())return MolangValue.missing();
            budget.step();
            if(hookState.deferred.size()>=4096)throw new MolangException(MolangException.Reason.CAPACITY,"Deferred call capacity exceeded");
            retainedDeferred(1);
            hookState.deferred.add(java.util.List.copyOf(arguments.subList(1,arguments.size())));
            return MolangValue.missing();
        }
        if(name.equals("ysm.sync")) {
            checkArity(name,arguments.size());
            var packed=new java.util.ArrayList<MolangValue>(arguments.size());
            for(MolangValue argument:arguments) {
                budget.step();
                float value=(float)argument.number();
                if(!Float.isFinite(value))throw new MolangException(MolangException.Reason.NON_FINITE,"Sync argument exceeds finite float32");
                packed.add(MolangValue.number(value));
            }
            arguments=java.util.List.copyOf(packed);
        }
        if(name.equals("ysm.sync") && hookState.syncMode!=SceneInputs.SyncMode.HOST) {
            checkArity(name,arguments.size());
            if(effectsAllowed && hookState.syncMode==SceneInputs.SyncMode.LOCAL)invokeHooks(hookState.handlers.sync(),arguments);
            return MolangValue.missing();
        }
        if(name.equals("query.position_delta") || name.equals("query.position")) {
            if(arguments.size()!=1) throw new MolangException(MolangException.Reason.ARITY,"Position query requires one axis");
            int axis=(int)arguments.get(0).number();
            if(axis<0 || axis>2) return MolangValue.missing();
            MolangValue vector=bindings.value(name);
            if(vector!=MolangValue.missing()) return vector.field(axis==0?"x":axis==1?"y":"z");
            return bindings.call(name,java.util.List.of(MolangValue.number(axis)),-1,controllerScope);
        }
        if(EFFECTS.contains(name)) {
            checkArity(name,arguments.size());
            if(name.equals("ysm.defer") && (arguments.isEmpty() || !(arguments.get(0) instanceof MolangValue.TextValue text) || text.value().isEmpty()))
                return MolangValue.missing();
            MolangValue result=MolangValue.missing();
            if(effectsAllowed && pending.size()>=4096) throw new MolangException(MolangException.Reason.CAPACITY,"Effect queue capacity exceeded");
            if(effectsAllowed && (SOUND_RESULTS.contains(name) || name.equals("ysm.particle") || name.equals("ysm.abs_particle")))
                // Effect calls are queued below; the sampled value is keyed only by name + arguments
                // (+ controller scope) and occurrence is deliberately unspecified. Counting pending
                // calls here was both O(n^2) and produced a fresh cache miss for every particle/sound.
                result=bindings.call(name,arguments,-1,controllerScope);
            if(effectsAllowed) {
                budget.step();
                if(pending.size()>=4096) throw new MolangException(MolangException.Reason.CAPACITY,"Effect queue capacity exceeded");
                Double lifeVal = lookupQuery("life_time");
                double time = lifeVal != null ? lifeVal : 0.0;
                pending.add(new PendingCall(Math.max(0,Math.round(time*60)),name,name,Map.of(),java.util.List.copyOf(arguments),controllerScope));
            }
            return result;
        }
        if(name.equals("ysm.first_order") || name.equals("ysm.second_order")) {
            int minimum=2;
            if(arguments.size()<minimum) throw new MolangException(MolangException.Reason.ARITY,"Expected key and input: "+name);
            String key=arguments.get(0) instanceof MolangValue.TextValue text?text.value():"";
            double input=arguments.get(1).number();
            double a=arguments.size()>2?arguments.get(2).number():1;
            if(name.equals("ysm.first_order")) return MolangValue.number(physics.first(key,input,a,budget));
            double b=arguments.size()>3?arguments.get(3).number():1;
            double c=arguments.size()>4?arguments.get(4).number():1;
            return MolangValue.number(physics.second(boneScope,key,input,a,b,c,budget));
        }
        if(name.equals("ysm.perlin_noise")) {
            double x=arguments.get(0).number();
            double y=arguments.get(1).number();
            long seed=arguments.size()>2?(long)arguments.get(2).number():0L;
            return MolangValue.number(perlin2d(x,y,seed));
        }
        return bindings.callNormalized(name,arguments,-1,controllerScope);
    }
    private static double perlin2d(double x,double y,long seed) {
        int xi=(int)Math.floor(x), yi=(int)Math.floor(y);
        double xf=x-xi, yf=y-yi;
        double u=fade(xf), v=fade(yf);
        double n00=grad(hash(xi,yi,seed),xf,yf);
        double n10=grad(hash(xi+1,yi,seed),xf-1,yf);
        double n01=grad(hash(xi,yi+1,seed),xf,yf-1);
        double n11=grad(hash(xi+1,yi+1,seed),xf-1,yf-1);
        double x1=n00+u*(n10-n00);
        double x2=n01+u*(n11-n01);
        return finite(x1+v*(x2-x1));
    }
    private static double fade(double t) { return t*t*t*(t*(t*6-15)+10); }
    private static int hash(int x,int y,long seed) {
        long h=seed ^ (x*0x9E3779B97F4A7C15L) ^ (y*0xBF58476D1CE4E5B9L);
        h=(h^(h>>>30))*0xBF58476D1CE4E5B9L;
        h=(h^(h>>>27))*0x94D049BB133111EBL;
        return (int)(h^(h>>>31));
    }
    private static double grad(int h,double x,double y) {
        return switch(h&7) {
            case 0 -> x+y; case 1 -> -x+y; case 2 -> x-y; case 3 -> -x-y;
            case 4 -> x; case 5 -> -x; case 6 -> y; default -> -y;
        };
    }
    void resetAnimationContext() {flushDeferred();if(contextVariables!=null)contextVariables.clear();}
    void timelineEffects(java.util.List<EffectTimeline.Pending> effects) {
        for(var effect:effects){budget.step();if(pending.size()>=4096)throw new MolangException(MolangException.Reason.CAPACITY,"Effect capacity exceeded");var cue=effect.cue();pending.add(new PendingCall(effect.step(),cue.kind(),cue.resource(),cue.parameters(),effect.arguments(),controllerScope));}
    }
    void appendEffects(java.util.List<EffectCommand> target,long owner,long generation,long sequence) {
        for(PendingCall call:pending) {
            budget.step();
            target.add(new EffectCommand(owner,generation,Math.addExact(sequence,target.size()),call.step(),call.name(),call.resource(),call.parameters(),call.arguments(),call.scope()));
        }
        target.sort(java.util.Comparator.comparingLong(EffectCommand::step));
        for(int index=0;index<target.size();index++) {
            budget.step(); EffectCommand effect=target.get(index);
            target.set(index,new EffectCommand(owner,generation,Math.addExact(sequence,index),effect.step(),effect.kind(),effect.resource(),effect.parameters(),effect.arguments(),effect.controllerScope()));
        }
    }
    Map<String, MolangProgram> functionsMap() { return functions; }
    MolangProgram function(String name) {
        MolangProgram program = functions.get(name);
        if (program == null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION, "Unknown function: " + name);
        return program;
    }
    MolangProgram findFunction(String name) { return functions.get(name); }
    Map<String, MolangProgram> functions() { return functions; }
    static Map<String, Double> numericCopy(Map<String, Double> source) {
        Objects.requireNonNull(source);
        if (source.isEmpty()) return new HashMap<>(0);
        Map<String, Double> result = new HashMap<>(Math.max(8, source.size() * 2));
        source.forEach((key, value) -> {
            String normalized = Objects.requireNonNull(key).toLowerCase(Locale.ROOT);
            if (result.putIfAbsent(normalized, finite(Objects.requireNonNull(value))) != null) {
                throw new IllegalArgumentException("Duplicate case-insensitive numeric key: " + key);
            }
        });
        return result;
    }
    private static Map<String, Double> boundedCopy(Map<String, Double> source) {
        if (source.size() > 4096) throw new IllegalArgumentException("At most 4096 numeric slots");
        return numericCopy(source);
    }
    static Map<String, MolangProgram> functionCopy(Map<String, MolangProgram> source) {
        if (source.size() > 4096) throw new IllegalArgumentException("At most 4096 functions");
        Map<String, MolangProgram> normalized = new HashMap<>();
        source.forEach((name, program) -> {
            if (normalized.putIfAbsent(name.toLowerCase(Locale.ROOT), Objects.requireNonNull(program)) != null) {
                throw new IllegalArgumentException("Duplicate case-insensitive function name");
            }
        });
        return Map.copyOf(normalized);
    }
    static double finite(double value) {
        if (!Double.isFinite(value)) throw new MolangException(MolangException.Reason.NON_FINITE, "Non-finite script value");
        return value;
    }
}
