package dev.spm.core.api.action;

/** How a newly selected action may replace the action currently playing on the same channel. */
public enum InterruptPolicy {
    /** Always replaceable. */
    ALWAYS,
    /** Replaceable only while the channel is otherwise idle (no higher-priority demand). */
    ONLY_IF_IDLE,
    /** Locked until the clip finishes; nothing interrupts it. */
    NEVER,
    /** Replaced only by an action of equal or higher priority. */
    CHANNEL_PRIORITY
}
