package com.aether.dialog;

import com.aether.action.ActionRegistry;
import com.aether.action.ReactionSpec;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.ast.DialogSpec;
import com.aether.dialog.ast.DialogSpec.*;
import com.aether.dialog.element.DialogElementTypes;
import net.kyori.adventure.key.Key;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.aether.dialog.element.DialogElementTypes.*;

/**
 * Declarative dialog YAML parser dispatching body and input element construction through
 * {@link DialogElementTypes}'s open {@link com.aether.registry.TypeBuilder} registries.
 */
public final class DialogParser {
    private final ActionRegistry actions;
    private final DialogElementTypes elements;

    public DialogParser(ActionRegistry actions) {
        this(actions, DialogElementTypes.defaults());
    }

    public DialogParser(ActionRegistry actions, DialogElementTypes elements) {
        this.actions = actions;
        this.elements = elements;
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
                String type = node.getString("type", "text");
                Body built = elements.bodyBuilder().buildOrDefault(
                        type,
                        new BodyInput(node, this::gate),
                        in -> new ExtensionBody(gate(in.node()), required(in.node(), "type"), in.node())
                );
                nodes.add(built);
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
        var actionButtons = new ArrayList<Button>();
        for (String id : inputs.keys()) {
            String key = WireKeyNormalizer.normalize(id);
            require(dialogWireKeys.add(key), "Duplicate input wire key " + key);
            require(inputs.node().child(id) instanceof ConfigNode.MapNode, "Input " + id + " must be a mapping");
            fields.add(input(key, inputs.exactSection(id)));
        }
        for (String id : buttons.keys()) actionButtons.add(button(id, buttons.exactSection(id), true));
        var yes = special(page, "yes", "true");
        var no = special(page, "no", "false");
        var exit = special(page, "exit", null);
        var action = special(page, "action", null);
        var refs = page.getStringList("dialogs").stream().map(DialogParser::reference).toList();
        String kind = page.getString("type", root.getString("type", "auto"));
        Type type = kind.equals("auto")
                ? (!refs.isEmpty() ? Type.DIALOG_LIST : yes != null || no != null ? Type.CONFIRMATION
                : actionButtons.isEmpty() ? Type.NOTICE : Type.MULTI_ACTION)
                : parseMode(Type.class, kind);
        require(type != Type.CONFIRMATION || yes != null && no != null, "Confirmation requires yes and no buttons");
        require(type != Type.DIALOG_LIST || !refs.isEmpty(), "Dialog list requires at least one reference");
        require(type != Type.MULTI_ACTION || !actionButtons.isEmpty(), "Multi-action requires at least one button");
        return new Page(type, body(section(page, "body")), List.copyOf(fields), List.copyOf(actionButtons), yes, no, exit, action, refs);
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
        return elements.inputBuilder().build(type, new InputParseInput(field, node))
                .orElseThrow(() -> new IllegalArgumentException("Unknown input type " + type + " at " + node.basePath()));
    }

    private Button special(ConfigSection page, String id, String alias) {
        boolean mapped = alias != null && page.hasExact(alias);
        require(!mapped || !page.hasExact(id), "Conflicting button keys " + id + " and " + alias);
        String key = mapped ? alias : id;
        if (!page.hasExact(key)) return null;
        return button(id, section(page, key), true);
    }

    private Button button(String id, ConfigSection node, boolean withVariants) {
        boolean cancel = node.getBoolean("cancel", id.equals("no") || id.equals("cancel") || id.equals("exit"));
        return new Button(id, gate(node), template(node, "label", id), template(node, "tooltip", null),
                bounded(node, "width", 150, 1, 1024), node.getBoolean("validate", !cancel), cancel,
                source(node), parseReactions(node, node.node().child("actions")),
                withVariants ? variants(node, this::gate, item -> button(id, item, false)) : List.of());
    }

    public List<ReactionSpec> parseReactions(ConfigSection section, ConfigNode raw) {
        try {
            return ReactionSpec.parseObject(raw == null ? null : raw.rawValue());
        } catch (IllegalArgumentException exception) {
            section.diagnostics().error(DiagnosticCategory.SCHEMA, raw.span(), section.basePath(), exception.getMessage());
            return List.of();
        }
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
}
