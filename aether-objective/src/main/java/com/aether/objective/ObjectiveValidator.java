package com.aether.objective;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.ItemMatcher;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Single source of truth for validating {@link ObjectiveSpec} definitions and declaring
 * built-in objective trigger channels across Achievements, Challenges, and Quests.
 */
public final class ObjectiveValidator {
    private static final List<TriggerType> BUILTIN_OBJECTIVE_TYPES = List.of(
            TriggerType.builder(InteractiveTriggerChannel.CHECKMARK, "interactive")
                    .owner("aether").modes(TriggerType.MODE_INCREMENTAL).build(),
            TriggerType.builder(InteractiveTriggerChannel.SUBMIT_ITEM, "interactive")
                    .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                    .extra(
                            ParamSpec.of("item", ParamType.ITEM_SPEC, true),
                            ParamSpec.integer("amount", true, 16, 1.0, 1000000.0),
                            ParamSpec.bool("consume", true)
                    )
                    .facts(Map.of("item", "string")).build(),
            TriggerType.builder(InteractiveTriggerChannel.SUBMIT_EXP, "interactive")
                    .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                    .extra(
                            ParamSpec.integer("amount", true, 10, 1.0, 1000000.0),
                            ParamSpec.select("unit", false, List.of("POINTS", "LEVELS"), "POINTS"),
                            ParamSpec.bool("consume", true)
                    ).build(),
            TriggerType.builder(InteractiveTriggerChannel.SUBMIT_CURRENCY, "interactive")
                    .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                    .extra(
                            ParamSpec.decimal("amount", true, 100.0, 0.01, null),
                            ParamSpec.of("currency", ParamType.CURRENCY, false),
                            ParamSpec.bool("consume", true)
                    )
                    .facts(Map.of("currency", "string")).build(),
            TriggerType.builder(InteractiveTriggerChannel.NEARBY_SCAN, "interactive")
                    .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                    .extra(
                            ParamSpec.integer("radius", false, 8, 1.0, 16.0),
                            ParamSpec.countMap("blocks", false, ParamType.BLOCK_SPEC),
                            ParamSpec.countMap("material-tags", false, ParamType.BLOCK_SPEC),
                            ParamSpec.countMap("fluid-tags", false, ParamType.FLUID_TAG),
                            ParamSpec.countMap("entities", false, ParamType.ENTITY_SPEC),
                            ParamSpec.countMap("entity-tags", false, ParamType.ENTITY_SPEC),
                            ParamSpec.list("biomes", false, ParamType.BIOME),
                            ParamSpec.bool("own-island-only", false),
                            ParamSpec.bool("remove-blocks", false),
                            ParamSpec.bool("remove-entities", false)
                    ).build(),
            TriggerType.builder(PapiObjective.ID, "external")
                    .owner("aether").modes(TriggerType.MODE_STATEFUL)
                    .extra(
                            ParamSpec.of("placeholder", ParamType.PAPI_PLACEHOLDER, true),
                            ParamSpec.select("operator", false, List.of(">=", ">", "<=", "<", "==", "!=", "contains"), ">="),
                            ParamSpec.string("target", true)
                    ).build()
    );

    private ObjectiveValidator() {}

    public static List<AutoCloseable> ensureChannelsDeclared(Plugin host, TriggerBus bus) {
        var handles = new ArrayList<AutoCloseable>(BUILTIN_OBJECTIVE_TYPES.size());
        var registrar = bus.registrar(host);
        for (TriggerType type : BUILTIN_OBJECTIVE_TYPES) {
            if (!bus.isRegistered(type.idString())) {
                try {
                    handles.add(registrar.register(type));
                } catch (IllegalArgumentException alreadyRegistered) {
                }
            }
        }
        return handles;
    }

