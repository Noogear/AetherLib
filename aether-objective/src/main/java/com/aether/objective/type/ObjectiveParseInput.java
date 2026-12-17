package com.aether.objective.type;

import com.aether.action.ActionRegistry;
import com.aether.action.GroupDefinitions;
import com.aether.objective.ObjectiveMode;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;

import java.util.Map;

/**
 * Input bundle passed into {@link ObjectiveType#parse(ObjectiveParseInput)} and {@link ObjectiveBuilder}.
 */
public record ObjectiveParseInput(
        String triggerId,
        Map<String, Object> fields,
        Map<String, Object> params,
        ObjectiveMode mode,
        AntiAbusePolicy policy,
        TriggerFilterCompiler.CompiledFilter baseFilter,
        ActionRegistry actions,
        GroupDefinitions groups
) {
    public static String string(Map<String, Object> values, String key, String fallback) {
        Object raw = values.get(key);
        return raw == null ? fallback : raw.toString();
    }

    public static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object raw = values.get(key);
        if (raw == null) return fallback;
        if (raw instanceof Boolean b) return b;
        throw new IllegalArgumentException("Expected boolean for " + key);
    }

    public static double decimal(Map<String, Object> values, String key, double fallback) {
        Object raw = values.get(key);
        if (raw == null) return fallback;
        if (raw instanceof Number n) return n.doubleValue();
        return Double.parseDouble(raw.toString().trim());
    }
}
