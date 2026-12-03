package dev.spm.core.api.action.runtime;

/**
 * Model-local riding semantics: which authored slot a vehicle should prefer.
 *
 * <p>Vehicle semantics choose the preferred slot; a model that is missing a slot uses compatible
 * authored clips ({@link #candidates()} is an ordered fallback list, index 0 is preferred).
 * Analysis never evaluates scripts or guesses a pose from model/bone names.
 */
public enum VehicleKind {
    /** A generic seated vehicle: prefer {@code sit}, fall back to {@code ride}. */
    SEATED("sit", "ride"),
    /** Straddling a mount that authors {@code ride} as the primary slot. */
    STRADDLE("ride", "sit"),
    /** Pig-style riding: {@code ride_pig} first, then the generic slots. */
    PIG("ride_pig", "ride", "sit"),
    /** Boats: {@code boat} first, then the seated slots. */
    BOAT("boat", "sit", "ride");

    private final String[] candidates;

    VehicleKind(String... candidates) {
        this.candidates = candidates;
    }

    /**
     * Returns the ordered authored-slot candidates for this vehicle kind, most preferred first.
     *
     * @return the candidate slot names, in preference order
     */
    public String[] candidates() {
        return this.candidates.clone();
    }
}
