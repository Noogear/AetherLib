package com.aether.dialog.element;

import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogTemplate;
import com.aether.dialog.ast.DialogSpec;
import com.aether.dialog.ast.DialogSpec.Body;
import com.aether.dialog.ast.DialogSpec.Gate;
import com.aether.dialog.ast.DialogSpec.Include;
import com.aether.dialog.ast.DialogSpec.ItemBody;
import com.aether.dialog.ast.DialogSpec.TextBody;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.registry.SchemaDescriptor.ParamKind;
import com.aether.registry.TypeBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builtin self-describing dialog body element types ({@code text}, {@code item}, {@code include})
 * combining YAML parsing and {@link SchemaDescriptor} metadata in one place.
 */
public final class DialogBodyElements {

    private DialogBodyElements() {}

    public static void registerAll(TypeBuilder<DialogElementTypes.BodyInput, Body> builder) {
        builder.register(
                input -> textBody(input, true),
                textSchema(),
                "text", "plain-message"
        );
        builder.register(
                DialogBodyElements::itemBody,
                itemSchema(),
                "item"
        );
        builder.register(
                DialogBodyElements::includeBody,
                includeSchema(),
                "include"
        );
    }

    private static TextBody textBody(DialogElementTypes.BodyInput in, boolean variants) {
        ConfigSection node = in.node();
        return new TextBody(
                in.gateFn().apply(node),
                DialogElementTypes.template(node, "content", ""),
                DialogElementTypes.bounded(node, "width", 200, 1, 1024),
                DialogElementTypes.source(node),
                DialogElementTypes.template(node, "template", "{row.label}"),
                DialogElementTypes.template(node, "empty-text", ""),
                node.getString("join", "\n"),
                variants ? DialogElementTypes.variants(node, in.gateFn(),
                        item -> textBody(new DialogElementTypes.BodyInput(item, in.gateFn()), false)) : List.of()
        );
    }

    private static ItemBody itemBody(DialogElementTypes.BodyInput in) {
        ConfigSection node = in.node();
        return new ItemBody(
                in.gateFn().apply(node),
                DialogElementTypes.template(node, "item-ref", null),
                node.getString("slot", ""),
                parseItemBodyDisplay(node),
                node.getString("empty-fallback", "hide"),
                DialogElementTypes.template(node, "description", null),
                node.getBoolean("show-decorations", true),
                node.getBoolean("show-tooltip", true),
                DialogElementTypes.bounded(node, "width", 16, 1, 256),
                DialogElementTypes.bounded(node, "height", 16, 1, 256)
        );
    }

    private static Include includeBody(DialogElementTypes.BodyInput in) {
        ConfigSection node = in.node();
        ConfigSection paramsSection = DialogElementTypes.section(node, "params");
        Map<String, DialogTemplate> params = new LinkedHashMap<>();
        for (String key : paramsSection.keys()) {
            params.put(key, new DialogTemplate(DialogElementTypes.text(paramsSection.node().child(key))));
        }
        return new Include(in.gateFn().apply(node), DialogElementTypes.required(node, "include"), Map.copyOf(params));
    }

    private static GuiItemSpec parseItemBodyDisplay(ConfigSection node) {
        if (node.has("display")) {
            if (node.node().child("display") instanceof ConfigNode.ScalarNode) {
                return ItemCodecs.GUI_ITEM_SPEC.decode(node.valueExact("display"));
            }
            return ItemCodecs.parseGuiItemSpec(DialogElementTypes.section(node, "display"));
        }
        if (node.has("material") || node.has("item-model") || node.has("head") || node.has("skull") || node.has("skin")) {
            return ItemCodecs.parseGuiItemSpec(node);
        }
        return null;
    }

    private static SchemaDescriptor textSchema() {
        return DialogElementTypes.nodeSchema("body.text", "body", List.of(
                FieldDescriptor.choice("type", false, List.of("text", "plain-message"), "text"),
                FieldDescriptor.string("permission", false),
                FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false),
                FieldDescriptor.string("content", false),
                FieldDescriptor.integer("width", false, 200, 1.0, 1024.0),
                FieldDescriptor.ref("source", false, "dialog_data_source"),
                FieldDescriptor.integer("per-page", false, null, 1.0, null),
                FieldDescriptor.string("template", false),
                FieldDescriptor.string("empty-text", false),
                FieldDescriptor.string("join", false),
                FieldDescriptor.list("variants", false, ParamKind.MAP)
        ));
    }

    private static SchemaDescriptor itemSchema() {
        return DialogElementTypes.nodeSchema("body.item", "body", List.of(
                FieldDescriptor.string("type", true, "item"),
                FieldDescriptor.string("permission", false),
                FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false),
                FieldDescriptor.string("item-ref", false),
                FieldDescriptor.choice("slot", false, List.of("mainhand", "offhand"), null),
                FieldDescriptor.of("display", ParamKind.ITEM_SPEC, false),
                FieldDescriptor.of("material", ParamKind.ITEM_SPEC, false),
                FieldDescriptor.string("item-model", false),
                FieldDescriptor.string("tooltip-style", false),
                FieldDescriptor.string("name", false),
                FieldDescriptor.list("lore", false, ParamKind.STRING),
                FieldDescriptor.bool("glow", false, false),
                FieldDescriptor.string("head", false),
                FieldDescriptor.string("empty-fallback", false, "hide"),
                FieldDescriptor.string("description", false),
                FieldDescriptor.bool("show-decorations", false, true),
                FieldDescriptor.bool("show-tooltip", false, true),
                FieldDescriptor.integer("width", false, 16, 1.0, 256.0),
                FieldDescriptor.integer("height", false, 16, 1.0, 256.0)
        ));
    }

    private static SchemaDescriptor includeSchema() {
        return DialogElementTypes.nodeSchema("body.include", "body", List.of(
                FieldDescriptor.string("type", true, "include"),
                FieldDescriptor.string("permission", false),
                FieldDescriptor.of("condition", ParamKind.EXPRESSION, false),
                FieldDescriptor.of("visible-if", ParamKind.EXPRESSION, false),
                FieldDescriptor.ref("include", true, "dialog_template"),
                FieldDescriptor.of("params", ParamKind.MAP, false)
        ));
    }
}
