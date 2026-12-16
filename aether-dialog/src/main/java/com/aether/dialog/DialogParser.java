package com.aether.dialog;

import com.aether.action.ActionRegistry;
import com.aether.action.ReactionSpec;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.ast.DialogSpec;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.item.ItemCodecs;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.kyori.adventure.key.Key;

public final class DialogParser {
    private static final int MAX_WIRE_LENGTH = 32767;
    private final ActionRegistry actions;

    public DialogParser(ActionRegistry actions) {
        this.actions = actions;
    }

    public DialogSpec parse(String id, ConfigSection root) {
        var settings = section(root, "options");
        var pagesSection = section(root, "pages");
        Map<String, Page> pages = new LinkedHashMap<>();
        Set<String> dialogWireKeys = new HashSet<>();
        if (pagesSection.isEmpty()) {
            pages.put("main", page(root, root, dialogWireKeys));
        } else {
            for (String key : pagesSection.keys()) {
                pages.put(key, page(section(pagesSection, key), root, dialogWireKeys));
            }
        }
        var defaultPage = settings.getString("default-page", pages.keySet().iterator().next());
        require(pages.containsKey(defaultPage), "Unknown default page " + defaultPage);
        var quick = section(settings, "quick-action");
        var lifetime = settings.getDuration("lifetime", Duration.ofMinutes(5));
        require(lifetime != null && !lifetime.isNegative() && !lifetime.isZero()
                && lifetime.compareTo(Duration.ofDays(1)) <= 0, "lifetime must be greater than zero and at most one day");
        String tag = quick.getString("tag", "quick-actions");
        require(tag.equals("quick-actions") || tag.equals("pause-screen-additions"), "Unknown quick-action tag " + tag);
        var options = new Options(settings.getBoolean("can-close-with-escape", true),
                settings.getBoolean("pause", false), mode(settings, "after-action", After.SEAMLESS),
                bounded(settings, "columns", 2, 1, Integer.MAX_VALUE),
                bounded(settings, "button-width", 150, 1, 1024), lifetime,
                bounded(settings, "min-click-delay", 150, 0, Integer.MAX_VALUE),
                settings.getBoolean("back-on-close", false), settings.getBoolean("atomic", false),
                defaultPage, settings.getString("fallback-dialog", null), settings.getString("fallback-menu", null),
                mode(settings, "redraw-policy", Redraw.SKIP_WHEN_HAS_TEXT_INPUT),
                template(settings, "error-format", "<red>✖ {error}"), mode(quick, "mode", QuickAction.DISABLED), tag,
                template(quick, "launcher-label", null));
        Map<String, List<ReactionSpec>> events = new LinkedHashMap<>();
        var eventSection = section(root, "events");
        for (String event : eventSection.keys()) {
            require(Set.of("open", "close", "cancel", "deny", "error").contains(event), "Unknown event " + event);
            events.put(event, parseReactions(eventSection, eventSection.node().child(event)));
        }
        return new DialogSpec(id, new DialogTemplate(required(root, "title")), template(root, "external-title", null),
                gate(root), options, Collections.unmodifiableMap(pages), Map.copyOf(events), section(root, "extra").node().rawValue());
    }

    public List<Body> body(ConfigSection body) {
        List<Body> nodes = new ArrayList<>();
        for (String id : body.keys()) {
            if (body.node().child(id) instanceof ConfigNode.MapNode) {
                var node = body.exactSection(id);
                nodes.add(switch (node.getString("type", "text")) {
                    case "text", "plain-message" -> textBody(node, true);
                    case "item" -> new ItemBody(gate(node), template(node, "item-ref", null),
                            node.getString("slot", ""), parseItemBodyDisplay(node),
                            node.getString("empty-fallback", "hide"), template(node, "description", null),
                            node.getBoolean("show-decorations", true), node.getBoolean("show-tooltip", true),
                            bounded(node, "width", 16, 1, 256), bounded(node, "height", 16, 1, 256));
                    case "include" -> new Include(gate(node), required(node, "include"), parameters(section(node, "params")));
                    default -> new ExtensionBody(gate(node), required(node, "type"), node);
                });
            } else {
                nodes.add(new TextBody(gate(body.exactSection("")), new DialogTemplate(text(body.node().child(id))),
                        200, null, DialogTemplate.EMPTY, DialogTemplate.EMPTY, "", List.of()));
            }
        }
        return List.copyOf(nodes);
    }

