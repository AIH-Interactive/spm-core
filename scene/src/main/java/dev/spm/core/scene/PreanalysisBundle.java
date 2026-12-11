package dev.spm.core.scene;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.Skeleton;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Immutable model-level preanalysis bundle aggregating {@link Skeleton}, {@link BonePose} bind
 * pose, and the precompiled {@link ModelProgramInventory} (bytecode streams, {@link VarStore} slot
 * layout template, pre-scanned literal host calls, and parallel-safety report).
 *
 * <p>Caching one {@link PreanalysisBundle} per model content fingerprint lets entity instantiation
 * skip all clip/controller decoding, bytecode compilation, and script scanning, reducing 100-entity
 * spawn/bind cost to lightweight per-instance runtime wiring.</p>
 */
public final class PreanalysisBundle {
    private final String fingerprint;
    private final Skeleton skeleton;
    private final BonePose bindPose;
    private final ModelProgramInventory inventory;

    private PreanalysisBundle(
            String fingerprint,
            Skeleton skeleton,
            BonePose bindPose,
            ModelProgramInventory inventory) {
        this.fingerprint = fingerprint;
        this.skeleton = skeleton;
        this.bindPose = bindPose;
        this.inventory = inventory;
    }

    public static PreanalysisBundle create(
            String fingerprint,
            Skeleton skeleton,
            BonePose bindPose,
            ModelProgramInventory inventory) {
        Objects.requireNonNull(fingerprint, "fingerprint");
        if (fingerprint.isBlank()) throw new IllegalArgumentException("fingerprint must not be blank");
        Objects.requireNonNull(skeleton, "skeleton");
        Objects.requireNonNull(bindPose, "bindPose");
        Objects.requireNonNull(inventory, "inventory");
        if (bindPose.boneCount() != skeleton.boneCount() || inventory.library().boneCount() != skeleton.boneCount()) {
            throw new IllegalArgumentException("Skeleton, bindPose, and inventory bone counts must match");
        }
        return new PreanalysisBundle(fingerprint, skeleton, bindPose, inventory);
    }

    public static PreanalysisBundle compile(
            String fingerprint,
            Skeleton skeleton,
            BonePose bindPose,
            PoseAnimationLibrary library,
            Map<String, PoseControllerDefinition> controllers,
            List<CodedControllerDefinition> codedControllers,
            Map<String, MolangProgram> functions,
            MolangHooks hooks) {
        ModelProgramInventory inventory = ModelProgramInventory.compile(
                fingerprint, library, controllers, codedControllers, functions, hooks);
        return create(fingerprint, skeleton, bindPose, inventory);
    }

    public String fingerprint() { return fingerprint; }
    public Skeleton skeleton() { return skeleton; }
    public BonePose bindPose() { return bindPose; }
    public ModelProgramInventory inventory() { return inventory; }
    public PoseAnimationLibrary library() { return inventory.library(); }
    public ParallelSafetyReport parallelSafety() { return inventory.parallelSafety(); }
    public boolean isParallelSafe() { return inventory.isParallelSafe(); }
    public Set<MolangBindings.Call> literalHostCalls() { return inventory.literalHostCalls(); }

    /** Creates an isolated per-entity variable scope pre-initialized with the model's slot layout. */
    public MolangVariableScope createVariableScope() {
        return inventory.createVariableScope();
    }

    /** Creates a new {@link CodedAnimationCollection} using the bundle's precompiled definitions and hooks. */
    public CodedAnimationCollection createCodedCollection(
            int maximumCatchUpSteps, long seed, MolangVariableScope scope) {
        return createCodedCollection(
                inventory.codedControllers(),
                maximumCatchUpSteps,
                seed,
                inventory.hooks(),
                scope);
    }

    /**
     * Creates a new {@link CodedAnimationCollection} with custom slot definitions or hooks while
     * reusing the bundle's precompiled library, bind pose, and functions.
     */
    public CodedAnimationCollection createCodedCollection(
            List<CodedControllerDefinition> definitions,
            int maximumCatchUpSteps,
            long seed,
            MolangHooks hooks,
            MolangVariableScope scope) {
        MolangVariableScope effectiveScope = scope != null ? scope : createVariableScope();
        return new CodedAnimationCollection(
                inventory.library(),
                bindPose,
                definitions,
                maximumCatchUpSteps,
                seed,
                inventory.functions(),
                hooks != null ? hooks : inventory.hooks(),
                effectiveScope);
    }

    /**
     * Bounded thread-safe LRU cache of {@link PreanalysisBundle}s keyed by model content
     * fingerprint. Prevents unbounded memory retention in long-running sessions.
     */
    public static final class Cache {
        private final int maxEntries;
        private final LinkedHashMap<String, PreanalysisBundle> entries;

        public Cache() {
            this(64);
        }

        public Cache(int maxEntries) {
            if (maxEntries < 1) throw new IllegalArgumentException("maxEntries must be positive");
            this.maxEntries = maxEntries;
            this.entries = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, PreanalysisBundle> eldest) {
                    return size() > Cache.this.maxEntries;
                }
            };
        }

        public synchronized PreanalysisBundle get(String fingerprint) {
            return entries.get(fingerprint);
        }

        public PreanalysisBundle getOrCompute(String fingerprint, Supplier<PreanalysisBundle> factory) {
            Objects.requireNonNull(fingerprint, "fingerprint");
            Objects.requireNonNull(factory, "factory");
            PreanalysisBundle hit;
            synchronized (this) {
                hit = entries.get(fingerprint);
            }
            if (hit != null) return hit;
            PreanalysisBundle computed = Objects.requireNonNull(factory.get(), "factory returned null bundle");
            synchronized (this) {
                PreanalysisBundle existing = entries.putIfAbsent(fingerprint, computed);
                return existing != null ? existing : computed;
            }
        }

        public synchronized void put(PreanalysisBundle bundle) {
            Objects.requireNonNull(bundle, "bundle");
            entries.put(bundle.fingerprint(), bundle);
        }

        public synchronized PreanalysisBundle invalidate(String fingerprint) {
            return entries.remove(fingerprint);
        }

        public synchronized void clear() {
            entries.clear();
        }

        public synchronized int size() {
            return entries.size();
        }

        public int maxEntries() {
            return maxEntries;
        }
    }
}
