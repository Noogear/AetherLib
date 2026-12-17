package com.aether.objective.type;

import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.trigger.builtin.SpatialRegionChannel;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Self-describing spatial region objective type family ({@link SpatialRegionChannel}).
 */
public final class SpatialObjectiveType implements ObjectiveType {

    public static final SpatialObjectiveType INSTANCE = new SpatialObjectiveType();

    private static final SchemaDescriptor SCHEMA = SchemaDescriptor.builder("spatial:region")
            .category("spatial").owner("aether")
            .fields(List.of(
                    FieldDescriptor.string("world", false),
                    FieldDescriptor.number("x", false, null, null, null),
                    FieldDescriptor.number("y", false, null, null, null),
                    FieldDescriptor.number("z", false, null, null, null),
                    FieldDescriptor.list("min", false, ParamKind.NUMBER),
                    FieldDescriptor.list("max", false, ParamKind.NUMBER),
                    FieldDescriptor.string("region", false),
                    FieldDescriptor.number("radius", false, null, 0.0, null)
            )).build();

    private SpatialObjectiveType() {}

    @Override public String id() { return "spatial:region"; }
    @Override public SchemaDescriptor schema() { return SCHEMA; }

    @Override
    public ObjectiveSpec parse(ObjectiveParseInput in) {
        double target = ObjectiveParseInput.decimal(in.fields(), "target", 1);
        return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
    }

    @Override
    public void validate(
            String source, String path, ObjectiveSpec objective, Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    ) {
        if (!registeredTrigger.test(objective.triggerId())) {
            errors.add(ValidationDiagnostic.error(source, path, "Unknown trigger channel: " + objective.triggerId()));
            return;
        }
        try {
            SpatialRegionChannel.validateParams(objective.triggerId(), objective.params());
        } catch (IllegalArgumentException invalid) {
            errors.add(ValidationDiagnostic.error(source, path, invalid.getMessage()));
        }
    }
}
