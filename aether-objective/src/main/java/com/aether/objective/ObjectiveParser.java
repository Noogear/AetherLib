package com.aether.objective;

import com.aether.action.Action;
import com.aether.action.ConditionExpr;
import com.aether.action.GroupDefinitions;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import org.bukkit.GameMode;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared parser for objective definitions, used by advancements, challenges, and quests
 * without depending on the achievement loader.
 */
public final class ObjectiveParser {

    private final Action.Registry actions;

    public ObjectiveParser(Action.Registry actions) {
        this.actions = actions;
    }

    public ObjectiveSpec objective(Map<String, Object> fields) {
        return objective(fields, GroupDefinitions.EMPTY);
    }

    public ObjectiveSpec objective(Map<String, Object> fields, @Nullable GroupDefinitions groups) {
        GroupDefinitions effectiveGroups = groups == null ? GroupDefinitions.EMPTY : groups;
        String id = string(fields, "trigger", "");
        var params = new LinkedHashMap<>(fields);
        params.keySet().removeAll(Set.of("trigger", "condition", "mode", "target", "anti-abuse"));
        var mode = enumValue(ObjectiveMode.class, fields.get("mode"),
                id.equals(PapiObjective.ID) ? ObjectiveMode.STATEFUL_BOOL : ObjectiveMode.INCREMENTAL);
        var antiAbuse = map(fields.get("anti-abuse"));
        var gameModes = EnumSet.noneOf(GameMode.class);
        for (String gameMode : strings(antiAbuse.getOrDefault("ignore-game-modes", List.of("CREATIVE")))) {
            gameModes.add(GameMode.valueOf(gameMode.toUpperCase(Locale.ROOT)));
        }
        var policy = new AntiAbusePolicy(gameModes, Set.copyOf(strings(antiAbuse.get("world-blacklist"))),
                Set.copyOf(strings(antiAbuse.get("world-whitelist"))), bool(antiAbuse, "ignore-placed-blocks", true),
                bool(antiAbuse, "ignore-spawner", true), bool(antiAbuse, "ignore-silk-touch", false),
                TriggerActionLibrary.ttlMillis(string(antiAbuse, "pvp-victim-cooldown", "0")));
        Object expandedCondition = effectiveGroups.expandCondition(fields.get("condition"));
        Map<String, ?> filterFields = (id.equals(InteractiveTriggerChannel.NEARBY_SCAN) || id.equals(PapiObjective.ID))
                ? Map.of() : fields;
        TriggerFilterCompiler.CompiledFilter compiledFilter = TriggerFilterCompiler.compile(actions, expandedCondition, filterFields);
        double target = id.equals(PapiObjective.ID) && mode == ObjectiveMode.STATEFUL_BOOL
                ? 1 : decimal(fields, "target", 1);
        if (id.equals(PapiObjective.ID)) {
            String placeholder = string(params, "placeholder", "");
            if (!placeholder.matches("%[^%]+%")) throw new IllegalArgumentException("Invalid PAPI placeholder");
            if (mode == ObjectiveMode.STATEFUL_BOOL) {
                var check = new PapiObjective.Check(placeholder, string(params, "operator", "=="),
                        string(fields, "target", ""));
                ConditionExpr base = compiledFilter.condition();
                compiledFilter = new TriggerFilterCompiler.CompiledFilter(
                        ctx -> ctx.player() != null && base.test(ctx) && check.matches(ctx.player()), null, null);
            } else if (mode != ObjectiveMode.STATEFUL_VALUE) {
                throw new IllegalArgumentException("PAPI objectives require a stateful mode");
            }
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_ITEM)) {
            Object rawItem = params.get("item");
            String item = rawItem == null ? "" : rawItem.toString();
            target = decimal(params, "amount", target);
            if (item.isBlank() || target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid item submission");
            }
            if (params.containsKey("consume")) bool(params, "consume", true);
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_EXP)) {
            target = decimal(params, "amount", target);
            if (target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Invalid experience submission");
            }
        }
        if (id.equals(InteractiveTriggerChannel.SUBMIT_CURRENCY)) {
            target = decimal(params, "amount", target);
            if (!Double.isFinite(target) || target <= 0) {
                throw new IllegalArgumentException("Invalid currency submission");
            }
            if (params.containsKey("consume")) bool(params, "consume", true);
        }
        return new ObjectiveSpec(id, compiledFilter, target, mode, params, policy);
    }

    private static Map<String, Object> map(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException("Expected a YAML mapping");
        var result = new LinkedHashMap<String, Object>();
        map.forEach((key, entry) -> {
            if (!(key instanceof String string)) throw new IllegalArgumentException("Expected a string YAML key");
            result.put(string, entry);
        });
        return result;
    }

    private static List<?> list(Object value) {
        if (value == null) return List.of();
        return value instanceof List<?> list ? list : List.of(value);
    }

    private static List<String> strings(Object value) {
        return list(value).stream().map(item -> {
            if (!(item instanceof String text)) throw new IllegalArgumentException("Expected text, got " + item);
            return text;
        }).toList();
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object raw = values.get(key);
        return raw == null ? fallback : raw.toString();
    }

    private static double decimal(Map<String, Object> values, String key, double fallback) {
        Object value = values.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("Expected finite number for " + key);
        }
        return number.doubleValue();
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean bool)) throw new IllegalArgumentException("Expected boolean for " + key);
        return bool;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Object value, E fallback) {
        return value == null ? fallback : Enum.valueOf(type, value.toString().replace('-', '_').toUpperCase(Locale.ROOT));
    }
}
