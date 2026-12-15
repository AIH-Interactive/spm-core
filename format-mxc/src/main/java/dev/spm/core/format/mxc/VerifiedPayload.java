package dev.spm.core.format.mxc;

import dev.spm.core.api.ResourceBudget;

/** Logical chunk bytes retained against a real budget reservation until closed. */
public final class VerifiedPayload implements AutoCloseable {
    private byte[] bytes;
    private final ResourceBudget.Reservation reservation;

    VerifiedPayload(byte[] bytes, ResourceBudget.Reservation reservation) {
        this.bytes = bytes;
        this.reservation = reservation;
    }

    public synchronized byte[] bytes() {
        if (bytes == null) throw new IllegalStateException("Verified payload is closed");
        return bytes.clone();
    }

    /** Package-internal zero-copy view for the schema/projection layer. Caller must not mutate. */
    synchronized byte[] array() {
        if (bytes == null) throw new IllegalStateException("Verified payload is closed");
        return bytes;
    }

    public synchronized int length() {
        if (bytes == null) throw new IllegalStateException("Verified payload is closed");
        return bytes.length;
    }

    @Override public synchronized void close() {
        if (bytes == null) return;
        bytes = null;
        reservation.close();
    }
}
