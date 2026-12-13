package com.aether.trigger.bus;

import com.aether.action.ConditionExpr;
import com.aether.action.ReactionPlan;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.scope.ScopeType;

import java.util.Objects;

public record TriggerHandler(String triggerId, TriggerBus.EventOptions options, ConditionExpr filter,
                             AntiAbusePolicy antiAbuse, ConditionExpr requirement, ScopeType cooldownScope,
                             long cooldownMillis, ReactionPlan actions) {
    public TriggerHandler {
        TriggerBus.validateId(triggerId);
        Objects.requireNonNull(options);
        Objects.requireNonNull(filter);
        Objects.requireNonNull(antiAbuse);
        Objects.requireNonNull(requirement);
        Objects.requireNonNull(cooldownScope);
        Objects.requireNonNull(actions);
        if (cooldownMillis < 0) throw new IllegalArgumentException("Cooldown cannot be negative");
    }
}
