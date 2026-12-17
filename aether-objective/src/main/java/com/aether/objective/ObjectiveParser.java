package com.aether.objective;

import com.aether.action.ActionRegistry;
import com.aether.action.GroupDefinitions;
import com.aether.objective.type.ObjectiveBuilder;
import com.aether.objective.type.ObjectiveParseInput;
import com.aether.objective.type.ObjectiveType;
import com.aether.objective.type.TriggerObjectiveType;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.GameMode;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Parses YAML objective definitions by dispatching to the open {@link ObjectiveBuilder}.
 */
public final class ObjectiveParser {

    private final ActionRegistry actions;
    private final @Nullable TriggerBus bus;
    private final Set<GameMode> globalIgnoredGameModes;
    private final ObjectiveBuilder builder;

    public ObjectiveParser(ActionRegistry actions) {
        this(actions, null, AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES, ObjectiveBuilder.defaults());
    }

    public ObjectiveParser(ActionRegistry actions, @Nullable TriggerBus bus) {
        this(actions, bus, AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES, ObjectiveBuilder.defaults());
    }

    public ObjectiveParser(ActionRegistry actions, @Nullable TriggerBus bus, @Nullable Set<GameMode> globalIgnoredGameModes) {
        this(actions, bus, globalIgnoredGameModes, ObjectiveBuilder.defaults());
    }

    public ObjectiveParser(ActionRegistry actions, @Nullable TriggerBus bus,
                           @Nullable Set<GameMode> globalIgnoredGameModes, ObjectiveBuilder builder) {
        this.actions = actions;
        this.bus = bus;
        this.globalIgnoredGameModes = globalIgnoredGameModes == null
                ? AntiAbusePolicy.DEFAULT_IGNORED_GAME_MODES
                : Set.copyOf(globalIgnoredGameModes);
        this.builder = Objects.requireNonNull(builder, "builder");
    }

    public ObjectiveSpec objective(Map<String, Object> fields) {
        return objective(fields, GroupDefinitions.EMPTY);
    }

    public ObjectiveSpec objective(Map<String, Object> fields, @Nullable GroupDefinitions groups) {
        GroupDefinitions effectiveGroups = groups == null ? GroupDefinitions.EMPTY : groups;
        String id = ObjectiveParseInput.string(fields, "trigger", "");
        ObjectiveType type = builder.resolveType(id);
        ObjectiveType effectiveType = type != null ? type : TriggerObjectiveType.INSTANCE;

        var params = new LinkedHashMap<>(fields);
        params.keySet().removeAll(Set.of("trigger", "condition", "mode", "target", "anti-abuse"));
        var mode = enumValue(ObjectiveMode.class, fields.get("mode"), effectiveType.defaultMode());
        var antiAbuse = map(fields.get("anti-abuse"));
        TriggerType triggerType = bus != null ? bus.triggerType(id) : null;
        var policy = AntiAbusePolicy.forTrigger(triggerType, antiAbuse, globalIgnoredGameModes);
        Object expandedCondition = effectiveGroups.expandCondition(fields.get("condition"));
        Map<String, ?> filterFields = effectiveType.skipBaseFieldFilters() ? Map.of() : fields;
        TriggerFilterCompiler.CompiledFilter compiledFilter =
                TriggerFilterCompiler.compile(actions, expandedCondition, filterFields);

        ObjectiveParseInput input = new ObjectiveParseInput(
                id, fields, params, mode, policy, compiledFilter, actions, effectiveGroups);
        return effectiveType.parse(input);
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

    private static <E extends Enum<E>> E enumValue(Class<E> type, Object raw, E fallback) {
        if (raw == null) return fallback;
        return Enum.valueOf(type, raw.toString().trim().replace('-', '_').toUpperCase(Locale.ROOT));
    }
}
