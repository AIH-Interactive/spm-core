package dev.spm.core.format.figura;

import java.util.Objects;

/**
 * Runtime permission profile governing host-visible Figura side effects and HUD bindings (C40-7).
 */
public record FiguraPermissions(
        Level level,
        int maxParticlesPerTick,
        int maxSoundsPerTick,
        int maxPingsPerTick,
        boolean allowNameplates,
        boolean allowRenderTasks,
        boolean allowActionWheel,
        boolean allowKeybinds) {

    public enum Level {
        BLOCKED(0),
        LOW(1),
        DEFAULT(2),
        HIGH(3),
        MAX(4);

        private final int rank;

        Level(int rank) {
            this.rank = rank;
        }

        public int rank() {
            return rank;
        }
    }

    public FiguraPermissions {
        Objects.requireNonNull(level, "level");
        maxParticlesPerTick = Math.max(0, maxParticlesPerTick);
        maxSoundsPerTick = Math.max(0, maxSoundsPerTick);
        maxPingsPerTick = Math.max(0, maxPingsPerTick);
    }

    public static FiguraPermissions hostDefaults() {
        return new FiguraPermissions(Level.MAX, 128, 64, 32, true, true, true, true);
    }

    public static FiguraPermissions remoteDefaults() {
        return new FiguraPermissions(Level.DEFAULT, 20, 8, 8, true, true, false, false);
    }

    public static FiguraPermissions blocked() {
        return new FiguraPermissions(Level.BLOCKED, 0, 0, 0, false, false, false, false);
    }

    public static FiguraPermissions forHost(boolean isHost) {
        return isHost ? hostDefaults() : remoteDefaults();
    }
}
