package com.aether.objective.type;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.ItemMatcher;
import com.aether.objective.InteractiveTriggerChannel;
import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.trigger.meta.TriggerType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Builtin interactive objective types ({@code checkmark}, {@code submit_item}, {@code submit_exp},
 * {@code submit_currency}, {@code nearby_scan}), each owning its {@link TriggerType}, parse rules,
 * static validator, and {@link SchemaDescriptor}.
 */
public final class InteractiveObjectiveTypes {

    private InteractiveObjectiveTypes() {}

    public static void registerAll(ObjectiveBuilder builder) {
        builder.registerObjectiveType(checkmark());
        builder.registerObjectiveType(submitItem());
        builder.registerObjectiveType(submitExp());
        builder.registerObjectiveType(submitCurrency());
        builder.registerObjectiveType(nearbyScan());
    }

    private static ObjectiveType checkmark() {
        TriggerType trigger = TriggerType.builder(InteractiveTriggerChannel.CHECKMARK, "interactive")
                .owner("aether").modes(TriggerType.MODE_INCREMENTAL).build();
        SchemaDescriptor schema = SchemaDescriptor.builder(InteractiveTriggerChannel.CHECKMARK)
                .category("interactive").owner("aether").build();
        return new ObjectiveType() {
            @Override public String id() { return InteractiveTriggerChannel.CHECKMARK; }
            @Override public TriggerType triggerType() { return trigger; }
            @Override public SchemaDescriptor schema() { return schema; }
            @Override public ObjectiveSpec parse(ObjectiveParseInput in) {
                double target = ObjectiveParseInput.decimal(in.fields(), "target", 1);
                return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
            }
            @Override public void validate(String source, String path, ObjectiveSpec obj, Predicate<String> reg,
                                           List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut) {}
        };
    }

    private static ObjectiveType submitItem() {
        TriggerType trigger = TriggerType.builder(InteractiveTriggerChannel.SUBMIT_ITEM, "interactive")
                .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                .extra(
                        ParamSpec.of("item", ParamType.ITEM_SPEC, true),
                        ParamSpec.integer("amount", true, 16, 1.0, 1000000.0),
                        ParamSpec.bool("consume", true)
                )
                .facts(Map.of("item", "string")).build();
        SchemaDescriptor schema = SchemaDescriptor.builder(InteractiveTriggerChannel.SUBMIT_ITEM)
                .category("interactive").owner("aether")
                .fields(List.of(
                        FieldDescriptor.of("item", ParamKind.ITEM_SPEC, true),
                        FieldDescriptor.number("amount", true, 16.0, 1.0, 1000000.0),
                        FieldDescriptor.bool("consume", false, true)
                )).build();
        return new ObjectiveType() {
            @Override public String id() { return InteractiveTriggerChannel.SUBMIT_ITEM; }
            @Override public TriggerType triggerType() { return trigger; }
            @Override public SchemaDescriptor schema() { return schema; }
            @Override public boolean consumesResources(ObjectiveSpec obj) {
                return !Boolean.FALSE.equals(obj.params().get("consume"));
            }
            @Override public ObjectiveSpec parse(ObjectiveParseInput in) {
                Object rawItem = in.params().get("item");
                String item = rawItem == null ? "" : rawItem.toString();
                double target = ObjectiveParseInput.decimal(in.params(), "amount",
                        ObjectiveParseInput.decimal(in.fields(), "target", 1));
                if (item.isBlank() || target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Invalid item submission");
                }
                if (in.params().containsKey("consume")) ObjectiveParseInput.bool(in.params(), "consume", true);
                return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
            }
            @Override public void validate(String source, String path, ObjectiveSpec obj, Predicate<String> reg,
                                           List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut) {
                Object rawItem = obj.params().get("item");
                if (rawItem == null || !ItemMatcher.parseObject(rawItem).isValid()) {
                    errors.add(ValidationDiagnostic.error(source, path,
                            "interactive:submit_item requires a valid 'item' matcher, got: " + rawItem));
                }
                if (obj.target() < 1.0 || obj.target() != Math.rint(obj.target()) || obj.target() > Integer.MAX_VALUE) {
                    errors.add(ValidationDiagnostic.error(source, path,
                            "interactive:submit_item target must be a positive integer: " + obj.target()));
                }
            }
        };
    }

    private static ObjectiveType submitExp() {
        TriggerType trigger = TriggerType.builder(InteractiveTriggerChannel.SUBMIT_EXP, "interactive")
                .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                .extra(
                        ParamSpec.integer("amount", true, 10, 1.0, 1000000.0),
                        ParamSpec.select("unit", false, List.of("POINTS", "LEVELS"), "POINTS"),
                        ParamSpec.bool("consume", true)
                ).build();
        SchemaDescriptor schema = SchemaDescriptor.builder(InteractiveTriggerChannel.SUBMIT_EXP)
                .category("interactive").owner("aether")
                .fields(List.of(
                        FieldDescriptor.number("amount", true, 10.0, 1.0, 1000000.0),
                        FieldDescriptor.choice("unit", false, List.of("POINTS", "LEVELS", "points", "levels"), "POINTS"),
                        FieldDescriptor.bool("consume", false, true)
                )).build();
        return new ObjectiveType() {
            @Override public String id() { return InteractiveTriggerChannel.SUBMIT_EXP; }
            @Override public TriggerType triggerType() { return trigger; }
            @Override public SchemaDescriptor schema() { return schema; }
            @Override public boolean consumesResources(ObjectiveSpec obj) {
                return !Boolean.FALSE.equals(obj.params().get("consume"));
            }
            @Override public ObjectiveSpec parse(ObjectiveParseInput in) {
                double target = ObjectiveParseInput.decimal(in.params(), "amount",
                        ObjectiveParseInput.decimal(in.fields(), "target", 1));
                if (target <= 0 || target != Math.rint(target) || target > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Invalid experience submission");
                }
                return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
            }
            @Override public void validate(String source, String path, ObjectiveSpec obj, Predicate<String> reg,
                                           List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut) {
                if (obj.target() < 1.0 || obj.target() != Math.rint(obj.target()) || obj.target() > Integer.MAX_VALUE) {
                    errors.add(ValidationDiagnostic.error(source, path,
                            "interactive:submit_exp target must be a positive integer >= 1"));
                }
            }
        };
    }

