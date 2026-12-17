package com.aether.dialog.element;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogTemplate;
import com.aether.dialog.WireKeyNormalizer;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.registry.TypeBuilder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

import static com.aether.dialog.element.DialogElementTypes.*;

/**
 * Builtin self-describing dialog input element types ({@code text}, {@code number-field},
 * {@code confirm-text}, {@code boolean}, {@code number-range}, {@code single-option}, {@code multi-option}).
 */
public final class DialogInputElements {

    private static final int MAX_WIRE_LENGTH = 32767;

    private DialogInputElements() {}

    public static void registerAll(TypeBuilder<InputParseInput, Input> builder) {
        builder.register(in -> textInput("text", in.field(), in.node()), textSchema(), "text");
        builder.register(in -> textInput("number-field", in.field(), in.node()), numberFieldSchema(), "number-field");
        builder.register(in -> textInput("confirm-text", in.field(), in.node()), confirmTextSchema(), "confirm-text");
        builder.register(DialogInputElements::toggleInput, booleanSchema(), "boolean", "toggle");
        builder.register(DialogInputElements::sliderInput, sliderSchema(), "number-range", "slider");
        builder.register(DialogInputElements::selectInput, selectSchema(), "single-option", "select");
        builder.register(DialogInputElements::multiOptionInput, multiOptionSchema(), "multi-option");
    }

    private static TextInput textInput(String type, Field field, ConfigSection node) {
        boolean number = "number-field".equals(type);
        int defaultLength = number ? 24 : 128;
        var configuredLength = template(node, "max-length", null);
        boolean dynamicLength = configuredLength != null && !configuredLength.playerIndependent();
        int maxLength = dynamicLength ? defaultLength : bounded(node, "max-length", defaultLength, 1, MAX_WIRE_LENGTH);
        var multiline = section(node, "multiline");
        String pattern = node.getString("pattern", null);
        var min = number ? template(node, "min", null) : null;
        var max = number ? template(node, "max", null) : null;
        var scale = template(node, "scale", "2");
        if (scale.playerIndependent()) bounded(node, "scale", 2, 0, 6);
        String scaleInput = node.getString("scale-input", null);
        if (scaleInput != null) scaleInput = WireKeyNormalizer.normalize(scaleInput);
        ordered(min, max, false);
        return new TextInput(field, template(node, "initial", ""), maxLength, dynamicLength ? configuredLength : null,
                multiline.has("max-lines") ? bounded(multiline, "max-lines", 1, 1, Integer.MAX_VALUE) : null,
                multiline.has("height") ? bounded(multiline, "height", 1, 1, 512) : null,
                node.getBoolean("trim", number), node.getBoolean("required", number),
                bounded(node, "min-length", 0, 0, dynamicLength ? MAX_WIRE_LENGTH : maxLength),
                pattern == null ? null : Pattern.compile(pattern),
                number ? mode(node, "format", NumberFormat.INTEGER) : null,
                scale, scaleInput, bounded(node, "decimals", 10, 0, 10), min, max,
                template(node, "available", null),
                "confirm-text".equals(type) ? new DialogTemplate(required(node, "expected")) : null,
                node.getBoolean("ignore-case", false));
    }

    private static Toggle toggleInput(InputParseInput in) {
        ConfigSection node = in.node();
        return new Toggle(in.field(), template(node, "initial", "false"),
                node.getString("on-true", "true"), node.getString("on-false", "false"));
    }

    private static Slider sliderInput(InputParseInput in) {
        ConfigSection node = in.node();
        var min = template(node, "min", node.getString("start", "0"));
        var max = template(node, "max", node.getString("end", "100"));
        var step = template(node, "step", null);
        var initial = template(node, "initial", null);
        ordered(min, max, true);
        if (step != null && step.playerIndependent()) require(finite(step.raw()) > 0, "Slider step must be positive");
        if (initial != null && initial.playerIndependent()) {
            float value = finite(initial.raw());
            require(!min.playerIndependent() || value >= finite(min.raw()), "Slider initial is below min");
            require(!max.playerIndependent() || value <= finite(max.raw()), "Slider initial is above max");
        }
        return new Slider(in.field(), min, max, step, initial, node.getString("label-format", "options.generic_value"));
    }

