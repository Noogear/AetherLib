package com.aether.advancement.delivery;

import com.aether.action.EvalContext;
import org.jetbrains.annotations.Nullable;

@FunctionalInterface
public interface DisplayableReward {
    @Nullable RewardDisplay display(EvalContext ctx);
}
