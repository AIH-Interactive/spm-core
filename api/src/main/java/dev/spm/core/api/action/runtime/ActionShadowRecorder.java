package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionId;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Bounded, deduplicated recorder for SHADOW dual-run comparisons of the legacy predicate selection
 * against the {@link ActionStateMachine} selection.
 *
 * <p>Diagnostics only: recording never affects playback, never throws on ordinary input and keeps at
 * most {@value #MAX_ENTRIES} distinct discrepancies. Entries are formatted into the required SHADOW
 * diff ledger schema
 * ({@code | 模型 | 动作 ID | LEGACY 选中 | NEW 选中 | 判定 | 理由 |}).
 *
 * <p>The recorder is self-contained by design: it holds its own {@link System.Logger} and asks an
 * injectable {@link BooleanSupplier} whether verbose logging is enabled, so the kernel needs no Host
 * configuration type and no logging framework.
 */
public final class ActionShadowRecorder {

    private static final int MAX_ENTRIES = 512;
    private static final System.Logger LOGGER = System.getLogger(ActionShadowRecorder.class.getName());
    private static final ActionShadowRecorder GLOBAL = new ActionShadowRecorder();

    private static volatile BooleanSupplier debugEnabled = () -> false;

    /**
     * A deduplication key: one row per (model, channel, action, legacy clip, new clip) combination.
     *
     * @param modelId the model identifier, {@code "unknown"} when absent
     * @param channel the channel being compared
     * @param actionId the semantic action, may be {@code null}
     * @param legacyClip the normalized legacy clip name
     * @param newClip the normalized new clip name
     */
    public record DiffKey(
            String modelId,
            ActionChannel channel,
            ActionId actionId,
            String legacyClip,
            String newClip) {
    }

    /**
     * One recorded discrepancy.
     *
     * @param modelId the model identifier
     * @param channel the channel being compared
     * @param actionId the semantic action, may be {@code null}
     * @param legacyClip the normalized legacy clip name
     * @param newClip the normalized new clip name
     * @param firstSeenMs wall-clock time the discrepancy was first seen
     * @param occurrences how many times the same discrepancy repeated
     */
    public record DiffEntry(
            String modelId,
            ActionChannel channel,
            ActionId actionId,
            String legacyClip,
            String newClip,
            long firstSeenMs,
            int occurrences) {
    }

    private final Map<DiffKey, DiffEntry> diffs = new LinkedHashMap<>();

    /** Creates an independent recorder; most callers use {@link #global()}. */
    public ActionShadowRecorder() {
    }

    /**
     * Returns the process-wide recorder.
     *
     * @return the shared recorder
     */
    public static ActionShadowRecorder global() {
        return GLOBAL;
    }

    /**
     * Installs the verbosity probe the host config drives. {@code null} restores "never log".
     *
     * @param supplier the probe, may be {@code null}
     */
    public static void setDebugEnabled(BooleanSupplier supplier) {
        debugEnabled = supplier == null ? () -> false : supplier;
    }

    /**
     * Tests whether verbose shadow logging is enabled.
     *
     * @return the current verbosity verdict
     */
    public static boolean isDebugEnabled() {
        BooleanSupplier supplier = debugEnabled;
        return supplier != null && supplier.getAsBoolean();
    }

    /**
     * Records one comparison when the two selections differ.
     *
     * @param modelId the model identifier, may be {@code null}
     * @param channel the channel being compared
     * @param actionId the semantic action, may be {@code null}
     * @param legacyClip the legacy clip name, may be {@code null}
     * @param newClip the new clip name, may be {@code null}
     * @return {@code true} if the two sides differed (whether or not a new row was created)
     */
    public boolean recordIfDifferent(
            String modelId,
            ActionChannel channel,
            ActionId actionId,
            String legacyClip,
            String newClip) {
        Objects.requireNonNull(channel, "channel");
        String normLegacy = normalizeClip(legacyClip);
        String normNew = normalizeClip(newClip);
        if (normLegacy.equals(normNew)) {
            return false;
        }
        String safeModel = (modelId == null || modelId.isEmpty()) ? "unknown" : modelId;
        DiffKey key = new DiffKey(safeModel, channel, actionId, normLegacy, normNew);
        boolean addedNew = false;
        synchronized (this.diffs) {
            DiffEntry existing = this.diffs.get(key);
            if (existing != null) {
                this.diffs.put(key, new DiffEntry(
                        existing.modelId(),
                        existing.channel(),
                        existing.actionId(),
                        existing.legacyClip(),
                        existing.newClip(),
                        existing.firstSeenMs(),
                        existing.occurrences() + 1));
            } else {
                if (this.diffs.size() >= MAX_ENTRIES) {
                    var oldest = this.diffs.keySet().iterator();
                    if (oldest.hasNext()) {
                        oldest.next();
                        oldest.remove();
                    }
                }
                this.diffs.put(key, new DiffEntry(
                        safeModel,
                        channel,
                        actionId,
                        normLegacy,
                        normNew,
                        System.currentTimeMillis(),
                        1));
                addedNew = true;
            }
        }
        if (addedNew && isDebugEnabled()) {
            LOGGER.log(System.Logger.Level.INFO,
                    "[SM-ACTION-SHADOW] model=" + safeModel
                            + " channel=" + channel
                            + " actionId=" + (actionId == null ? "-" : actionId.key())
                            + " legacy=" + normLegacy
                            + " new=" + normNew);
        }
        return true;
    }

    /**
     * Returns a snapshot of the recorded discrepancies, oldest first.
     *
     * @return a mutable copy of the entries
     */
    public List<DiffEntry> entries() {
        synchronized (this.diffs) {
            return new ArrayList<>(this.diffs.values());
        }
    }

    /**
     * Returns how many distinct discrepancies are recorded.
     *
     * @return the row count
     */
    public int count() {
        synchronized (this.diffs) {
            return this.diffs.size();
        }
    }

    /** Drops every recorded discrepancy. */
    public void clear() {
        synchronized (this.diffs) {
            this.diffs.clear();
        }
    }

    /**
     * Formats every recorded discrepancy as the SHADOW diff ledger markdown table.
     *
     * @return the markdown table, including its header row
     */
    public String formatMarkdownTable() {
        StringBuilder sb = new StringBuilder();
        sb.append("| 模型 | 动作 ID | LEGACY 选中 | NEW 选中 | 判定 | 理由 |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (DiffEntry entry : entries()) {
            sb.append("| ")
                    .append(entry.modelId()).append(" | ")
                    .append(entry.actionId() == null ? "-" : entry.actionId().key()).append(" | ")
                    .append(entry.legacyClip()).append(" | ")
                    .append(entry.newClip()).append(" | ")
                    .append("pending").append(" | ")
                    .append("occurrences=").append(entry.occurrences())
                    .append(" |\n");
        }
        return sb.toString();
    }

    private static String normalizeClip(String clip) {
        return (clip == null || clip.isEmpty()) ? "<none>" : clip;
    }
}