    /**
     * Validates a single objective specification and optionally records its compiled
     * {@link NearbyBlockScanner} into {@code scannersOut}.
     */
    public static void validate(
            String source,
            String path,
            ObjectiveSpec objective,
            Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors,
            @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    ) {
        String trigger = objective.triggerId();
        if (trigger.startsWith("interactive:")) {
            switch (trigger) {
                case InteractiveTriggerChannel.CHECKMARK -> {}
                case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                    Object rawItem = objective.params().get("item");
                    if (rawItem == null || !ItemMatcher.parseObject(rawItem).isValid()) {
                        errors.add(ValidationDiagnostic.error(source, path,
                                "interactive:submit_item requires a valid 'item' matcher, got: " + rawItem));
                    }
                    if (objective.target() < 1.0 || objective.target() != Math.rint(objective.target())
                            || objective.target() > Integer.MAX_VALUE) {
                        errors.add(ValidationDiagnostic.error(source, path,
                                "interactive:submit_item target must be a positive integer: " + objective.target()));
                    }
                }
                case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                    Object rawCurrency = objective.params().get("currency");
                    if (rawCurrency != null && rawCurrency.toString().isBlank()) {
                        errors.add(ValidationDiagnostic.error(source, path,
                                "interactive:submit_currency 'currency' must not be blank"));
                    }
                }
                case InteractiveTriggerChannel.SUBMIT_EXP -> {
                    if (objective.target() < 1.0 || objective.target() != Math.rint(objective.target())
                            || objective.target() > Integer.MAX_VALUE) {
                        errors.add(ValidationDiagnostic.error(source, path,
                                "interactive:submit_exp target must be a positive integer >= 1"));
                    }
                }
                case InteractiveTriggerChannel.NEARBY_SCAN -> {
                    try {
                        NearbyBlockScanner scanner = new NearbyBlockScanner(objective);
                        if (scannersOut != null) {
                            scannersOut.putIfAbsent(objective, scanner);
                        }
                    } catch (IllegalArgumentException invalid) {
                        errors.add(ValidationDiagnostic.error(source, path, invalid.getMessage()));
                    }
                }
                default -> errors.add(ValidationDiagnostic.error(source, path,
                        "Unsupported interactive trigger: " + trigger));
            }
            return;
        }

        if (SpatialRegionChannel.isSpatial(trigger)) {
            if (!registeredTrigger.test(trigger)) {
                errors.add(ValidationDiagnostic.error(source, path, "Unknown trigger channel: " + trigger));
                return;
            }
            try {
                SpatialRegionChannel.validateParams(trigger, objective.params());
            } catch (IllegalArgumentException invalid) {
                errors.add(ValidationDiagnostic.error(source, path, invalid.getMessage()));
            }
            return;
        }

        if (PapiObjective.ID.equals(trigger)) {
            if (!registeredTrigger.test(trigger)) {
                errors.add(ValidationDiagnostic.error(source, path, "Unknown trigger channel: " + trigger));
                return;
            }
            Object rawPlaceholder = objective.params().get("placeholder");
            if (!(rawPlaceholder instanceof String placeholder) || !placeholder.matches("%[^%]+%")) {
                errors.add(ValidationDiagnostic.error(source, path,
                        "builtin:papi requires a valid '%placeholder%' param, got: " + rawPlaceholder));
            }
            if (objective.mode() == ObjectiveMode.INCREMENTAL) {
                errors.add(ValidationDiagnostic.error(source, path,
                        "builtin:papi requires mode STATEFUL_BOOL or STATEFUL_VALUE"));
            }
            return;
        }

        if (!registeredTrigger.test(trigger)) {
            errors.add(ValidationDiagnostic.error(source, path, "Unknown trigger channel: " + trigger));
        }
    }

    public static boolean hasInteractive(List<ObjectiveSpec> objectives) {
        for (ObjectiveSpec spec : objectives) {
            if (InteractiveTriggerChannel.isInteractive(spec.triggerId())) return true;
        }
        return false;
    }

    public static boolean hasUnfinishedInteractive(List<ObjectiveSpec> objectives, List<Double> progress) {
        for (int i = 0; i < objectives.size(); i++) {
            ObjectiveSpec spec = objectives.get(i);
            if (!InteractiveTriggerChannel.isInteractive(spec.triggerId())) continue;
            double cur = i < progress.size() ? progress.get(i) : 0.0;
            if (cur < spec.target()) return true;
        }
        return false;
    }

    public static boolean hasConsumingObjective(List<ObjectiveSpec> objectives) {
        for (ObjectiveSpec obj : objectives) {
            switch (obj.triggerId()) {
                case InteractiveTriggerChannel.SUBMIT_ITEM,
                     InteractiveTriggerChannel.SUBMIT_CURRENCY,
                     InteractiveTriggerChannel.SUBMIT_EXP -> {
                    if (!Boolean.FALSE.equals(obj.params().get("consume"))) return true;
                }
                case InteractiveTriggerChannel.NEARBY_SCAN -> {
                    if (Boolean.TRUE.equals(obj.params().get("remove-blocks"))
                            || Boolean.TRUE.equals(obj.params().get("remove-entities"))) {
                        return true;
                    }
                }
                default -> {}
            }
        }
        return false;
    }
}
