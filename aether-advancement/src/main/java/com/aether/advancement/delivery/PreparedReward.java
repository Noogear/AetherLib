package com.aether.advancement.delivery;

import com.aether.action.Action;
import com.aether.action.EvalContext;
import org.jetbrains.annotations.Nullable;

public interface PreparedReward extends Action {
    @Nullable Action prepare(EvalContext context);
}
