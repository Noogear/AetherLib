package com.aether.objective;

/**
 * Unified result for interactive objective submissions across Achievements, Challenges, and Quests.
 *
 * @param success        {@code true} when at least one completion or incremental progress step succeeded.
 * @param progressed     {@code true} when objective progress changed (partial incremental progress or completion).
 * @param completedTimes number of full completions achieved (0 for partial incremental progress or failure).
 * @param overflowCount  number of reward stacks spilled into the claim box.
 * @param reason         machine-readable outcome code ({@link #REASON_OK}, {@link #REASON_PROGRESSED}, etc.).
 */
public record SubmitOutcome(
        boolean success,
        boolean progressed,
        int completedTimes,
        int overflowCount,
        String reason
) {
    public static final String REASON_OK = "OK";
    public static final String REASON_PROGRESSED = "PROGRESSED";
    public static final String REASON_LOCKED = "LOCKED";
    public static final String REASON_DISABLED = "DISABLED";
    public static final String REASON_DENIED = "DENIED";
    public static final String REASON_COOLDOWN = "COOLDOWN";
    public static final String REASON_MAX_TIMES = "MAX_TIMES";
    public static final String REASON_INSUFFICIENT = "INSUFFICIENT";
    public static final String REASON_ONLINE_RATIO = "ONLINE_RATIO";
    public static final String REASON_CONTRIBUTE_DENIED = "CONTRIBUTE_DENIED";
    public static final String REASON_NOT_ACTIVE = "NOT_ACTIVE";
    public static final String REASON_EXPIRED = "EXPIRED";
    public static final String REASON_NO_INTERACTIVE = "NO_INTERACTIVE";
    public static final String REASON_INVALID = "INVALID";

    public SubmitOutcome {
        reason = reason == null || reason.isBlank() ? REASON_INVALID : reason;
    }

    public static SubmitOutcome ok(int completedTimes, int overflowCount) {
        return new SubmitOutcome(true, true, Math.max(0, completedTimes), Math.max(0, overflowCount), REASON_OK);
    }

    public static SubmitOutcome ok() {
        return ok(1, 0);
    }

    public static SubmitOutcome partialProgress() {
        return new SubmitOutcome(true, true, 0, 0, REASON_PROGRESSED);
    }

    public static SubmitOutcome fail(String reason) {
        return new SubmitOutcome(false, false, 0, 0, reason);
    }
}
