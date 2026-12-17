package com.aether.dialog.element;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogTemplate;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.registry.RegistrationHandle;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.registry.TypeBuilder;
import com.aether.registry.TypeRegistry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Open {@link TypeBuilder}-driven registry of dialog body/input element types and structural
 * {@link SchemaDescriptor}s, replacing the old hardcoded {@code DialogSchemaRegistry} table.
 */
public final class DialogElementTypes {

    public record BodyInput(ConfigSection node, Function<ConfigSection, Gate> gateFn) {}
    public record InputParseInput(Field field, ConfigSection node) {}

    private static final TypeRegistry<SchemaDescriptor> GLOBAL_EXTRA_SCHEMAS = new TypeRegistry<>();

    private final TypeBuilder<BodyInput, Body> bodyBuilder = new TypeBuilder<>();
    private final TypeBuilder<InputParseInput, Input> inputBuilder = new TypeBuilder<>();
    private final TypeRegistry<SchemaDescriptor> structuralSchemas = new TypeRegistry<>();

    private DialogElementTypes() {
        DialogBodyElements.registerAll(bodyBuilder);
        DialogInputElements.registerAll(inputBuilder);
        registerStructuralSchemas();
    }

    public static DialogElementTypes defaults() {
        return new DialogElementTypes();
    }

    public TypeBuilder<BodyInput, Body> bodyBuilder() { return bodyBuilder; }
    public TypeBuilder<InputParseInput, Input> inputBuilder() { return inputBuilder; }

    public RegistrationHandle registerSchema(SchemaDescriptor descriptor) {
        return structuralSchemas.register(descriptor.id(), descriptor, descriptor.owner(), TypeRegistry.DEFAULT_PRIORITY, List.of());
    }

    public static RegistrationHandle registerGlobalSchema(SchemaDescriptor descriptor) {
        return GLOBAL_EXTRA_SCHEMAS.register(descriptor.id(), descriptor, descriptor.owner(), TypeRegistry.DEFAULT_PRIORITY, List.of());
    }

    public Map<String, SchemaDescriptor> allSchemas() {
        Map<String, SchemaDescriptor> map = new LinkedHashMap<>();
        for (SchemaDescriptor d : structuralSchemas.values()) map.put(d.id(), d);
        for (SchemaDescriptor d : bodyBuilder.schemas()) map.put(d.id(), d);
        for (SchemaDescriptor d : inputBuilder.schemas()) map.put(d.id(), d);
        for (SchemaDescriptor d : GLOBAL_EXTRA_SCHEMAS.values()) map.put(d.id(), d);
        return Collections.unmodifiableMap(map);
    }

    /** Exports all registered dialog element schemas as Studio-compatible {@code node -> [field...]} map. */
    public Map<String, List<Map<String, Object>>> toSchemaMap() {
        Map<String, SchemaDescriptor> all = allSchemas();
        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        all.keySet().stream().sorted().forEach(key -> {
            SchemaDescriptor desc = all.get(key);
            out.put(key, desc.fields().stream().map(FieldDescriptor::toMap).toList());
        });
        return Collections.unmodifiableMap(out);
    }

