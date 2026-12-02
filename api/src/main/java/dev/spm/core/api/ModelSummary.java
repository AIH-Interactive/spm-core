package dev.spm.core.api;

import java.util.Set;

/**
 * What one import produced, in the terms a Host needs before it decides how to present the result.
 *
 * <p>The summary is optional on {@link ImportResult} because a format adapter written before this
 * type existed still has to be able to return a result; {@link ImportResult#summary()} then reports
 * empty and the Host falls back to inspecting the document. Every field here is descriptive: nothing
 * in it changes how the document renders.
 *
 * @param kind          what the container looked like, as classified before or during import
 * @param animation     measured animation capabilities; see {@link AnimationCapabilities}
 * @param variantCount  number of imported variants (model keys), never zero for a successful import
 * @param authorSlots   authored slot/animation names exactly as the file spells them; the kernel does
 *                      not translate, normalise or generate any of them
 */
public record ModelSummary(ModelSourceKind kind, AnimationCapabilities animation, int variantCount,
                           Set<String> authorSlots) {
    public ModelSummary {
        if (kind == null) throw new IllegalArgumentException("Missing source kind");
        if (animation == null) throw new IllegalArgumentException("Missing animation capabilities");
        if (variantCount < 0) throw new IllegalArgumentException("Negative variant count");
        authorSlots = Set.copyOf(authorSlots);
        for (String slot : authorSlots) {
            if (slot == null || slot.isBlank()) throw new IllegalArgumentException("Blank author slot name");
        }
    }
}
