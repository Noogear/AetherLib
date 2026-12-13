package com.aether.trigger.variable;

import com.aether.action.EvalContext;
import org.jetbrains.annotations.Nullable;

@FunctionalInterface
public interface VariableResolver {
    default String namespace() {
        return "";
    }

    @Nullable String resolve(EvalContext context, String key);

    default @Nullable Object resolveRaw(EvalContext context, String key) {
        return resolve(context, key);
    }
}
