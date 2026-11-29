package com.aether.gui.trmenu;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * Pre-compiled zero-parsing condition evaluator for TrMenu-style {@code condition:} expressions.
 *
 * <p>Built-in syntax (supports {@code &&}, {@code ||}, and {@code !} negation):
 * <ul>
 *   <li>{@code perm:<node>} — checks {@link Player#hasPermission(String)}</li>
 *   <li>{@code context:<tag>} — checks {@link MenuSessionData#contextTag()}</li>
 *   <li>{@code <customName>:<arg>} — delegates to custom evaluators registered in {@link TrMenuRegistry}</li>
 * </ul>
 */
@FunctionalInterface
public interface TrCondition {

    TrCondition ALWAYS_TRUE = (player, session) -> true;

    boolean test(@Nullable Player player, MenuSessionData session);

    static TrCondition compile(
            @Nullable String expression,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        if (expression == null || expression.isBlank()) {
            return ALWAYS_TRUE;
        }
        String trimmed = expression.trim();

        // OR has lower precedence than AND
        if (trimmed.contains("||")) {
            String[] parts = trimmed.split("\\|\\|");
            List<TrCondition> clauses = new ArrayList<>(parts.length);
            for (String part : parts) {
                clauses.add(compile(part, customEvaluators));
            }
            return (player, session) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (clauses.get(i).test(player, session)) return true;
                }
                return false;
            };
        }

        if (trimmed.contains("&&")) {
            String[] parts = trimmed.split("&&");
            List<TrCondition> clauses = new ArrayList<>(parts.length);
            for (String part : parts) {
                clauses.add(compile(part, customEvaluators));
            }
            return (player, session) -> {
                for (int i = 0, n = clauses.size(); i < n; i++) {
                    if (!clauses.get(i).test(player, session)) return false;
                }
                return true;
            };
        }

        boolean negate = trimmed.startsWith("!");
        String atom = negate ? trimmed.substring(1).trim() : trimmed;
        TrCondition base = compileAtom(atom, customEvaluators);
        return negate ? (player, session) -> !base.test(player, session) : base;
    }

    private static TrCondition compileAtom(
            String atom,
            Map<String, BiPredicate<Player, String>> customEvaluators
    ) {
        int colon = atom.indexOf(':');
        if (colon <= 0) {
            // Bare permission shorthand
            return (player, session) -> player != null && player.hasPermission(atom);
        }
        String type = atom.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String arg = atom.substring(colon + 1).trim();

        return switch (type) {
            case "perm", "permission" -> (player, session) -> player != null && player.hasPermission(arg);
            case "context", "ctx" -> {
                String expected = arg.toLowerCase(Locale.ROOT);
                yield (player, session) -> expected.equalsIgnoreCase(session.contextTag());
            }
            default -> {
                BiPredicate<Player, String> custom = customEvaluators != null ? customEvaluators.get(type) : null;
                if (custom != null) {
                    yield (player, session) -> player != null && custom.test(player, arg);
                }
                yield ALWAYS_TRUE;
            }
        };
    }
}