    private Page page(ConfigSection page, ConfigSection root, Set<String> dialogWireKeys) {
        var inputs = section(page, "inputs");
        var buttons = section(page, "buttons");
        var fields = new ArrayList<Input>();
        var actions = new ArrayList<Button>();
        for (String id : inputs.keys()) {
            String key = WireKeyNormalizer.normalize(id);
            require(dialogWireKeys.add(key), "Duplicate input wire key " + key);
            require(inputs.node().child(id) instanceof ConfigNode.MapNode, "Input " + id + " must be a mapping");
            fields.add(input(key, inputs.exactSection(id)));
        }
        for (String id : buttons.keys()) actions.add(button(id, buttons.exactSection(id), true));
        var yes = special(page, "yes", "true");
        var no = special(page, "no", "false");
        var exit = special(page, "exit", null);
        var action = special(page, "action", null);
        var refs = page.getStringList("dialogs").stream().map(DialogParser::reference).toList();
        String kind = page.getString("type", root.getString("type", "auto"));
        Type type = kind.equals("auto")
                ? (!refs.isEmpty() ? Type.DIALOG_LIST : yes != null || no != null ? Type.CONFIRMATION
                : actions.isEmpty() ? Type.NOTICE : Type.MULTI_ACTION)
                : parseMode(Type.class, kind);
        require(type != Type.CONFIRMATION || yes != null && no != null, "Confirmation requires yes and no buttons");
        require(type != Type.DIALOG_LIST || !refs.isEmpty(), "Dialog list requires at least one reference");
        require(type != Type.MULTI_ACTION || !actions.isEmpty(), "Multi-action requires at least one button");
        return new Page(type, body(section(page, "body")), List.copyOf(fields), List.copyOf(actions), yes, no, exit, action, refs);
    }

    private TextBody textBody(ConfigSection node, boolean variants) {
        return new TextBody(gate(node), template(node, "content", ""), bounded(node, "width", 200, 1, 1024),
                source(node), template(node, "template", "{row.label}"), template(node, "empty-text", ""),
                node.getString("join", "\n"), variants ? variants(node, item -> textBody(item, false)) : List.of());
    }

    private Input input(String key, ConfigSection node) {
        String type = node.getString("type", "text");
        boolean toggle = type.equals("boolean") || type.equals("toggle");
        if (toggle && node.has("width")) {
            node.diagnostics().warn(DiagnosticCategory.SCHEMA, node.span(), node.fullPath("width"), "Boolean input has no width");
        }
        var field = new Field(key, gate(node), template(node, "label", key),
                toggle ? 0 : bounded(node, "width", 200, 1, 1024),
                node.getBoolean("label-visible", true),
                template(node, "error", DialogMessages.DEFAULT_INVALID_VALUE));
        return switch (type) {
            case "text", "number-field", "confirm-text" -> textInput(type, field, node);
            case "boolean", "toggle" -> new Toggle(field, template(node, "initial", "false"),
                    node.getString("on-true", "true"), node.getString("on-false", "false"));
            case "number-range", "slider" -> slider(field, node);
            case "single-option", "select" -> select(field, node);
            case "multi-option" -> multiOption(field, node);
            default -> throw new IllegalArgumentException("Unknown input type " + type + " at " + node.basePath());
        };
    }

