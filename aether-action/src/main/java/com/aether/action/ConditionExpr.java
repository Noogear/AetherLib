package com.aether.action;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Unified startup-compiled condition evaluator shared across menus, commands, triggers, NPCs,
 * and script actions. Parsing and comparison live in {@link ConditionParser},
 * {@link ConditionTokenizer}, and {@link ConditionComparator}.
 */
@FunctionalInterface
public interface ConditionExpr {

    ConditionExpr ALWAYS_TRUE = _ -> true;
    ConditionExpr ALWAYS_FALSE = _ -> false;

    boolean test(EvalContext context);

    default boolean test(@Nullable Player player, @Nullable Map<String, String> variables) {
        return test(EvalContext.of(null, player, variables != null ? variables : Map.of()));
    }

    default boolean test(@Nullable Player player) {
        return test(EvalContext.of(null, player));
    }

    static ConditionExpr compile(@Nullable String expression) {
        return ConditionParser.compile(expression, CoreActionTypes.defaultConditions());
    }

    static ConditionExpr compile(
            @Nullable String expression,
            @Nullable Map<String, ConditionType> conditions
    ) {
        return ConditionParser.compile(expression, conditions);
    }

    static ConditionExpr compileObject(@Nullable Object raw) {
        return ConditionParser.compileObject(raw, CoreActionTypes.defaultConditions());
    }

    static ConditionExpr compileObject(
            @Nullable Object raw,
            @Nullable Map<String, ConditionType> conditions
    ) {
        return ConditionParser.compileObject(raw, conditions);
    }

    static ConditionExpr compileChance(String rawArg) {
        return ConditionParser.compileChance(rawArg);
    }
}
