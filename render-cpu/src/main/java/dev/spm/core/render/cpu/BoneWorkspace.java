package dev.spm.core.render.cpu;

import dev.spm.core.api.ResourceBudget;
import java.util.Arrays;

/** Exclusive fixed-size storage. Close after returning the last frame. */
public final class BoneWorkspace implements AutoCloseable {
    final float[] matrices, normals, locators;
    final boolean[] visible, descendants, selected;
    final int[] glow, colors;
    BoneFrameLease active;
    private final ResourceBudget.Reservation ticket;
    private boolean closed;

    BoneWorkspace(int count) { this(count, new ResourceBudget(Long.MAX_VALUE)); }

    public BoneWorkspace(int count, ResourceBudget budget) {
        if (count < 0) throw new IllegalArgumentException("Negative bone count");
        int size = Math.multiplyExact(count, 16);
        ticket = budget.reserve(count * BoneEvaluator.WORKING_BYTES_PER_BONE);
        try {
            glow = new int[count];
            colors = new int[count];
            matrices = new float[size];
            normals = new float[count * 9];
            locators = new float[count * 3];
            visible = new boolean[count];
            descendants = new boolean[count];
            selected = new boolean[count];
        } catch (RuntimeException | Error e) {
            ticket.close();
            throw e;
        }
    }

    void requireFree(int count) {
        if (closed || active != null) throw new IllegalStateException("Closed or leased workspace");
        if (count != visible.length) throw new IllegalArgumentException("Skeleton size mismatch");
    }

    void clear() {
        Arrays.fill(matrices, 0);
        Arrays.fill(normals, 0);
        Arrays.fill(locators, 0);
        Arrays.fill(visible, false);
        Arrays.fill(descendants, false);
    }

    @Override public synchronized void close() {
        if (active != null) throw new IllegalStateException("Outstanding frame");
        if (!closed) {
            closed = true;
            ticket.close();
        }
    }
}
