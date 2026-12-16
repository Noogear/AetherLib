package com.aether.objective;

import com.aether.action.ActionRegistry;
import com.aether.action.ConditionExpr;
import com.aether.action.GroupDefinitions;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.GameMode;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class ObjectiveParser {

    private final ActionRegistry actions;
    private final @Nullable TriggerBus bus;
    private final Set<GameMode> globalIgnoredGameModes;

    public ObjectiveParser(ActionRegistry actions) {
        this(actions, null, AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES);
    }

    public ObjectiveParser(ActionRegistry actions, @Nullable TriggerBus bus) {
        this(actions, bus, AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES);
    }

    public ObjectiveParser(ActionRegistry actions, @Nullable TriggerBus bus, @Nullable Set<GameMode> globalIgnoredGameModes) {
        this.actions = actions;
        this.bus = bus;
        this.globalIgnoredGameModes = globalIgnoredGameModes == null
                ? AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES
                : Set.copyOf(globalIgnoredGameModes);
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
        TriggerType triggerType = bus != null ? bus.triggerType(id) : null;
        var policy = AntiAbusePolicy.forTrigger(triggerType, antiAbuse, globalIgnoredGameModes);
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

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object raw = values.get(key);
        return raw == null ? fallback : raw.toString();
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object raw = values.get(key);
        if (raw == null) return fallback;
        if (raw instanceof Boolean bool) return bool;
        throw new IllegalArgumentException("Expected boolean for " + key);
    }

    private static double decimal(Map<String, Object> values, String key, double fallback) {
        Object raw = values.get(key);
        if (raw == null) return fallback;
        if (raw instanceof Number number) return number.doubleValue();
        return Double.parseDouble(raw.toString().trim());
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Object raw, E fallback) {
        if (raw == null) return fallback;
        return Enum.valueOf(type, raw.toString().trim().replace('-', '_').toUpperCase(java.util.Locale.ROOT));
    }
}
