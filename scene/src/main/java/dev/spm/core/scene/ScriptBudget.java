package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A non-resettable request budget shared across child evaluations and workers.
 *
 * <p>Steps are one aggregate counter, so independent workers cannot multiply the allowance.
 * Nesting depth is <em>per thread</em>: it describes a single evaluation stack and must not be shared,
 * or two workers each ten frames deep would falsely exhaust a depth of twenty. Both counters are
 * latch-free on the hot path so the interpreter does not serialize on a monitor once per AST node.
 *
 * <p>{@link #activeDepth()} therefore reports the calling thread's depth only.
 */
public final class ScriptBudget {
    static final int LEASE_SLOT = 67;
    private static final int LEASE_NESTING_SLOT = 68;
    private static final int QUOTA_REMAINING_SLOT = 69;
    private static final int QUOTA_STATE_SLOT = 70;
    private static final int THREAD_SLOTS = 71;
    private static final long LEASE_CHUNK = 64L;
    private static final long LEASE_CHUNK_LARGE = 2048L;
    private static final long LARGE_BUDGET_THRESHOLD = 16384L;
    private final AtomicLong remaining;
    private final long maximumSteps;
    private final int maximumDepth;
    private final int maximumCallDepth;
    private final CancellationToken cancellation;
    private final ThreadLocal<int[]> depth = ThreadLocal.withInitial(() -> new int[THREAD_SLOTS]);

    public ScriptBudget(long maximumSteps, int maximumDepth, CancellationToken cancellation) {
        this(maximumSteps,maximumDepth,Math.min(64,maximumDepth),cancellation);
    }
    ScriptBudget(long maximumSteps,int maximumDepth,int maximumCallDepth,CancellationToken cancellation) {
        if (maximumSteps < 0 || maximumDepth < 1 || maximumDepth > 256) {
            throw new IllegalArgumentException("Steps must be nonnegative; depth must be 1..256");
        }
        this.remaining = new AtomicLong(maximumSteps);
        this.maximumSteps = maximumSteps;
        this.maximumDepth = maximumDepth;
        if(maximumCallDepth<1 || maximumCallDepth>64) throw new IllegalArgumentException("Call depth must be 1..64");
        this.maximumCallDepth=maximumCallDepth;
        this.cancellation = Objects.requireNonNull(cancellation);
    }

    /** Charges one step against the shared allowance; it is never restored. */
    public void step() {
        cancellation.check();
        chargeQuota(depth.get(), 1);
        while (true) {
            long before = remaining.get();
            if (before == 0L) {
                int[] cur = depth.get();
                if (cur[LEASE_SLOT] > 0) {
                    cur[LEASE_SLOT]--;
                    return;
                }
                throw new MolangException(MolangException.Reason.STEPS, "Script step budget exhausted");
            }
            if (remaining.compareAndSet(before, before - 1)) return;
        }
    }

    /** Charges {@code count} steps atomically (equivalent to {@code count} calls to {@link #step()}). */
    void steps(long count) {
        if (count <= 0L) return;
        cancellation.check();
        chargeQuota(depth.get(), count);
        while (true) {
            long before = remaining.get();
            if (before < count) {
                int[] cur = depth.get();
                int leased = cur[LEASE_SLOT];
                if (leased > 0) {
                    cur[LEASE_SLOT] = 0;
                    remaining.addAndGet(leased);
                    continue;
                }
                if (remaining.compareAndSet(before, 0L)) {
                    throw new MolangException(MolangException.Reason.STEPS, "Script step budget exhausted");
                }
                continue;
            }
            if (remaining.compareAndSet(before, before - count)) return;
        }
    }

    int[] depthState() { return depth.get(); }

    void beginLease(int[] current) { current[LEASE_NESTING_SLOT]++; }

    /**
     * Starts an independent, non-refundable per-program allowance on this thread. The aggregate
     * frame budget is still debited for every step; this additional ceiling only limits how much
     * one program may spend, so a runaway program yields a quota-specific {@code STEPS} while the
     * outer frame meter keeps its reserve for other programs. Calls may not nest.
     */
    void beginProgramQuota(long allowance) {
        int[] current = depth.get();
        if (current[QUOTA_STATE_SLOT] != 0) throw new IllegalStateException("Nested program step quota");
        current[LEASE_SLOT] = 0;
        current[QUOTA_REMAINING_SLOT] = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, allowance));
        current[QUOTA_STATE_SLOT] = 1;
    }

    /** True when the active program quota (not the aggregate frame meter) rejected a charge. */
    boolean programQuotaExhausted() { return depth.get()[QUOTA_STATE_SLOT] == 2; }

    void endProgramQuota() {
        int[] current = depth.get();
        current[QUOTA_REMAINING_SLOT] = 0;
        current[QUOTA_STATE_SLOT] = 0;
    }

    private static void chargeQuota(int[] current, long count) {
        if (current[QUOTA_STATE_SLOT] != 1) return;
        int remaining = current[QUOTA_REMAINING_SLOT];
        if (count > remaining) {
            current[QUOTA_REMAINING_SLOT] = 0;
            current[QUOTA_STATE_SLOT] = 2;
            throw new MolangException(MolangException.Reason.STEPS, "Program step budget exhausted");
        }
        current[QUOTA_REMAINING_SLOT] = remaining - (int) count;
    }

    /** Debits a lease chunk reserved from the aggregate meter; the VM consumes it without further calls. */
    private static void reserveQuota(int[] current, int amount) {
        chargeQuota(current, amount);
    }

    void endLease(int[] current) {
        if (--current[LEASE_NESTING_SLOT] == 0) {
            int unused = current[LEASE_SLOT];
            if (unused > 0) {
                current[LEASE_SLOT] = 0;
                remaining.addAndGet(unused);
                if (current[QUOTA_STATE_SLOT] == 1) {
                    long restored = (long) current[QUOTA_REMAINING_SLOT] + unused;
                    current[QUOTA_REMAINING_SLOT] = (int) Math.min(Integer.MAX_VALUE, restored);
                }
            }
        }
    }

    void stepFast(int[] current) {
        int leased = current[LEASE_SLOT];
        if (leased > 0) {
            current[LEASE_SLOT] = leased - 1;
            return;
        }
        if (current[LEASE_NESTING_SLOT] > 0) {
            refillLease(current);
            return;
        }
        step();
    }

    private void refillLease(int[] current) {
        cancellation.check();
        while (true) {
            long before = remaining.get();
            if (current[QUOTA_STATE_SLOT] == 1) {
                int quota = current[QUOTA_REMAINING_SLOT];
                if (quota <= 0 && quota <= before) {
                    current[QUOTA_STATE_SLOT] = 2;
                    throw new MolangException(MolangException.Reason.STEPS, "Program step budget exhausted");
                }
            }
            if (before == 0L) throw new MolangException(MolangException.Reason.STEPS, "Script step budget exhausted");
            long chunk = before >= LARGE_BUDGET_THRESHOLD ? LEASE_CHUNK_LARGE : LEASE_CHUNK;
            if (current[QUOTA_STATE_SLOT] == 1) {
                chunk = Math.min(chunk, current[QUOTA_REMAINING_SLOT]);
            }
            int take = (int) Math.min(before, chunk);
            if (remaining.compareAndSet(before, before - take)) {
                reserveQuota(current, take);
                current[LEASE_SLOT] = take - 1;
                return;
            }
        }
    }

    /**
     * Slow-path bulk refill for bytecode basic blocks. {@code currentLease} holds the caller's
     * unspent local lease ({@code < needed}). Returns the updated local lease after deducting
     * {@code needed}, or drains the budget to zero and throws {@code STEPS} if insufficient.
     */
    int consumeBulkSlow(int[] current, int currentLease, int needed) {
        cancellation.check();
        int deficit = needed - currentLease;
        if (current[LEASE_NESTING_SLOT] > 0) {
            while (true) {
                long before = remaining.get();
                if (current[QUOTA_STATE_SLOT] == 1) {
                    int quota = current[QUOTA_REMAINING_SLOT];
                    if (quota < deficit && quota <= before) {
                        current[QUOTA_REMAINING_SLOT] = 0;
                        current[QUOTA_STATE_SLOT] = 2;
                        throw new MolangException(MolangException.Reason.STEPS, "Program step budget exhausted");
                    }
                }
                if (before < deficit) {
                    if (remaining.compareAndSet(before, 0L)) {
                        current[LEASE_SLOT] = 0;
                        throw new MolangException(MolangException.Reason.STEPS, "Script step budget exhausted");
                    }
                    continue;
                }
                long chunk = before >= LARGE_BUDGET_THRESHOLD ? LEASE_CHUNK_LARGE : LEASE_CHUNK;
                long requested = Math.max(deficit, chunk);
                if (current[QUOTA_STATE_SLOT] == 1) {
                    requested = Math.min(requested, current[QUOTA_REMAINING_SLOT]);
                }
                long take = Math.min(before, requested);
                if (remaining.compareAndSet(before, before - take)) {
                    reserveQuota(current, (int) take);
                    int nextLease = (int) (take - deficit);
                    current[LEASE_SLOT] = nextLease;
                    return nextLease;
                }
            }
        }
        current[LEASE_SLOT] = currentLease;
        steps(needed);
        return current[LEASE_SLOT];
    }

    int maximumDepth() { return maximumDepth; }

    void enter() { enter(depth.get()); }

    void enter(int[] current) {
        stepFast(current);
        if (current[0] >= maximumDepth || current[2]>=512) throw new MolangException(MolangException.Reason.DEPTH, "Script AST depth budget exhausted");
        current[0]++; current[2]++;
    }

    void stepLeaf(int[] current) {
        stepFast(current);
        if (current[0] >= maximumDepth || current[2]>=512) throw new MolangException(MolangException.Reason.DEPTH, "Script AST depth budget exhausted");
    }

    void leave() { leave(depth.get()); }

    void leave(int[] current) { current[0]--; current[2]--; }
    void enterFunction() { enterFunction(depth.get()); }
    void enterFunction(int[] current) {
        stepFast(current);
        if(current[1]>=maximumCallDepth) throw new MolangException(MolangException.Reason.DEPTH,"Script function depth budget exhausted");
        current[3+current[1]]=current[0]; current[1]++; current[0]=0;
    }
    void leaveFunction() { leaveFunction(depth.get()); }
    void leaveFunction(int[] current) { current[1]--; current[0]=current[3+current[1]]; }

    public long remainingSteps() { return remaining.get() + depth.get()[LEASE_SLOT]; }

    /** Aggregate allowance this meter was created with (the frame ceiling, not the remainder). */
    long maximumSteps() { return maximumSteps; }

    /** Current thread's evaluation depth; concurrent workers keep independent counts. */
    public int activeDepth() { return depth.get()[0]; }

    public void checkCancelled() { cancellation.check(); }

    /**
     * Releases any thread-local lease and depth slot held by the calling thread for this budget.
     * Worker threads in batch evaluation should call this in a {@code finally} block so pooled
     * threads do not retain {@link ThreadLocal} entries or stranded leased steps.
     */
    public void releaseThreadState() {
        int[] current = depth.get();
        int unused = current[LEASE_SLOT];
        if (unused > 0) {
            current[LEASE_SLOT] = 0;
            remaining.addAndGet(unused);
        }
        current[LEASE_NESTING_SLOT] = 0;
        current[QUOTA_STATE_SLOT] = 0;
        current[QUOTA_REMAINING_SLOT] = 0;
        current[0] = 0;
        current[1] = 0;
        current[2] = 0;
        depth.remove();
    }
}
