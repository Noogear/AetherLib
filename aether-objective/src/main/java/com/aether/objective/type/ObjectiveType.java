package com.aether.objective.type;

import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.SchemaDescriptor;
import com.aether.trigger.meta.TriggerType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Self-describing objective type contract combining YAML parsing, static validation,
 * optional {@link TriggerType} declaration, resource-consumption check, and {@link SchemaDescriptor}.
 */
public interface ObjectiveType extends SchemaDescriptor.Described {

    String id();

    default @Nullable TriggerType triggerType() {
        return null;
    }

    default boolean skipBaseFieldFilters() {
        return false;
    }

    default ObjectiveMode defaultMode() {
        return ObjectiveMode.INCREMENTAL;
    }

    ObjectiveSpec parse(ObjectiveParseInput input);

    void validate(
            String source,
            String path,
            ObjectiveSpec objective,
            Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors,
            @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    );

    default boolean consumesResources(ObjectiveSpec objective) {
        return false;
    }
}
