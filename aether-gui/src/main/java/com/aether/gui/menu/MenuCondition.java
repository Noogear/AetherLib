package com.aether.gui.menu;

import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * Declarative menu condition adapter delegating compilation and evaluation to the unified
 * {@code aether-action} {@link ConditionExpr} engine.
 */
@FunctionalInterface
public interface MenuCondition {

    MenuCondition ALWAYS_TRUE = (player, session) -> true;
    MenuCondition ALWAYS_FALSE = (player, session) -> false;

    boolean test(@Nullable Player player, MenuSession session);

    static MenuCondition compile(
            @Nullable String expression,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_TRUE;
        }
        Map<String, BiPredicate<EvalContext, String>> adapted = null;
        if (customEvaluators != null && !customEvaluators.isEmpty()) {
            adapted = new LinkedHashMap<>(customEvaluators.size());
            for (Map.Entry<String, BiPredicate<Player, String>> e : customEvaluators.entrySet()) {
                BiPredicate<Player, String> fn = e.getValue();
                if (e.getKey() != null && fn != null) {
                    adapted.put(e.getKey().trim().toLowerCase(Locale.ROOT), (ctx, arg) -> fn.test(ctx.player(), arg));
                }
            }
        }
        ConditionExpr compiled = ConditionExpr.compile(expression, adapted);
        return (player, session) -> compiled.test(new SessionEvalContext(player, session != null ? session : MenuSession.EMPTY));
    }

    final class SessionEvalContext implements EvalContext {
        private final @Nullable Player player;
        private final MenuSession session;

        private SessionEvalContext(@Nullable Player player, MenuSession session) {
            this.player = player;
            this.session = session;
        }

        @Override
        public @Nullable Player player() {
            return player;
        }

        @Override
        public @Nullable String variable(String key) {
            return session.resolveConditionValue(key, player);
        }

        @Override
        public boolean hasContextTag(String tag) {
            String active = session.contextTag();
            return active != null && active.equalsIgnoreCase(tag);
        }
    }
}
