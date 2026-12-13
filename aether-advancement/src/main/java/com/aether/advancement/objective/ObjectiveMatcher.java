package com.aether.advancement.objective;

import com.aether.action.EvalContext;
import com.aether.trigger.bus.TriggerSignal;

public final class ObjectiveMatcher {
    private ObjectiveMatcher() {}

    public static double delta(ObjectiveSpec objective, TriggerSignal signal, EvalContext context) {
        return matches(objective, signal, context) ? Math.min(objective.target(), signal.amount()) : 0;
    }

    public static boolean matches(ObjectiveSpec objective, TriggerSignal signal, EvalContext context) {
        if (!objective.triggerId().equals(signal.triggerId())) return false;
        if (context == signal) {
            return objective.antiAbuse().allowsAfterFilter(objective.compiledFilter(), signal);
        }
        return objective.compiledFilter().test(context) && objective.antiAbuse().allows(signal);
    }
}
