package com.aether.action;

/**
 * Execution control outcome for a compiled {@link Action}.
 */
public sealed interface ActionResult permits ActionResult.Continue, ActionResult.Stop, ActionResult.Delay {

    ActionResult CONTINUE = new Continue();
    ActionResult STOP = new Stop();

    record Continue() implements ActionResult {
    }

    record Stop() implements ActionResult {
    }

    record Delay(long ticks) implements ActionResult {
        public Delay {
            ticks = Math.max(1L, ticks);
        }
    }

    static ActionResult delay(long ticks) {
        return new Delay(ticks);
    }
}
