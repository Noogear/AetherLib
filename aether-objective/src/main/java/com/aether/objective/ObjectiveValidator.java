package com.aether.objective;

import com.aether.item.ItemMatcher;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.bus.TriggerBus;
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
    private static final List<String> BUILTIN_OBJECTIVE_CHANNELS = List.of(
            InteractiveTriggerChannel.CHECKMARK,
            InteractiveTriggerChannel.SUBMIT_ITEM,
            InteractiveTriggerChannel.SUBMIT_EXP,
            InteractiveTriggerChannel.SUBMIT_CURRENCY,
            InteractiveTriggerChannel.NEARBY_SCAN,
            PapiObjective.ID
    );

    private ObjectiveValidator() {}

    /** Idempotently declares all interactive and PAPI objective channels on {@code bus}. */
    public static List<AutoCloseable> ensureChannelsDeclared(Plugin host, TriggerBus bus) {
        var handles = new ArrayList<AutoCloseable>(BUILTIN_OBJECTIVE_CHANNELS.size());
        var registrar = bus.registrar(host);
        for (String id : BUILTIN_OBJECTIVE_CHANNELS) {
            if (!bus.isRegistered(id)) {
                try {
                    handles.add(registrar.declare(id));
                } catch (IllegalArgumentException alreadyRegistered) {
                    // Concurrent registration race: channel is now registered.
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
