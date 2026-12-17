package com.aether.action;

import com.aether.action.condition.type.CoreConditionTypes;
import com.aether.action.type.CommandAction;
import com.aether.action.type.MessageAction;
import com.aether.action.type.SoundAction;
import com.aether.action.type.TitleAction;
import com.aether.action.type.UiRouteAction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Coordinator registering all modular builtin action and condition types into an {@link ActionRegistry}. */
public final class CoreActionTypes {

    private static final List<ActionType> ACTIONS = buildActions();
    private static final List<ConditionType> CONDITIONS = CoreConditionTypes.types();
    private static final Map<String, ConditionType> CONDITION_MAP = buildConditionMap();

    private CoreActionTypes() {}

    public static void registerAll(ActionRegistry registry) {
        for (ActionType type : ACTIONS) {
            registry.registerIdempotent(type);
        }
        for (ConditionType type : CONDITIONS) {
            registry.registerIdempotent(type);
        }
    }

    public static Map<String, ConditionType> defaultConditions() {
        return CONDITION_MAP;
    }

    private static List<ActionType> buildActions() {
        List<ActionType> out = new ArrayList<>();
        out.addAll(MessageAction.types());
        out.addAll(TitleAction.types());
        out.addAll(SoundAction.types());
        out.addAll(CommandAction.types());
        out.addAll(UiRouteAction.types());
        return List.copyOf(out);
    }

    private static Map<String, ConditionType> buildConditionMap() {
        Map<String, ConditionType> map = new LinkedHashMap<>(CONDITIONS.size());
        for (ConditionType type : CONDITIONS) {
            map.put(type.name(), type);
        }
        return Map.copyOf(map);
    }
}
