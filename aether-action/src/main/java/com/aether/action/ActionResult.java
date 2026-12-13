package com.aether.action;

import org.jetbrains.annotations.Nullable;

/**
 * Execution control outcome for a compiled {@link Action}.
 */
public sealed interface ActionResult permits ActionResult.Continue, ActionResult.Stop, ActionResult.Delay,
        ActionResult.Pending, ActionResult.Fail {

    ActionResult CONTINUE = new Continue();
    ActionResult STOP = new Stop();
    ActionResult FAIL = new Fail("ACTION_FAILED", null);
    ActionResult SKIPPED = new Fail("SKIPPED", null);

    record Continue() implements ActionResult {
    }

    record Stop() implements ActionResult {
    }

    record Pending(java.util.concurrent.CompletionStage<ActionResult> completion) implements ActionResult {}

    default boolean suspended() { return this instanceof Delay || this instanceof Pending; }

    record Delay(long ticks) implements ActionResult {
        public Delay {
            ticks = Math.max(1L, ticks);
        }
    }

    record Fail(String code, @Nullable String message) implements ActionResult {
        public Fail {
            code = (code == null || code.isBlank()) ? "ACTION_FAILED" : code;
        }
    }

    static ActionResult delay(long ticks) {
        return new Delay(ticks);
    }

    static ActionResult fail(String code, @Nullable String message) {
        return new Fail(code, message);
    }
}
