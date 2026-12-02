package dev.spm.core.api.action;

import java.util.List;

/**
 * A named, flat fallback chain shared by several actions.
 *
 * <p>When an action cannot be resolved itself, the resolver tries the chain's IDs in order
 * (skipping the requesting action), within each tier. {@code vanilla} declares whether the
 * Host's procedural vanilla humanoid pose is an acceptable last resort.
 *
 * @param name the group name referenced by descriptors
 * @param chain the ordered fallback IDs; all on the same channel as every member action
 * @param vanilla whether vanilla humanoid procedural fallback is allowed
 */
public record FallbackGroup(String name, List<ActionId> chain, boolean vanilla) {
    /**
     * Validates and freezes the chain.
     *
     * @param name group name
     * @param chain fallback IDs
     * @param vanilla vanilla fallback flag
     */
    public FallbackGroup {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("fallback group name is empty");
        }
        chain = List.copyOf(chain);
        if (chain.size() != chain.stream().distinct().count()) {
            throw new IllegalArgumentException("fallback group '" + name + "' repeats an ID");
        }
    }
}
