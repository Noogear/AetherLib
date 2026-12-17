package com.aether.objective;

import com.aether.objective.type.ObjectiveBuilder;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Facade delegating objective trigger declaration, validation, and resource-consumption checks
 * to the open {@link ObjectiveBuilder}.
 */
public final class ObjectiveValidator {

    private ObjectiveValidator() {}

    public static List<AutoCloseable> ensureChannelsDeclared(Plugin host, TriggerBus bus) {
        List<TriggerType> types = ObjectiveBuilder.defaults().triggerTypes();
        var handles = new ArrayList<AutoCloseable>(types.size());
        var registrar = bus.registrar(host);
        for (TriggerType type : types) {
            if (!bus.isRegistered(type.idString())) {
                try {
                    handles.add(registrar.register(type));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return handles;
    }

    public static void validate(
            String source,
            String path,
            ObjectiveSpec objective,
            Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors,
            @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    ) {
        ObjectiveBuilder.defaults().validate(source, path, objective, registeredTrigger, errors, scannersOut);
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
        ObjectiveBuilder builder = ObjectiveBuilder.defaults();
        for (ObjectiveSpec obj : objectives) {
            if (builder.consumesResources(obj)) return true;
        }
        return false;
    }
}