    private static Select selectInput(InputParseInput in) {
        ConfigSection node = in.node();
        var options = options(node);
        var source = source(node);
        require(source != null || !options.isEmpty(), "Single option input requires nonempty options or a source");
        require(options.stream().filter(Option::initial).count() <= 1, "Single option input allows one initial option");
        String empty = node.getString("empty-policy", "hide");
        require(empty.equals("hide") || empty.equals("error"), "Invalid empty-policy " + empty);
        return new Select(in.field(), options, source, template(node, "initial", null), empty.equals("error"));
    }

    private static MultiOption multiOptionInput(InputParseInput in) {
        ConfigSection node = in.node();
        var options = options(node);
        var source = source(node);
        require(source != null || !options.isEmpty(), "Multi option input requires nonempty options or a source");
        int min = bounded(node, "min-selected", 0, 0, Integer.MAX_VALUE);
        return new MultiOption(in.field(), options, source, min,
                bounded(node, "max-selected", Integer.MAX_VALUE, min, Integer.MAX_VALUE),
                node.getString("separator", ", "));
    }

    private static List<Option> options(ConfigSection node) {
        var raw = node.node().child("options");
        if (raw == null) return List.of();
        List<Option> out = new ArrayList<>();
        if (raw instanceof ConfigNode.MapNode mapping) {
            var sec = node.section("options");
            for (var entry : mapping.entries().values()) {
                if (entry.value() instanceof ConfigNode.MapNode) {
                    var opt = sec.exactSection(entry.key());
                    out.add(new Option(entry.key(), template(opt, "label", entry.key()), opt.getBoolean("initial", false)));
                } else {
                    out.add(new Option(entry.key(), new DialogTemplate(text(entry.value())), false));
                }
            }
        } else if (raw instanceof ConfigNode.ListNode list) {
            for (var value : list.elements()) {
                if (value instanceof ConfigNode.MapNode mapping) {
                    var opt = ConfigSection.ofNode(node.source(), node.fullPath("options"), mapping, node.diagnostics(), node.codecs());
                    String id = required(opt, "id");
                    out.add(new Option(id, template(opt, "label", id), opt.getBoolean("initial", false)));
                } else {
                    String id = text(value);
                    out.add(new Option(id, new DialogTemplate(id), false));
                }
            }
        } else throw new IllegalArgumentException("options must be a mapping or a list");
        var ids = new HashSet<String>();
        for (var opt : out) require(!opt.id().isBlank() && ids.add(opt.id()), "Duplicate or empty option ID " + opt.id());
        return List.copyOf(out);
    }

    private static float finite(String raw) {
        float result = Float.parseFloat(raw);
        require(Float.isFinite(result), "Expected a finite number");
        return result;
    }

    private static void ordered(DialogTemplate min, DialogTemplate max, boolean slider) {
        if (slider) {
            if (min.playerIndependent()) finite(min.raw());
            if (max.playerIndependent()) finite(max.raw());
        }
        if (min != null && max != null && min.playerIndependent() && max.playerIndependent()) {
            boolean valid = slider ? finite(min.raw()) < finite(max.raw())
                    : parseSafeDecimal(min.raw()).compareTo(parseSafeDecimal(max.raw())) <= 0;
            require(valid, "Invalid numeric min and max");
        }
    }

    private static BigDecimal parseSafeDecimal(String raw) {
        String trimmed = raw == null ? "" : raw.strip();
        if (trimmed.isEmpty() || trimmed.length() > 64) throw new IllegalArgumentException("Invalid decimal " + raw);
        BigDecimal d = new BigDecimal(trimmed);
        if (Math.abs(d.scale()) > 100) throw new IllegalArgumentException("Decimal scale out of range " + raw);
        return d;
    }

