package com.aether.action;

import com.aether.action.meta.ParamSpec;
import org.bukkit.NamespacedKey;

import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public record ConditionType(
        NamespacedKey key,
        String category,
        List<ParamSpec> params,
        Function<String, ConditionExpr> compiler
) {
    public ConditionType {
        Objects.requireNonNull(key, "key");
        category = (category == null || category.isBlank()) ? key.getNamespace() : category.trim();
        params = params == null ? List.of() : List.copyOf(params);
        Objects.requireNonNull(compiler, "compiler");
    }

    public String name() {
        return key.getKey();
    }

    public String ownerPlugin() {
        return key.getNamespace();
    }

    public String template() {
        if (params.isEmpty()) return name();
        String joined = params.stream()
                .map(p -> "{" + p.key() + "}")
                .collect(Collectors.joining(" "));
        return name() + ": " + joined;
    }

    public static ConditionType flag(NamespacedKey key, String category, Predicate<EvalContext> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        ConditionExpr expr = predicate::test;
        return new ConditionType(key, category, List.of(), _ -> expr);
    }

    public static ConditionType of(NamespacedKey key, String category, BiPredicate<EvalContext, String> evaluator, ParamSpec... params) {
        Objects.requireNonNull(evaluator, "evaluator");
        return new ConditionType(key, category, List.of(params), raw -> {
            String arg = raw == null ? "" : raw;
            boolean dynamic = ActionType.hasDynamicToken(arg);
            return dynamic
                    ? ctx -> evaluator.test(ctx, ctx.expand(arg))
                    : ctx -> evaluator.test(ctx, arg);
        });
    }

    public static ConditionType compiled(NamespacedKey key, String category, Function<String, ConditionExpr> compiler, ParamSpec... params) {
        return new ConditionType(key, category, List.of(params), compiler);
    }
}