    private static ObjectiveType submitCurrency() {
        TriggerType trigger = TriggerType.builder(InteractiveTriggerChannel.SUBMIT_CURRENCY, "interactive")
                .owner("aether").modes(TriggerType.MODE_INCREMENTAL)
                .extra(
                        ParamSpec.decimal("amount", true, 100.0, 0.01, null),
                        ParamSpec.of("currency", ParamType.CURRENCY, false),
                        ParamSpec.bool("consume", true)
                )
                .facts(Map.of("currency", "string")).build();
        SchemaDescriptor schema = SchemaDescriptor.builder(InteractiveTriggerChannel.SUBMIT_CURRENCY)
                .category("interactive").owner("aether")
                .fields(List.of(
                        FieldDescriptor.number("amount", true, 100.0, 0.01, null),
                        FieldDescriptor.string("currency", false),
                        FieldDescriptor.bool("consume", false, true)
                )).build();
        return new ObjectiveType() {
            @Override public String id() { return InteractiveTriggerChannel.SUBMIT_CURRENCY; }
            @Override public TriggerType triggerType() { return trigger; }
            @Override public SchemaDescriptor schema() { return schema; }
            @Override public boolean consumesResources(ObjectiveSpec obj) {
                return !Boolean.FALSE.equals(obj.params().get("consume"));
            }
            @Override public ObjectiveSpec parse(ObjectiveParseInput in) {
                double target = ObjectiveParseInput.decimal(in.params(), "amount",
                        ObjectiveParseInput.decimal(in.fields(), "target", 1));
                if (!Double.isFinite(target) || target <= 0) {
                    throw new IllegalArgumentException("Invalid currency submission");
                }
                if (in.params().containsKey("consume")) ObjectiveParseInput.bool(in.params(), "consume", true);
                return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
            }
            @Override public void validate(String source, String path, ObjectiveSpec obj, Predicate<String> reg,
                                           List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut) {
                Object rawCurrency = obj.params().get("currency");
                if (rawCurrency != null && rawCurrency.toString().isBlank()) {
                    errors.add(ValidationDiagnostic.error(source, path,
                            "interactive:submit_currency 'currency' must not be blank"));
                }
            }
        };
    }

    private static ObjectiveType nearbyScan() {
        TriggerType trigger = TriggerType.builder(InteractiveTriggerChannel.NEARBY_SCAN, "interactive")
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
                ).build();
        SchemaDescriptor schema = SchemaDescriptor.builder(InteractiveTriggerChannel.NEARBY_SCAN)
                .category("interactive").owner("aether")
                .fields(List.of(
                        FieldDescriptor.number("radius", false, 8.0, 1.0, 16.0),
                        FieldDescriptor.of("blocks", ParamKind.MAP, false),
                        FieldDescriptor.of("material-tags", ParamKind.MAP, false),
                        FieldDescriptor.of("fluid-tags", ParamKind.MAP, false),
                        FieldDescriptor.of("entities", ParamKind.MAP, false),
                        FieldDescriptor.of("entity-tags", ParamKind.MAP, false),
                        FieldDescriptor.list("biomes", false, ParamKind.STRING),
                        FieldDescriptor.bool("own-island-only", false, false),
                        FieldDescriptor.bool("remove-blocks", false, false),
                        FieldDescriptor.bool("remove-entities", false, false)
                )).build();
        return new ObjectiveType() {
            @Override public String id() { return InteractiveTriggerChannel.NEARBY_SCAN; }
            @Override public TriggerType triggerType() { return trigger; }
            @Override public SchemaDescriptor schema() { return schema; }
            @Override public boolean skipBaseFieldFilters() { return true; }
            @Override public boolean consumesResources(ObjectiveSpec obj) {
                return Boolean.TRUE.equals(obj.params().get("remove-blocks"))
                        || Boolean.TRUE.equals(obj.params().get("remove-entities"));
            }
            @Override public ObjectiveSpec parse(ObjectiveParseInput in) {
                double target = ObjectiveParseInput.decimal(in.fields(), "target", 1);
                return new ObjectiveSpec(in.triggerId(), in.baseFilter(), target, in.mode(), in.params(), in.policy());
            }
            @Override public void validate(String source, String path, ObjectiveSpec obj, Predicate<String> reg,
                                           List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut) {
                try {
                    NearbyBlockScanner scanner = new NearbyBlockScanner(obj);
                    if (scannersOut != null) scannersOut.putIfAbsent(obj, scanner);
                } catch (IllegalArgumentException invalid) {
                    errors.add(ValidationDiagnostic.error(source, path, invalid.getMessage()));
                }
            }
        };
    }
}