    private static List<FieldDescriptor> commonInputFields(boolean withWidth) {
        List<FieldDescriptor> list = new ArrayList<>();
        list.add(FieldDescriptor.string("permission", false));
        list.add(FieldDescriptor.of("condition", ParamKind.EXPRESSION, false));
        list.add(FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false));
        list.add(FieldDescriptor.string("label", false));
        if (withWidth) {
            list.add(FieldDescriptor.integer("width", false, 200, 1.0, 1024.0));
            list.add(FieldDescriptor.bool("label-visible", false, true));
        }
        list.add(FieldDescriptor.string("error", false));
        return list;
    }

    private static SchemaDescriptor textSchema() {
        var f = commonInputFields(true);
        f.add(FieldDescriptor.string("type", false, "text"));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.integer("max-length", false, 128, 1.0, 32767.0));
        f.add(FieldDescriptor.integer("min-length", false, 0, 0.0, null));
        f.add(FieldDescriptor.bool("trim", false, false));
        f.add(FieldDescriptor.bool("required", false, false));
        f.add(FieldDescriptor.string("pattern", false));
        f.add(FieldDescriptor.of("multiline", ParamKind.MAP, false));
        return nodeSchema("input.text", "input", f);
    }

    private static SchemaDescriptor numberFieldSchema() {
        var f = commonInputFields(true);
        f.add(FieldDescriptor.string("type", true, "number-field"));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.choice("format", false, List.of("integer", "decimal", "money"), "integer"));
        f.add(FieldDescriptor.string("scale", false));
        f.add(FieldDescriptor.string("scale-input", false));
        f.add(FieldDescriptor.integer("decimals", false, 10, 0.0, 10.0));
        f.add(FieldDescriptor.string("min", false));
        f.add(FieldDescriptor.string("max", false));
        f.add(FieldDescriptor.string("available", false));
        return nodeSchema("input.number-field", "input", f);
    }

    private static SchemaDescriptor confirmTextSchema() {
        var f = commonInputFields(true);
        f.add(FieldDescriptor.string("type", true, "confirm-text"));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.string("expected", true));
        f.add(FieldDescriptor.bool("ignore-case", false, false));
        return nodeSchema("input.confirm-text", "input", f);
    }

    private static SchemaDescriptor booleanSchema() {
        var f = commonInputFields(false);
        f.add(FieldDescriptor.choice("type", true, List.of("boolean", "toggle"), "boolean"));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.string("on-true", false, "true"));
        f.add(FieldDescriptor.string("on-false", false, "false"));
        return nodeSchema("input.boolean", "input", f);
    }

    private static SchemaDescriptor sliderSchema() {
        var f = commonInputFields(true);
        f.add(FieldDescriptor.choice("type", true, List.of("number-range", "slider"), "number-range"));
        f.add(FieldDescriptor.string("min", false));
        f.add(FieldDescriptor.string("max", false));
        f.add(FieldDescriptor.string("start", false));
        f.add(FieldDescriptor.string("end", false));
        f.add(FieldDescriptor.string("step", false));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.string("label-format", false));
        return nodeSchema("input.number-range", "input", f);
    }

    private static SchemaDescriptor selectSchema() {
        var f = commonInputFields(true);
        f.add(FieldDescriptor.choice("type", true, List.of("single-option", "select"), "single-option"));
        f.add(FieldDescriptor.of("options", ParamKind.MAP, false));
        f.add(FieldDescriptor.ref("source", false, "dialog_option_source"));
        f.add(FieldDescriptor.string("initial", false));
        f.add(FieldDescriptor.choice("empty-policy", false, List.of("hide", "error"), "hide"));
        return nodeSchema("input.single-option", "input", f);
    }

    private static SchemaDescriptor multiOptionSchema() {
        var f = commonInputFields(false);
        f.add(FieldDescriptor.string("type", true, "multi-option"));
        f.add(FieldDescriptor.of("options", ParamKind.MAP, false));
        f.add(FieldDescriptor.ref("source", false, "dialog_option_source"));
        f.add(FieldDescriptor.integer("min-selected", false, 0, 0.0, null));
        f.add(FieldDescriptor.integer("max-selected", false, null, 0.0, null));
        f.add(FieldDescriptor.string("separator", false, ", "));
        return nodeSchema("input.multi-option", "input", f);
    }
}
