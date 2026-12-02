package dev.spm.core.api.action;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The set of clip names present on an imported model, split by camera perspective.
 *
 * @param thirdPersonClips clip names available in third-person animations
 * @param firstPersonClips clip names available in first-person animations (optional, may be empty)
 */
public record ModelClipInventory(Set<String> thirdPersonClips, Set<String> firstPersonClips) {
    private static final ModelClipInventory EMPTY = new ModelClipInventory(Set.of(), Set.of());

    /**
     * Copies and freezes the clip sets.
     *
     * @param thirdPersonClips third-person clip names
     * @param firstPersonClips first-person clip names
     */
    public ModelClipInventory {
        thirdPersonClips = freeze(thirdPersonClips);
        firstPersonClips = freeze(firstPersonClips);
    }

    private static Set<String> freeze(Set<String> clips) {
        if (clips == null || clips.isEmpty()) {
            return Set.of();
        }
        Set<String> copy = new LinkedHashSet<>();
        for (String clip : clips) {
            if (clip != null && !clip.isEmpty()) {
                copy.add(clip);
            }
        }
        return Collections.unmodifiableSet(copy);
    }

    /**
     * Returns an empty clip inventory.
     *
     * @return empty inventory
     */
    public static ModelClipInventory empty() {
        return EMPTY;
    }

    /**
     * Creates an inventory with third-person clips only.
     *
     * @param thirdPersonClips third-person clip names
     * @return the inventory
     */
    public static ModelClipInventory ofThirdPerson(Collection<String> thirdPersonClips) {
        return new ModelClipInventory(
                thirdPersonClips == null ? Set.of() : new LinkedHashSet<>(thirdPersonClips),
                Set.of());
    }

    /**
     * Creates an inventory with both third-person and first-person clips.
     *
     * @param thirdPersonClips third-person clip names
     * @param firstPersonClips first-person clip names
     * @return the inventory
     */
    public static ModelClipInventory of(Collection<String> thirdPersonClips, Collection<String> firstPersonClips) {
        return new ModelClipInventory(
                thirdPersonClips == null ? Set.of() : new LinkedHashSet<>(thirdPersonClips),
                firstPersonClips == null ? Set.of() : new LinkedHashSet<>(firstPersonClips));
    }
}