    private void registerStructuralSchemas() {
        registerSchema(nodeSchema("dialog", "root", List.of(
                FieldDescriptor.string("title", true),
                FieldDescriptor.string("external-title", false),
                FieldDescriptor.choice("type", false, List.of("auto", "notice", "confirmation", "multi-action", "dialog-list", "server-links"), "auto"),
                FieldDescriptor.string("permission", false),
                FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("options", ParamKind.MAP, false),
                FieldDescriptor.of("pages", ParamKind.MAP, false),
                FieldDescriptor.of("body", ParamKind.MAP, false),
                FieldDescriptor.of("inputs", ParamKind.MAP, false),
                FieldDescriptor.of("buttons", ParamKind.MAP, false),
                FieldDescriptor.of("yes", ParamKind.MAP, false),
                FieldDescriptor.of("no", ParamKind.MAP, false),
                FieldDescriptor.of("action", ParamKind.MAP, false),
                FieldDescriptor.of("exit", ParamKind.MAP, false),
                FieldDescriptor.list("dialogs", false, ParamKind.REF),
                FieldDescriptor.of("events", ParamKind.MAP, false),
                FieldDescriptor.of("extra", ParamKind.MAP, false)
        )));
        registerSchema(nodeSchema("options", "root", List.of(
                FieldDescriptor.bool("can-close-with-escape", false, true),
                FieldDescriptor.bool("pause", false, false),
                FieldDescriptor.choice("after-action", false, List.of("seamless", "close", "none", "wait-for-response"), "seamless"),
                FieldDescriptor.integer("columns", false, 2, 1.0, null),
                FieldDescriptor.integer("button-width", false, 150, 1.0, 1024.0),
                FieldDescriptor.of("lifetime", ParamKind.DURATION, false),
                FieldDescriptor.integer("min-click-delay", false, 150, 0.0, null),
                FieldDescriptor.bool("back-on-close", false, false),
                FieldDescriptor.bool("atomic", false, false),
                FieldDescriptor.string("default-page", false),
                FieldDescriptor.ref("fallback-dialog", false, "dialog"),
                FieldDescriptor.ref("fallback-menu", false, "menu"),
                FieldDescriptor.choice("redraw-policy", false, List.of("skip-when-has-text-input", "force"), "skip-when-has-text-input"),
                FieldDescriptor.string("error-format", false),
                FieldDescriptor.of("quick-action", ParamKind.MAP, false)
        )));
        registerSchema(nodeSchema("quick-action", "root", List.of(
                FieldDescriptor.choice("mode", false, List.of("disabled", "bootstrap", "launcher"), "disabled"),
                FieldDescriptor.choice("tag", false, List.of("quick-actions", "pause-screen-additions"), "quick-actions"),
                FieldDescriptor.string("launcher-label", false)
        )));
        registerSchema(nodeSchema("button", "button", List.of(
                FieldDescriptor.string("permission", false),
                FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false),
                FieldDescriptor.string("label", false),
                FieldDescriptor.string("tooltip", false),
                FieldDescriptor.integer("width", false, 150, 1.0, 1024.0),
                FieldDescriptor.bool("validate", false, true),
                FieldDescriptor.bool("cancel", false, false),
                FieldDescriptor.ref("source", false, "dialog_data_source"),
                FieldDescriptor.integer("per-page", false, null, 1.0, null),
                FieldDescriptor.of("actions", ParamKind.EXPRESSION, false),
                FieldDescriptor.list("variants", false, ParamKind.MAP)
        )));
    }

    static SchemaDescriptor nodeSchema(String id, String category, List<FieldDescriptor> fields) {
        return SchemaDescriptor.builder(id).category(category).owner("aether-dialog").fields(fields).build();
    }

    public static <T> List<Variant<T>> variants(
            ConfigSection node,
            Function<ConfigSection, Gate> gateFn,
            Function<ConfigSection, T> parse
    ) {
        List<Variant<T>> result = new ArrayList<>();
        for (var variant : node.getSectionList("variants")) {
            Map<String, ConfigNode.MapEntry> merged = new LinkedHashMap<>(node.node().entries());
            merged.keySet().removeAll(Set.of("condition", "visible-if", "permission", "variants"));
            merged.putAll(variant.node().entries());
            var inherited = ConfigSection.ofNode(node.source(), variant.basePath(),
                    new ConfigNode.MapNode(merged, variant.span(), variant.node().comments()), node.diagnostics(), node.codecs());
            result.add(new Variant<>(gateFn.apply(variant), parse.apply(inherited)));
        }
        return List.copyOf(result);
    }

    public static Source source(ConfigSection node) {
        if (!node.has("source")) return null;
        return new Source(required(node, "source"), bounded(node, "per-page", Integer.MAX_VALUE, 1, Integer.MAX_VALUE));
    }

    public static int bounded(ConfigSection node, String key, int fallback, int min, int max) {
        String raw = node.getString(key, null);
        int value = raw == null ? fallback : Integer.parseInt(raw);
        require(value >= min && value <= max, node.fullPath(key) + " must be in [" + min + ", " + max + "]");
        return value;
    }

    public static <E extends Enum<E>> E mode(ConfigSection node, String key, E fallback) {
        return parseMode(fallback.getDeclaringClass(), node.getString(key, fallback.name()));
    }

    public static <E extends Enum<E>> E parseMode(Class<E> type, String raw) {
        return Enum.valueOf(type, raw.replace('-', '_').toUpperCase(Locale.ROOT));
    }

    public static ConfigSection section(ConfigSection parent, String key) {
        require(!parent.has(key) || parent.isSection(key), parent.fullPath(key) + " must be a mapping");
        return parent.section(key);
    }

    public static DialogTemplate template(ConfigSection node, String key, String fallback) {
        var value = node.node().child(key);
        return value != null ? new DialogTemplate(text(value)) : fallback == null ? null : new DialogTemplate(fallback);
    }

    public static String text(ConfigNode value) {
        if (value instanceof ConfigNode.ListNode list) {
            return String.join("\n", list.elements().stream().map(DialogElementTypes::text).toList());
        }
        require(value instanceof ConfigNode.ScalarNode, "Expected text at " + value.span());
        return String.valueOf(value.rawValue());
    }

    public static String required(ConfigSection node, String key) {
        String value = node.getNonBlankString(key);
        require(value != null, "Missing " + node.fullPath(key));
        return value;
    }

    public static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
