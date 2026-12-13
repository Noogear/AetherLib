package com.aether.gui.menu;

import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

/**
 * Declarative menu condition adapter delegating compilation and evaluation to the unified
 * {@code aether-action} {@link ConditionExpr} engine.
 */
public final class MenuCondition {

    static final Pattern STATE = Pattern.compile("\\{\\s*state(?:[._]seconds)?\\s*}", Pattern.CASE_INSENSITIVE);

    public static final MenuCondition ALWAYS_TRUE = new MenuCondition(ConditionExpr.ALWAYS_TRUE, false);
    public static final MenuCondition ALWAYS_FALSE = new MenuCondition(ConditionExpr.ALWAYS_FALSE, false);

    private final ConditionExpr expression;
    private final boolean usesSlotState;

    private MenuCondition(ConditionExpr expression, boolean usesSlotState) {
        this.expression = expression;
        this.usesSlotState = usesSlotState;
    }

    public boolean test(@Nullable Player player, MenuSession session) {
        return test(player, session, -1, null, null);
    }

    boolean usesSlotState() {
        return usesSlotState;
    }

    boolean test(@Nullable Player player, MenuSession session, int slot,
                 @Nullable SlotStateController state, @Nullable ClickType click) {
        if (expression == ConditionExpr.ALWAYS_TRUE) return true;
        if (expression == ConditionExpr.ALWAYS_FALSE) return false;
        return expression.test(new SlotEvalContext(player, session != null ? session : MenuSession.EMPTY,
                usesSlotState && state != null ? state.at(slot) : null, click));
    }

    public static MenuCondition compileObject(
            @Nullable Object expression,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        return compile(expression, customEvaluators);
    }

    public static MenuCondition compile(
            @Nullable Object expression,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        if (expression == null || expression instanceof String text && text.isBlank()) {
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
        ConditionExpr compiled = ConditionExpr.compileObject(expression, adapted);
        return new MenuCondition(compiled, STATE.matcher(expression.toString()).find());
    }

    private record SlotEvalContext(@Nullable Player player, MenuSession session,
                                   @Nullable SlotStateController.State state,
                                   @Nullable ClickType click) implements EvalContext {
        @Override
        public @Nullable String variable(String key) {
            String normalized = key.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case "click" -> click != null ? click.name() : null;
                case "state" -> state != null ? state.name() : null;
                case "state.seconds", "state_seconds" -> state != null ? Integer.toString(state.seconds()) : null;
                default -> session.findNormalizedConditionValue(normalized, player);
            };
        }

        @Override
        public boolean hasContextTag(String tag) {
            String active = session.contextTag();
            return active != null && active.equalsIgnoreCase(tag);
        }
    }
}
