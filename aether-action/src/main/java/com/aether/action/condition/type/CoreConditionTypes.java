package com.aether.action.condition.type;

import com.aether.action.ActionKeys;
import com.aether.action.ActionType;
import com.aether.action.ConditionExpr;
import com.aether.action.ConditionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Builtin core conditions ({@code perm}, {@code world}, {@code chance}, {@code context}). */
public final class CoreConditionTypes {

    private CoreConditionTypes() {}

    public static List<ConditionType> types() {
        return List.of(
                ConditionType.compiled(ActionKeys.aether("perm"), "player", raw -> {
                    String arg = raw == null ? "" : raw.trim();
                    if (arg.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
                    boolean dynamic = ActionType.hasDynamicToken(arg);
                    return dynamic
                            ? ctx -> ctx.player() != null && ctx.player().hasPermission(ctx.expand(arg))
                            : ctx -> ctx.player() != null && ctx.player().hasPermission(arg);
                }, ParamSpec.string("node", true)),
                ConditionType.compiled(ActionKeys.aether("world"), "world", CoreConditionTypes::compileWorld,
                        ParamSpec.of("world", ParamType.WORLD, true)),
                ConditionType.compiled(ActionKeys.aether("chance"), "general", ConditionExpr::compileChance,
                        ParamSpec.string("probability", true)),
                ConditionType.compiled(ActionKeys.aether("context"), "general", raw -> {
                    String norm = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
                    return norm.isEmpty() ? ConditionExpr.ALWAYS_FALSE : ctx -> ctx.hasContextTag(norm);
                }, ParamSpec.string("tag", true))
        );
    }

    private static ConditionExpr compileWorld(String raw) {
        String arg = raw == null ? "" : raw.trim();
        if (arg.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        if (ActionType.hasDynamicToken(arg)) {
            return ctx -> {
                String world = resolveWorldName(ctx);
                if (world == null) return false;
                return matchesWorldList(world, ctx.expand(arg).trim());
            };
        }
        Set<String> allowed = parseLowerSet(arg);
        if (allowed.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        if (allowed.size() == 1) {
            String single = allowed.iterator().next();
            return ctx -> {
                String world = resolveWorldName(ctx);
                return world != null && world.equalsIgnoreCase(single);
            };
        }
        return ctx -> {
            String world = resolveWorldName(ctx);
            return world != null && allowed.contains(world.toLowerCase(Locale.ROOT));
        };
    }

    private static String resolveWorldName(EvalContext ctx) {
        Object rawWorld = ctx.rawVariable("world");
        if (rawWorld instanceof World w) return w.getName();
        if (rawWorld instanceof String s && !s.isBlank()) return s;
        Player p = ctx.player();
        return p != null ? p.getWorld().getName() : null;
    }

    private static Set<String> parseLowerSet(String raw) {
        var set = new HashSet<String>();
        for (String token : raw.split("[,;]")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) set.add(trimmed);
        }
        return Set.copyOf(set);
    }

    private static boolean matchesWorldList(String actual, String expectedCsv) {
        for (String token : expectedCsv.split("[,;]")) {
            if (actual.equalsIgnoreCase(token.trim())) return true;
        }
        return false;
    }
}