    private TextInput textInput(String type, Field field, ConfigSection node) {
        boolean number = type.equals("number-field");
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
                bounded(node, "min-length", 0, 0, dynamicLength ? MAX_WIRE_LENGTH : maxLength), pattern == null ? null : Pattern.compile(pattern),
                number ? mode(node, "format", NumberFormat.INTEGER) : null,
                scale, scaleInput, bounded(node, "decimals", 10, 0, 10), min, max,
                template(node, "available", null),
                type.equals("confirm-text") ? new DialogTemplate(required(node, "expected")) : null,
                node.getBoolean("ignore-case", false));
    }

    private Slider slider(Field field, ConfigSection node) {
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
        return new Slider(field, min, max, step, initial, node.getString("label-format", "options.generic_value"));
    }

    private Select select(Field field, ConfigSection node) {
        var options = options(node);
        var source = source(node);
        require(source != null || !options.isEmpty(), "Single option input requires nonempty options or a source");
        require(options.stream().filter(Option::initial).count() <= 1, "Single option input allows one initial option");
        String empty = node.getString("empty-policy", "hide");
        require(empty.equals("hide") || empty.equals("error"), "Invalid empty-policy " + empty);
        return new Select(field, options, source, template(node, "initial", null), empty.equals("error"));
    }

    private MultiOption multiOption(Field field, ConfigSection node) {
        var options = options(node);
        var source = source(node);
        require(source != null || !options.isEmpty(), "Multi option input requires nonempty options or a source");
        int min = bounded(node, "min-selected", 0, 0, Integer.MAX_VALUE);
        return new MultiOption(field, options, source, min,
                bounded(node, "max-selected", Integer.MAX_VALUE, min, Integer.MAX_VALUE),
                node.getString("separator", ", "));
    }

    private static List<Option> options(ConfigSection node) {
        var raw = node.node().child("options");
        if (raw == null) return List.of();
        List<Option> out = new ArrayList<>();
        if (raw instanceof ConfigNode.MapNode mapping) {
            var section = node.section("options");
            for (var entry : mapping.entries().values()) {
                if (entry.value() instanceof ConfigNode.MapNode) {
                    var option = section.exactSection(entry.key());
                    out.add(new Option(entry.key(), template(option, "label", entry.key()), option.getBoolean("initial", false)));
                } else {
                    out.add(new Option(entry.key(), new DialogTemplate(text(entry.value())), false));
                }
            }
        } else if (raw instanceof ConfigNode.ListNode list) {
            for (var value : list.elements()) {
                if (value instanceof ConfigNode.MapNode mapping) {
                    var option = ConfigSection.ofNode(node.source(), node.fullPath("options"), mapping, node.diagnostics(), node.codecs());
                    String id = required(option, "id");
                    out.add(new Option(id, template(option, "label", id), option.getBoolean("initial", false)));
                } else {
                    String id = text(value);
                    out.add(new Option(id, new DialogTemplate(id), false));
                }
            }
        } else throw new IllegalArgumentException("options must be a mapping or a list");
        var ids = new HashSet<String>();
        for (var option : out) require(!option.id().isBlank() && ids.add(option.id()), "Duplicate or empty option ID " + option.id());
        return List.copyOf(out);
    }

    private Button special(ConfigSection page, String id, String alias) {
        boolean mapped = alias != null && page.hasExact(alias);
        require(!mapped || !page.hasExact(id), "Conflicting button keys " + id + " and " + alias);
        String key = mapped ? alias : id;
        if (!page.hasExact(key)) return null;
        return button(id, section(page, key), true);
    }

    private Button button(String id, ConfigSection node, boolean variants) {
        boolean cancel = node.getBoolean("cancel", id.equals("no") || id.equals("cancel") || id.equals("exit"));
        return new Button(id, gate(node), template(node, "label", id), template(node, "tooltip", null),
                bounded(node, "width", 150, 1, 1024), node.getBoolean("validate", !cancel), cancel,
                source(node), parseReactions(node, node.node().child("actions")),
                variants ? variants(node, item -> button(id, item, false)) : List.of());
    }

    private <T> List<Variant<T>> variants(ConfigSection node, java.util.function.Function<ConfigSection, T> parse) {
        List<Variant<T>> result = new ArrayList<>();
        for (var variant : node.getSectionList("variants")) {
            Map<String, ConfigNode.MapEntry> merged = new LinkedHashMap<>(node.node().entries());
            merged.keySet().removeAll(Set.of("condition", "visible-if", "permission", "variants"));
            merged.putAll(variant.node().entries());
            var inherited = ConfigSection.ofNode(node.source(), variant.basePath(),
                    new ConfigNode.MapNode(merged, variant.span(), variant.node().comments()), node.diagnostics(), node.codecs());
            result.add(new Variant<>(gate(variant), parse.apply(inherited)));
        }
        return List.copyOf(result);
    }

    public List<ReactionSpec> parseReactions(ConfigSection section, ConfigNode raw) {
        try {
            return ReactionSpec.parseObject(raw == null ? null : raw.rawValue());
        } catch (IllegalArgumentException exception) {
            section.diagnostics().error(DiagnosticCategory.SCHEMA, raw.span(), section.basePath(), exception.getMessage());
            return List.of();
        }
    }

    private static com.aether.item.GuiItemSpec parseItemBodyDisplay(ConfigSection node) {
        if (node.has("display")) {
            if (node.node().child("display") instanceof ConfigNode.ScalarNode) {
                return ItemCodecs.GUI_ITEM_SPEC.decode(node.valueExact("display"));
            }
            return ItemCodecs.parseGuiItemSpec(section(node, "display"));
        }
        if (node.has("material") || node.has("item-model") || node.has("head") || node.has("skull") || node.has("skin")) {
            return ItemCodecs.parseGuiItemSpec(node);
        }
        return null;
    }

    private Gate gate(ConfigSection node) {
        ConfigNode condition = node.node().child("condition");
        if (condition == null) condition = node.node().child("visible-if");
        Object raw = condition == null ? null : condition.rawValue();
        return new Gate(node.getString("permission", ""), raw instanceof String text ? text : "",
                actions.compileCondition(raw));
    }

    private static Reference reference(String raw) {
        int colon = raw.indexOf(':');
        require(colon > 0 && colon < raw.length() - 1, "Invalid dialog reference " + raw);
        var type = parseMode(ReferenceType.class, raw.substring(0, colon));
        String id = raw.substring(colon + 1);
        if (type != ReferenceType.DIALOG) Key.key(id);
        return new Reference(type, id);
    }

    private static Map<String, DialogTemplate> parameters(ConfigSection node) {
        Map<String, DialogTemplate> result = new LinkedHashMap<>();
        for (String key : node.keys()) result.put(key, new DialogTemplate(text(node.node().child(key))));
        return Map.copyOf(result);
    }

    private static Source source(ConfigSection node) {
        if (!node.has("source")) return null;
        String source = required(node, "source");
        return new Source(source, bounded(node, "per-page", Integer.MAX_VALUE, 1, Integer.MAX_VALUE));
    }

    private static int bounded(ConfigSection node, String key, int fallback, int min, int max) {
        String raw = node.getString(key, null);
        int value = raw == null ? fallback : Integer.parseInt(raw);
        require(value >= min && value <= max, node.fullPath(key) + " must be in [" + min + ", " + max + "]");
        return value;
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
                    : FormValidationPipeline.safeDecimal(min.raw()).compareTo(FormValidationPipeline.safeDecimal(max.raw())) <= 0;
            require(valid, "Invalid numeric min and max");
        }
    }

    private static <E extends Enum<E>> E mode(ConfigSection node, String key, E fallback) {
        return parseMode(fallback.getDeclaringClass(), node.getString(key, fallback.name()));
    }

    private static <E extends Enum<E>> E parseMode(Class<E> type, String raw) {
        return Enum.valueOf(type, raw.replace('-', '_').toUpperCase(Locale.ROOT));
    }

    private static ConfigSection section(ConfigSection parent, String key) {
        require(!parent.has(key) || parent.isSection(key), parent.fullPath(key) + " must be a mapping");
        return parent.section(key);
    }

    private static DialogTemplate template(ConfigSection node, String key, String fallback) {
        var value = node.node().child(key);
        return value != null ? new DialogTemplate(text(value)) : fallback == null ? null : new DialogTemplate(fallback);
    }

    private static String text(ConfigNode value) {
        if (value instanceof ConfigNode.ListNode list) return String.join("\n", list.elements().stream().map(DialogParser::text).toList());
        require(value instanceof ConfigNode.ScalarNode, "Expected text at " + value.span());
        return String.valueOf(value.rawValue());
    }

    private static String required(ConfigSection node, String key) {
        String value = node.getNonBlankString(key);
        require(value != null, "Missing " + node.fullPath(key));
        return value;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
