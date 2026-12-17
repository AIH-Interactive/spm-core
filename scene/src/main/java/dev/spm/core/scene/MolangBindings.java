package dev.spm.core.scene;

import java.util.AbstractMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable Host-sampled values and call results. Contains data, never executable callbacks, except the
 * optional {@linkplain #dynamicCalls() dynamic call providers} a Host explicitly registers for calls whose
 * argument tuple changes every frame.
 *
 * <p>{@link #call(String,List,long,String)} resolves in this order: the exact {@link Call} key, then a provider
 * registered under the normalized call name, then {@link MolangException.Reason#UNKNOWN_FUNCTION} carrying that
 * same {@link Call}. With no dynamic table the resolution is the previous one, bit for bit: exact key hit, or
 * {@code UNKNOWN_FUNCTION}.</p>
 *
 * <p>Provider names are validated and normalized exactly like {@code values} names, and all three tables share
 * the existing 4096 Host binding cap.</p>
 *
 * @param values sampled scalar or structured {@code query.*} values, keyed by normalized name
 * @param calls sampled call results, keyed by the exact {@link Call} including its evaluated arguments
 * @param dynamicCalls optional Host providers keyed by normalized call name; empty keeps the exact-key-only behaviour
 */
public record MolangBindings(Map<String,MolangValue> values, Map<Call,MolangValue> calls, Map<String,Provider> dynamicCalls) {
    public record Call(String name,List<MolangValue> arguments,long occurrence,String controllerScope) {
        public Call(String name,List<MolangValue> arguments,long occurrence) {this(name,arguments,occurrence,"");}
        public Call(String name,List<MolangValue> arguments) { this(name,arguments,-1); }
        private Call(String normalizedName, List<MolangValue> immutableArgs, long occurrence, String controllerScope, boolean trusted) {
            this(normalizedName, immutableArgs, occurrence, controllerScope);
        }
        public Call {
            Objects.requireNonNull(controllerScope);
            if(controllerScope.length()>256)throw new IllegalArgumentException("Controller scope too long");
            name=normalize(name);
            arguments=List.copyOf(arguments);
            if(arguments.size()>64) throw new IllegalArgumentException("At most 64 binding arguments");
            if(occurrence < -1 || occurrence>=4096) throw new IllegalArgumentException("Invalid binding occurrence");
        }
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Call other)) return false;
            // A host value is identified by what was called (normalized name + evaluated arguments),
            // not by where the call happened to appear in this evaluation. In particular effect calls
            // are queued as a side effect; their ordinal inside a controller is not part of their value
            // identity. Keeping occurrence out of equality/hashCode also makes an unscoped exact
            // snapshot reusable when a later evaluation reaches the same call at another occurrence.
            if (!name.equals(other.name) || !controllerScope.equals(other.controllerScope)) return false;
            int n = arguments.size();
            if (n != other.arguments.size()) return false;
            for (int i = 0; i < n; i++) {
                if (!arguments.get(i).equals(other.arguments.get(i))) return false;
            }
            return true;
        }
        @Override
        public int hashCode() {
            int h = name.hashCode();
            h = 31 * h + controllerScope.hashCode();
            int lh = 1;
            for (int i = 0, n = arguments.size(); i < n; i++) {
                lh = 31 * lh + arguments.get(i).hashCode();
            }
            return 31 * h + lh;
        }
    }

    /**
     * Host-supplied value source for one call name.
     *
     * <p>A provider is keyed by the normalized call name only, so it answers every frame even when the evaluated
     * argument list (and therefore the exact {@link Call} key) changes between frames. It runs on the evaluator
     * thread inside the frame, so it must not re-enter the scene, publish effects, or mutate Host state.</p>
     *
     * <p>Failure semantics: a provider never lets a Host exception escape the evaluator. A
     * {@link RuntimeException} other than {@link MolangException} is captured and reported as
     * {@link MolangException.Reason#UNKNOWN_FUNCTION} with the originating {@link Call} as
     * {@link MolangException#bindingRequest()} and the Host failure as the cause; a {@link MolangException}
     * thrown by a provider is rethrown unchanged so kernel control flow (for example
     * {@link MolangException.Reason#STEPS} or {@link MolangException.Reason#CAPACITY}) keeps its reason. A
     * provider that returns {@code null} counts as an absent binding and yields {@code UNKNOWN_FUNCTION}.</p>
     */
    @FunctionalInterface
    public interface Provider {
        /**
         * @param name normalized call name, for example {@code query.mod.ysm.second_order}
         * @param arguments evaluated call arguments, immutable
         * @param occurrence occurrence index inside the owning controller scope, {@code -1} when unspecified
         * @param controllerScope owning controller scope, {@code ""} when unspecified
         * @return the sampled value, or {@code null} for an absent binding
         */
        MolangValue provide(String name,List<MolangValue> arguments,long occurrence,String controllerScope);
    }

    public MolangBindings(Map<String,MolangValue> values, Map<Call,MolangValue> calls) {
        this(values,calls,Map.of());
    }
    public MolangBindings {
        if(values.size()+calls.size()+dynamicCalls.size()>4096) throw new IllegalArgumentException("At most 4096 Host bindings");
        Map<String,MolangValue> normalized=new HashMap<>(Math.max(8, values.size() * 2));
        values.forEach((key,value)-> {
            if(normalized.putIfAbsent(normalize(key),Objects.requireNonNull(value))!=null)
                throw new IllegalArgumentException("Duplicate Host binding: "+key);
        });
        Map<String,Provider> providers=new HashMap<>(Math.max(8, dynamicCalls.size() * 2));
        dynamicCalls.forEach((key,provider)-> {
            if(providers.putIfAbsent(normalize(key),Objects.requireNonNull(provider))!=null)
                throw new IllegalArgumentException("Duplicate Host binding: "+key);
        });
        values=Map.copyOf(normalized); calls=IndexedCalls.wrap(calls); dynamicCalls=Map.copyOf(providers);
    }
    private static final class IndexedCalls extends AbstractMap<Call, MolangValue> {
        private static final class FastKey {
            final String name;
            final List<MolangValue> args;
            final String scope;
            final int hash;
            FastKey(String name, List<MolangValue> args, String scope) {
                this.name = name;
                this.args = args;
                this.scope = scope;
                int h = name.hashCode();
                h = 31 * h + scope.hashCode();
                int lh = 1;
                for (int i = 0, n = args.size(); i < n; i++) {
                    lh = 31 * lh + args.get(i).hashCode();
                }
                this.hash = 31 * h + lh;
            }
            @Override public int hashCode() { return hash; }
            @Override public boolean equals(Object o) {
                if (this == o) return true;
                if (!(o instanceof FastKey other)) return false;
                if (hash != other.hash || !name.equals(other.name) || !scope.equals(other.scope)) return false;
                int n = args.size();
                if (n != other.args.size()) return false;
                for (int i = 0; i < n; i++) {
                    if (!args.get(i).equals(other.args.get(i))) return false;
                }
                return true;
            }
        }
        private final Map<Call, MolangValue> delegate;
        private final Map<String, Map<String, MolangValue>> singleTextDefault;
        private final Map<FastKey, MolangValue> otherFast;
        private final Set<String> otherNames;
        private IndexedCalls(Map<Call, MolangValue> delegate,
                             Map<String, Map<String, MolangValue>> singleTextDefault,
                             Map<FastKey, MolangValue> otherFast,
                             Set<String> otherNames) {
            this.delegate = delegate;
            this.singleTextDefault = singleTextDefault;
            this.otherFast = otherFast;
            this.otherNames = otherNames;
        }
        static Map<Call, MolangValue> wrap(Map<Call, MolangValue> source) {
            if (source instanceof IndexedCalls ic) return ic;
            if (source.isEmpty()) return Map.of();
            Map<Call, MolangValue> copy = Map.copyOf(source);
            HashMap<String, HashMap<String, MolangValue>> byText = null;
            HashMap<FastKey, MolangValue> othersMap = null;
            java.util.HashSet<String> others = null;
            for (var e : copy.entrySet()) {
                Call c = e.getKey();
                if (c.controllerScope().isEmpty()
                        && c.arguments().size() == 1
                        && c.arguments().get(0) instanceof MolangValue.TextValue tv) {
                    if (byText == null) byText = new HashMap<>(4);
                    byText.computeIfAbsent(c.name(), k -> new HashMap<>()).put(tv.value(), e.getValue());
                } else {
                    if (others == null) {
                        others = new java.util.HashSet<>(4);
                        othersMap = new HashMap<>(8);
                    }
                    others.add(c.name());
                    othersMap.put(new FastKey(c.name(), c.arguments(), c.controllerScope()), e.getValue());
                }
            }
            Map<String, Map<String, MolangValue>> textMap = Map.of();
            if (byText != null) {
                HashMap<String, Map<String, MolangValue>> frozen = new HashMap<>(Math.max(8, byText.size() * 2));
                byText.forEach(frozen::put);
                textMap = frozen;
            }
            return new IndexedCalls(copy, textMap,
                    othersMap == null ? Map.of() : othersMap,
                    others == null ? Set.of() : Set.copyOf(others));
        }
        MolangValue lookupSingleText(String normalizedName, String textArg) {
            Map<String, MolangValue> m = singleTextDefault.get(normalizedName);
            return m != null ? m.get(textArg) : null;
        }
        MolangValue lookupOther(String normalizedName, List<MolangValue> args, String scope) {
            if (otherNames.isEmpty() || !otherNames.contains(normalizedName)) return null;
            return otherFast.get(new FastKey(normalizedName, args, scope));
        }
        @Override public int size() { return delegate.size(); }
        @Override public boolean isEmpty() { return delegate.isEmpty(); }
        @Override public boolean containsKey(Object key) { return delegate.containsKey(key); }
        @Override public MolangValue get(Object key) { return delegate.get(key); }
        @Override public Set<Entry<Call, MolangValue>> entrySet() { return delegate.entrySet(); }
        @Override public Set<Call> keySet() { return delegate.keySet(); }
    }
    public static MolangBindings empty() { return new MolangBindings(Map.of(),Map.of(),Map.of()); }
    public MolangValue value(String name) { return values.isEmpty() ? MolangValue.Missing.INSTANCE : MolangContext.lookup(values,normalize(name)); }
    /** Fast path for already-normalized lowercase names from {@link MolangContext}. */
    MolangValue valueNormalized(String name) { return values.isEmpty() ? MolangValue.Missing.INSTANCE : MolangContext.lookup(values,name); }
    /** Zero-list fast path for 1-arg calls with already-normalized lowercase names from {@link MolangContext}. */
    MolangValue call1Normalized(String normalizedName, MolangValue arg0, long occurrence, String controllerScope) {
        if (calls instanceof IndexedCalls ic) {
            if (controllerScope.isEmpty() && arg0 instanceof MolangValue.TextValue tv) {
                MolangValue hit = ic.lookupSingleText(normalizedName, tv.value());
                if (hit != null) return hit;
            }
            if (!ic.otherNames.isEmpty() && ic.otherNames.contains(normalizedName)) {
                MolangValue hit = ic.lookupOther(normalizedName, List.of(arg0), controllerScope);
                if (hit != null) return hit;
            }
        }
        return callNormalizedSlow(normalizedName, List.of(arg0), occurrence, controllerScope);
    }
    /** Package-private fast path for already-normalized lowercase names from {@link MolangContext}. */
    MolangValue callNormalized(String normalizedName, List<MolangValue> immutableArgs, long occurrence, String controllerScope) {
        if (calls instanceof IndexedCalls ic) {
            if (controllerScope.isEmpty()
                    && immutableArgs.size() == 1
                    && immutableArgs.get(0) instanceof MolangValue.TextValue tv) {
                MolangValue hit = ic.lookupSingleText(normalizedName, tv.value());
                if (hit != null) return hit;
            }
            MolangValue hit = ic.lookupOther(normalizedName, immutableArgs, controllerScope);
            if (hit != null) return hit;
        }
        return callNormalizedSlow(normalizedName, immutableArgs, occurrence, controllerScope);
    }
    private MolangValue callNormalizedSlow(String normalizedName, List<MolangValue> immutableArgs, long occurrence, String controllerScope) {
        Provider provider = dynamicCalls.get(normalizedName);
        if (provider == null) {
            Call request = new Call(normalizedName, immutableArgs, occurrence, controllerScope, true);
            throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION, "Host snapshot has no call: " + normalizedName, request);
        }
        try {
            MolangValue result = provider.provide(normalizedName, immutableArgs, occurrence, controllerScope);
            if (result == null) {
                Call request = new Call(normalizedName, immutableArgs, occurrence, controllerScope, true);
                throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION, "Dynamic call provider returned no value: " + normalizedName, request);
            }
            return result;
        } catch (MolangException kernel) {
            throw kernel;
        } catch (RuntimeException hostFailure) {
            Call request = new Call(normalizedName, immutableArgs, occurrence, controllerScope, true);
            throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION,
                    "Dynamic call provider failed: " + normalizedName, request, hostFailure);
        }
    }
    public MolangValue call(String name,List<MolangValue> arguments) {
        return call(name,arguments,-1);
    }
    public MolangValue call(String name,List<MolangValue> arguments,long occurrence) {
        return call(name,arguments,occurrence,"");
    }
    public MolangValue call(String name,List<MolangValue> arguments,long occurrence,String controllerScope) {
        if (calls.isEmpty()) {
            String normalized = normalize(name);
            Provider provider = dynamicCalls.get(normalized);
            Call request = new Call(normalized, arguments, occurrence, controllerScope);
            if (provider == null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION, "Host snapshot has no call: " + name, request);
            MolangValue result = provide(provider, request);
            if (result == null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION, "Dynamic call provider returned no value: " + name, request);
            return result;
        }
        Call request=new Call(name,arguments,occurrence,controllerScope);
        MolangValue result=calls.get(request);
        if(result!=null) return result;
        Provider provider=dynamicCalls.get(request.name());
        if(provider==null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION,"Host snapshot has no call: "+name,request);
        result=provide(provider,request);
        if(result==null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION,"Dynamic call provider returned no value: "+name,request);
        return result;
    }
    private static MolangValue provide(Provider provider,Call request) {
        try {
            return provider.provide(request.name(),request.arguments(),request.occurrence(),request.controllerScope());
        } catch(MolangException kernel) {
            throw kernel;
        } catch(RuntimeException hostFailure) {
            throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION,
                    "Dynamic call provider failed: "+request.name(),request,hostFailure);
        }
    }
    private static String normalize(String name) {
        Objects.requireNonNull(name);
        int len = name.length();
        if (len == 0 || len > 256) throw new IllegalArgumentException("Invalid Host binding name");
        boolean needsLower = false;
        boolean segStart = true;
        int dots = 0;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                needsLower = true;
                c = (char) (c + ('a' - 'A'));
            }
            if (c == '.') {
                if (segStart) throw new IllegalArgumentException("Invalid Host binding name");
                segStart = true;
                dots++;
            } else if ((c >= 'a' && c <= 'z') || c == '_') {
                segStart = false;
            } else if (!segStart && c >= '0' && c <= '9') {
                // valid continuation
            } else {
                throw new IllegalArgumentException("Invalid Host binding name");
            }
        }
        if (segStart || dots == 0) throw new IllegalArgumentException("Invalid Host binding name");
        String result = needsLower ? name.toLowerCase(Locale.ROOT) : name;
        return result.startsWith("q.") ? "query." + result.substring(2) : result;
    }
}
