package com.aether.action;

import org.bukkit.Bukkit;

import java.util.function.Consumer;

@FunctionalInterface
public interface TargetResolver {
    void dispatch(String selector, EvalContext source, Consumer<EvalContext> action);

    default ActionResult dispatchResult(String selector, EvalContext source, Consumer<EvalContext> action) {
        dispatch(selector, source, action);
        return ActionResult.CONTINUE;
    }

    static ActionResult execute(String selector, EvalContext source, Consumer<EvalContext> action) {
        if (selector.equalsIgnoreCase("self")) {
            action.accept(source);
            return ActionResult.CONTINUE;
        }
        var resolver = Bukkit.getServer() == null ? null : Bukkit.getServicesManager().load(TargetResolver.class);
        if (resolver == null) return ActionResult.fail("TARGET_RESOLVER_UNAVAILABLE", null);
        return resolver.dispatchResult(selector, source, action);
    }
}
