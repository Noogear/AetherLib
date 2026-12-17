package com.aether.objective.type;

import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Default fallback objective type for any registered {@code TriggerBus} channel.
 */
public final class TriggerObjectiveType implements ObjectiveType {

    public static final TriggerObjectiveType INSTANCE = new TriggerObjectiveType();

    private static final SchemaDescriptor SCHEMA = SchemaDescriptor.builder("trigger:generic")
            .category("trigger").owner("aether")
            .fields(List.of(
                    FieldDescriptor.ref("trigger", true, "trigger_id"),
                    FieldDescriptor.number("target", false, 1.0, 0.0, null),
                    FieldDescriptor.of("items", ParamKind.ITEM_SPEC, false),
                    FieldDescriptor.list("id", false, ParamKind.STRING),
                    FieldDescriptor.list("statistic", false, ParamKind.STRING),
                    FieldDescriptor.list("biome", false, ParamKind.STRING),
                    FieldDescriptor.list("cause", false, ParamKind.STRING),
                    FieldDescriptor.list("damage_type", false, ParamKind.STRING),
                    FieldDescriptor.list("enchants", false, ParamKind.STRING),
                    FieldDescriptor.list("enchantment", false, ParamKind.STRING),
                    FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                    FieldDescriptor.choice("mode", false, List.of("INCREMENTAL", "STATEFUL_BOOL", "STATEFUL_VALUE"), "INCREMENTAL"),
                    FieldDescriptor.string("value-var", false),
                    FieldDescriptor.of("anti-abuse", ParamKind.MAP, false)
            )).build();

    private TriggerObjectiveType() {}

    @Override public String id() { return "trigger:generic"; }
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
        }
    }
}
