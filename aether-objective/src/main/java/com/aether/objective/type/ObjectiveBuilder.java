package com.aether.objective.type;

import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.RegistrationHandle;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.registry.TypeBuilder;
import com.aether.registry.TypeRegistry;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.meta.TriggerType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Open {@link TypeBuilder}-based registry of self-describing {@link ObjectiveType}s unifying
 * parsing, static validation, built-in trigger declarations, and JSON Schema generation.
 */
public final class ObjectiveBuilder extends TypeBuilder<ObjectiveParseInput, ObjectiveSpec> {

    private static final ObjectiveBuilder DEFAULTS = createDefaults();

    private static final Map<String, String> SPECIAL_JSON_PROPERTIES = Map.ofEntries(
            Map.entry("trigger", "{\"$ref\": \"#/$defs/id\"}"),
            Map.entry("target", "{\"type\": \"number\", \"exclusiveMinimum\": 0}"),
            Map.entry("amount", "{\"type\": \"number\", \"exclusiveMinimum\": 0}"),
            Map.entry("item", "{}"),
            Map.entry("items", "{}"),
            Map.entry("min", "{\"type\": \"array\", \"minItems\": 3, \"maxItems\": 3, \"items\": {\"type\": \"number\"}}"),
            Map.entry("max", "{\"type\": \"array\", \"minItems\": 3, \"maxItems\": 3, \"items\": {\"type\": \"number\"}}"),
            Map.entry("blocks", "{\"$ref\": \"#/$defs/stringListOrCountMap\"}"),
            Map.entry("material-tags", "{\"$ref\": \"#/$defs/stringListOrCountMap\"}"),
            Map.entry("fluid-tags", "{\"$ref\": \"#/$defs/stringListOrCountMap\"}"),
            Map.entry("entities", "{\"$ref\": \"#/$defs/stringListOrCountMap\"}"),
            Map.entry("entity-tags", "{\"$ref\": \"#/$defs/stringListOrCountMap\"}"),
            Map.entry("biomes", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("id", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("statistic", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("biome", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("cause", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("damage_type", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("enchants", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("enchantment", "{\"$ref\": \"#/$defs/stringOrList\"}"),
            Map.entry("condition", "{\"$ref\": \"#/$defs/condition\"}"),
            Map.entry("anti-abuse", """
                    {
                      "type": "object",
                      "properties": {
                        "ignore-game-modes": {"$ref": "#/$defs/stringOrList"},
                        "world-whitelist": {"$ref": "#/$defs/stringOrList"},
                        "ignore-silk-touch": {"type": "boolean"},
                        "pvp-victim-cooldown": {"type": "string"},
                        "world-blacklist": {"type": "array", "items": {"type": "string"}},
                        "ignore-placed-blocks": {"type": "boolean"},
                        "ignore-spawner": {"type": "boolean"}
                      }
                    }""")
    );

    private final TypeRegistry<ObjectiveType> objectiveTypes = new TypeRegistry<>();

    private ObjectiveBuilder() {}

    public static ObjectiveBuilder defaults() {
        return DEFAULTS;
    }

    public static ObjectiveBuilder createDefaults() {
        ObjectiveBuilder builder = new ObjectiveBuilder();
        InteractiveObjectiveTypes.registerAll(builder);
        builder.registerObjectiveType(PapiObjectiveType.INSTANCE);
        builder.registerObjectiveType(SpatialObjectiveType.INSTANCE);
        builder.registerObjectiveType(TriggerObjectiveType.INSTANCE);
        return builder;
    }

    public RegistrationHandle registerObjectiveType(ObjectiveType type) {
        Objects.requireNonNull(type, "type");
        RegistrationHandle h1 = objectiveTypes.register(type.id(), type, type.schema().owner(),
                TypeRegistry.DEFAULT_PRIORITY, type.schema().aliases());
        RegistrationHandle h2 = register(type::parse, type.schema(), type.id());
        return () -> {
            h2.close();
            h1.close();
        };
    }

    public @Nullable ObjectiveType resolveType(String triggerId) {
        if (triggerId == null || triggerId.isBlank()) return TriggerObjectiveType.INSTANCE;
        ObjectiveType direct = objectiveTypes.find(triggerId).orElse(null);
        if (direct != null) return direct;
        if (triggerId.startsWith("interactive:")) return null;
        if (SpatialRegionChannel.isSpatial(triggerId)) return SpatialObjectiveType.INSTANCE;
        return TriggerObjectiveType.INSTANCE;
    }

    public List<TriggerType> triggerTypes() {
        List<TriggerType> out = new ArrayList<>();
        for (ObjectiveType type : objectiveTypes.values()) {
            TriggerType tt = type.triggerType();
            if (tt != null) out.add(tt);
        }
        return List.copyOf(out);
    }

    public List<SchemaDescriptor> allSchemas() {
        List<SchemaDescriptor> out = new ArrayList<>();
        for (ObjectiveType type : objectiveTypes.values()) {
            out.add(type.schema());
        }
        return List.copyOf(out);
    }

    public void validate(
            String source, String path, ObjectiveSpec objective, Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    ) {
        ObjectiveType type = resolveType(objective.triggerId());
        if (type == null) {
            errors.add(ValidationDiagnostic.error(source, path,
                    "Unsupported interactive trigger: " + objective.triggerId()));
            return;
        }
        type.validate(source, path, objective, registeredTrigger, errors, scannersOut);
    }

    public boolean consumesResources(ObjectiveSpec objective) {
        ObjectiveType type = resolveType(objective.triggerId());
        return type != null && type.consumesResources(objective);
    }

    /** Generates a Draft 2020-12 JSON Schema object for an objective directly from registered {@link ObjectiveType} descriptors. */
    public String toJsonSchema() {
        Map<String, String> properties = new LinkedHashMap<>();
        for (ObjectiveType type : objectiveTypes.values()) {
            for (FieldDescriptor field : type.schema().fields()) {
                properties.putIfAbsent(field.key(), fieldToJsonSchema(field));
            }
        }
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n  \"type\": \"object\",\n  \"required\": [\"trigger\"],\n  \"properties\": {\n");
        int i = 0;
        for (var entry : properties.entrySet()) {
            if (i++ > 0) sb.append(",\n");
            sb.append("    \"").append(entry.getKey()).append("\": ").append(entry.getValue());
        }
        sb.append("\n  }\n}");
        return sb.toString();
    }

    private static String fieldToJsonSchema(FieldDescriptor field) {
        String special = SPECIAL_JSON_PROPERTIES.get(field.key());
        if (special != null) return special;
        if (!field.options().isEmpty()) {
            StringBuilder enumJson = new StringBuilder("{\"enum\": [");
            for (int i = 0; i < field.options().size(); i++) {
                if (i > 0) enumJson.append(", ");
                enumJson.append('"').append(field.options().get(i)).append('"');
            }
            return enumJson.append("]}").toString();
        }
        ParamKind kind = field.kind();
        if (kind == ParamKind.BOOLEAN) return "{\"type\": \"boolean\"}";
        if (kind == ParamKind.INTEGER) return "{\"type\": \"integer\"}";
        if (kind == ParamKind.NUMBER) {
            return (field.min() != null && field.min() >= 0.0)
                    ? "{\"type\": \"number\", \"exclusiveMinimum\": 0}"
                    : "{\"type\": \"number\"}";
        }
        return "{\"type\": \"string\"}";
    }
}
