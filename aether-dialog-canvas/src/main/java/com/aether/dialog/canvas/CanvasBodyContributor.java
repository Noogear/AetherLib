package com.aether.dialog.canvas;

import com.aether.action.ReactionSpec;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogBodyContributor;
import com.aether.dialog.DialogTemplate;
import com.aether.dialog.GlyphBridge;
import com.aether.dialog.ast.DialogSpec.Source;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.object.ObjectContents;
import net.kyori.adventure.text.object.PlayerHeadObjectContents;
import org.bukkit.Material;

public final class CanvasBodyContributor implements DialogBodyContributor<CanvasBodyContributor.Layout> {
    public enum Type { PANEL, IMAGE, TEXT, HEAD, ITEM, BUTTON, BADGE, LIST, BUBBLE_LIST, PROGRESS_BAR }
    public record Rect(int x, int y, int width, int height) {}

    public record Element(String id, Type type, Rect bounds, DialogTemplate text, String glyph,
                          String action, DialogTemplate argument, List<ReactionSpec> actions,
                          Source source, int rowHeight, boolean bottomUp, List<Element> children,
                          DialogTemplate value, String permission, Object conditionSpec, DialogTemplate align) {
        public Element(String id, Type type, Rect bounds, DialogTemplate text, String glyph,
                       String action, DialogTemplate argument, Source source, int rowHeight,
                       boolean bottomUp, List<Element> children) {
            this(id, type, bounds, text, glyph, action, argument, List.of(), source, rowHeight, bottomUp, children,
                    DialogTemplate.EMPTY, "", null, DialogTemplate.EMPTY);
        }

        public Element(String id, Type type, Rect bounds, DialogTemplate text, String glyph,
                       String action, DialogTemplate argument, Source source, int rowHeight,
                       boolean bottomUp, List<Element> children, DialogTemplate value) {
            this(id, type, bounds, text, glyph, action, argument, List.of(), source, rowHeight, bottomUp, children,
                    value, "", null, DialogTemplate.EMPTY);
        }

        public Element(String id, Type type, Rect bounds, DialogTemplate text, String glyph,
                       String action, DialogTemplate argument, Source source, int rowHeight,
                       boolean bottomUp, List<Element> children, DialogTemplate value,
                       String permission, String condition, DialogTemplate align) {
            this(id, type, bounds, text, glyph, action, argument, List.of(), source, rowHeight, bottomUp, children,
                    value, permission, condition, align);
        }

        public String condition() {
            return conditionSpec instanceof String s ? s : "";
        }
    }

    public record Layout(int width, int height, boolean grid, List<Element> elements) {}

    private static final Key ATLAS_ITEMS = Key.key("minecraft:items");
    private static final Key ATLAS_BLOCKS = Key.key("minecraft:blocks");

    private final GlyphBridge glyphs;
    private final SpaceFont spacing;
    private final boolean gridOnly;
    private final List<Key> textFonts;
    private final PixelWidthMetrics metrics = new PixelWidthMetrics();
    private final java.util.Map<String, DialogTemplate> glyphTemplates = new java.util.concurrent.ConcurrentHashMap<>();

    private static final List<com.aether.dialog.DialogSchemaRegistry.Property> CANVAS_BODY_SCHEMA = List.of(
            new com.aether.dialog.DialogSchemaRegistry.Property("type", "literal(canvas)", true),
            new com.aether.dialog.DialogSchemaRegistry.Property("permission", "string", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("condition", "condition", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("visible-if", "condition", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("width", "int(1..1016)", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("height", "int(1..1024)", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("grid-snap-only", "boolean", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("elements", "map<canvas.element>", false));

    private static final List<com.aether.dialog.DialogSchemaRegistry.Property> CANVAS_ELEMENT_SCHEMA = List.of(
            new com.aether.dialog.DialogSchemaRegistry.Property("type",
                    "enum(panel,image,text,head,item,button,badge,list,bubble-list,progress-bar)", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("x", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("y", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("width", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("height", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("permission", "string", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("condition", "condition", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("visible-if", "condition", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("glyph", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("text", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("align", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("action", "action-id", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("argument", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("actions", "list<reaction>", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("player", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("item", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("value", "template", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("source", "source-id", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("per-page", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("row-height", "int", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("direction", "enum(top-down,bottom-up)", false),
            new com.aether.dialog.DialogSchemaRegistry.Property("children", "map<canvas.element>", false));

    public static void registerSchemas(com.aether.dialog.DialogSchemaRegistry registry) {
        registry.registerIfAbsent("body.canvas", CANVAS_BODY_SCHEMA);
        registry.registerIfAbsent("canvas.element", CANVAS_ELEMENT_SCHEMA);
    }

    public static AutoCloseable registerGlobalSchemas() {
        AutoCloseable body = com.aether.dialog.DialogSchemaRegistry.registerGlobal("body.canvas", CANVAS_BODY_SCHEMA);
        AutoCloseable elem = com.aether.dialog.DialogSchemaRegistry.registerGlobal("canvas.element", CANVAS_ELEMENT_SCHEMA);
        return () -> {
            try { elem.close(); } catch (Exception ignored) {}
            try { body.close(); } catch (Exception ignored) {}
        };
    }

    public CanvasBodyContributor(GlyphBridge glyphs, Key spacingFont) {
        this(glyphs, spacingFont, false, spacingFont.namespace());
    }

    public CanvasBodyContributor(GlyphBridge glyphs, Key spacingFont, boolean gridOnly) {
        this(glyphs, spacingFont, gridOnly, spacingFont.namespace());
    }

    public CanvasBodyContributor(GlyphBridge glyphs, Key spacingFont, boolean gridOnly, String namespace) {
        this.glyphs = glyphs;
        this.spacing = new SpaceFont(spacingFont);
        this.gridOnly = gridOnly;
        String ns = namespace == null || namespace.isBlank() ? "aether_dialog" : namespace;
        this.textFonts = java.util.stream.IntStream.range(0, 9)
                .mapToObj(index -> Key.key(ns, "t" + index)).toList();
    }

    @Override public Layout compile(ConfigSection config) {
        int width = bound(config, "width", 360, 1, 1016);
        int height = bound(config, "height", 220, 1, 1024);
        return new Layout(width, height, gridOnly || config.getBoolean("grid-snap-only", false),
                elements(config.section("elements"), width, height));
    }

    private static List<Element> elements(ConfigSection section, int width, int height) {
        List<Element> nodes = new ArrayList<>();
        var ids = new HashSet<String>();
        for (var key : section.keys()) {
            if (!ids.add(key) || !(section.node().child(key) instanceof ConfigNode.MapNode)) {
                throw new IllegalArgumentException("Invalid canvas element " + key);
            }
            var node = section.exactSection(key);
            var type = Type.valueOf(node.getString("type", "text").replace('-', '_').toUpperCase(Locale.ROOT));
            int x = bound(node, "x", 0, 0, width - 1);
            int y = bound(node, "y", 0, 0, height - 1);
            var rect = new Rect(x, y, bound(node, "width", width - x, 1, width - x),
                    bound(node, "height", height - y, 1, height - y));
            var source = node.getString("source", null);
            if ((type == Type.LIST || type == Type.BUBBLE_LIST) && source == null) {
                throw new IllegalArgumentException("Canvas list requires a source at " + node.basePath());
            }
            String defaultGlyph = type == Type.HEAD ? node.getString("player", node.getString("glyph", key))
                    : type == Type.ITEM ? node.getString("item", node.getString("glyph", key))
                    : node.getString("glyph", key);
            ConfigNode rawActions = node.node().child("actions");
            List<ReactionSpec> reactions = rawActions == null ? List.of() : ReactionSpec.parseObject(rawActions.rawValue());
            ConfigNode condNode = node.node().child("condition");
            if (condNode == null) condNode = node.node().child("visible-if");
            Object conditionSpec = condNode == null ? null : condNode.rawValue();
            nodes.add(new Element(key, type, rect, new DialogTemplate(node.getString("text", "")),
                    defaultGlyph, node.getString("action", ""),
                    new DialogTemplate(node.getString("argument", "")),
                    reactions,
                    source == null ? null : new Source(source, bound(node, "per-page", Integer.MAX_VALUE, 1, Integer.MAX_VALUE)),
                    bound(node, "row-height", Math.min(18, rect.height()), 1, rect.height()),
                    node.getString("direction", "top-down").equals("bottom-up"),
                    elements(node.section("children"), rect.width(), rect.height()),
                    new DialogTemplate(node.getString("value", "0")),
                    node.getString("permission", ""),
                    conditionSpec,
                    new DialogTemplate(node.getString("align", ""))));
        }
        return List.copyOf(nodes);
    }

    private static int bound(ConfigSection node, String key, int fallback, int min, int max) {
        int value = Integer.parseInt(node.getString(key, Integer.toString(fallback)));
        if (value < min || value > max) throw new IllegalArgumentException("Out of range: " + node.fullPath(key));
        return value;
    }

    @Override public List<DialogBody> render(Layout layout, Context context) {
        return List.of(DialogBody.plainMessage(compose(layout, context), layout.width() + 8));
    }

    @Override public boolean usesDataSources(Layout layout) { return usesDataSources(layout.elements()); }

    @Override public List<Source> dataSources(Layout layout) {
        List<Source> out = new ArrayList<>();
        collectSources(layout.elements(), out);
        return out;
    }

    private static void collectSources(List<Element> elements, List<Source> out) {
        for (var element : elements) {
            if (element.source() != null) out.add(element.source());
            if (!element.children().isEmpty()) collectSources(element.children(), out);
        }
    }

    private static boolean usesDataSources(List<Element> elements) {
        return elements.stream().anyMatch(element -> element.source() != null || usesDataSources(element.children()));
    }

    public Component compose(Layout layout, Context context) {
        var frame = new LineComposer(layout.width(), layout.height(), spacing);
        for (var element : layout.elements()) draw(frame, layout.grid(), element, 0, 0, context);
        return frame.compose();
    }

    private void draw(LineComposer frame, boolean grid, Element element, int originX, int originY, Context context) {
        if (context != null && !context.allowsCondition(element.permission(), element.conditionSpec())) return;
        Rect bounds = element.bounds();
        int x = originX + bounds.x();
        int y = originY + bounds.y();
        if (element.type() == Type.LIST || element.type() == Type.BUBBLE_LIST) {
            list(frame, grid, element, x, y, context);
            return;
        }
        ClickEvent<?> click = resolveClick(element, context);
        switch (element.type()) {
            case PANEL -> {
                String id = bitmap(element.glyph(), context);
                if (!nineSlice(frame, grid, id, x, y, bounds.width(), bounds.height(), click)) {
                    if (!glyph(frame, grid, id, x, y, bounds.width(), click) && click != null) {
                        hitArea(frame, grid, x, y, bounds.width(), bounds.height(), click);
                    }
                }
            }
            case IMAGE -> {
                String id = bitmap(element.glyph(), context);
                if (!glyph(frame, grid, id, x, y, bounds.width(), click)) {
                    Component spriteComp = resolveSpriteObject(id);
                    if (spriteComp != null) {
                        drawObject(frame, grid, spriteComp, x, y, bounds.width(), click);
                    }
                }
            }
            case HEAD -> {
                String target = bitmap(element.glyph(), context);
                if (!glyph(frame, grid, "head/" + target, x, y, bounds.width(), click)
                        && !glyph(frame, grid, target, x, y, bounds.width(), click)) {
                    Component headComp = resolvePlayerHeadObject(target, context);
                    if (headComp != null) {
                        drawObject(frame, grid, headComp, x, y, bounds.width(), click);
                    } else if (!target.isBlank()) {
                        Component badge = Component.text("[" + target + "]").clickEvent(click);
                        text(frame, grid, badge, x, y, bounds.width(), bounds.height(), click, "left");
                    }
                }
            }
            case ITEM -> {
                String itemId = bitmap(element.glyph(), context);
                if (!glyph(frame, grid, "item/" + itemId, x, y, bounds.width(), click)
                        && !glyph(frame, grid, itemId, x, y, bounds.width(), click)
                        && !itemId.isBlank()) {
                    Component spriteComp = resolveItemSpriteObject(itemId);
                    if (spriteComp != null) {
                        drawObject(frame, grid, spriteComp, x, y, bounds.width(), click);
                    } else {
                        Material material = Material.matchMaterial(itemId);
                        Component fallback = material != null ? Component.translatable(material.translationKey()) : Component.text(itemId);
                        text(frame, grid, fallback, x, y, bounds.width(), bounds.height(), click, "left");
                    }
                }
            }
            case PROGRESS_BAR -> {
                String id = bitmap(element.glyph(), context);
                glyph(frame, grid, id, x, y, bounds.width(), click);
                var fill = glyphs.find(id + "/fill", grid ? y / 9 * 9 : y);
                if (fill != null) {
                    int width = (int) Math.round(bounds.width() * progress(resolvePlain(element.value(), context)));
                    int line = grid ? y / 9 : 0;
                    Component block = fill.component().decoration(TextDecoration.BOLD, false).clickEvent(click);
                    for (int offset = 0; offset <= width - fill.advance(); offset += fill.advance()) {
                        frame.draw(x + offset, line, block, fill.advance());
                    }
                }
            }
            case BUTTON -> {
                String id = bitmap(element.glyph(), context);
                boolean drewBg = nineSlice(frame, grid, id, x, y, bounds.width(), bounds.height(), click)
                        || glyph(frame, grid, id, x, y, bounds.width(), click);
                if (!drewBg && click != null) {
                    if (!glyph(frame, grid, id + "/hit", x, y, bounds.width(), click)) {
                        hitArea(frame, grid, x, y, bounds.width(), bounds.height(), click);
                    }
                }
                String align = resolvePlain(element.align(), context);
                text(frame, grid, context == null ? Component.text(element.text().raw()) : context.text(element.text()),
                        x, y, bounds.width(), bounds.height(), click, align);
            }
            case BADGE -> {
                String id = bitmap(element.glyph(), context);
                Component content = context == null ? Component.text(element.text().raw()) : context.text(element.text());
                int textWidth = metrics.width(content);
                int badgeWidth = Math.min(bounds.width(), Math.max(16, textWidth + 8));
                boolean drewBg = nineSlice(frame, grid, id, x, y, badgeWidth, bounds.height(), click)
                        || glyph(frame, grid, id, x, y, badgeWidth, click);
                if (!drewBg && click != null) {
                    hitArea(frame, grid, x, y, badgeWidth, bounds.height(), click);
                }
                text(frame, grid, content, x + 4, y, Math.max(1, badgeWidth - 8), bounds.height(), click, "center");
            }
            case TEXT -> text(frame, grid, context == null ? Component.text(element.text().raw()) : context.text(element.text()),
                    x, y, bounds.width(), bounds.height(), click, resolvePlain(element.align(), context));
            case LIST, BUBBLE_LIST -> throw new IllegalStateException("Canvas lists require a row context");
        }
        for (var child : element.children()) draw(frame, grid, child, x, y, context);
    }

    private static ClickEvent<?> resolveClick(Element element, Context context) {
        if (context == null) return null;
        if (element.actions() != null && !element.actions().isEmpty()) {
            return context.clickReactions(element.actions());
        }
        if (!element.action().isBlank()) {
            return context.click(element.action(), resolvePlain(element.argument(), context));
        }
        return null;
    }

    private void drawObject(LineComposer frame, boolean grid, Component obj, int x, int y, int width, ClickEvent<?> click) {
        if (width < PixelWidthMetrics.OBJECT_GLYPH_ADVANCE) return;
        Component styled = shifted(click == null ? obj : obj.clickEvent(click), grid, y % 9);
        frame.draw(x, y / 9, styled, PixelWidthMetrics.OBJECT_GLYPH_ADVANCE);
    }

    static Component resolvePlayerHeadObject(String rawTarget, Context context) {
        String target = rawTarget == null ? "" : rawTarget.trim();
        if (target.isEmpty()) {
            if (context != null && context.player() != null) {
                return Component.object(ObjectContents.playerHead().id(context.player().getUniqueId()).hat(true).build());
            }
            return null;
        }
        try {
            UUID uuid = UUID.fromString(target);
            return Component.object(ObjectContents.playerHead().id(uuid).hat(true).build());
        } catch (IllegalArgumentException ignored) {
        }
        if (context != null && context.player() != null && target.equalsIgnoreCase(context.player().getName())) {
            return Component.object(ObjectContents.playerHead().id(context.player().getUniqueId()).hat(true).build());
        }
        if (PlayerHeadObjectContents.isValidName(target)) {
            return Component.object(ObjectContents.playerHead().name(target).hat(true).build());
        }
        return null;
    }

    static Component resolveItemSpriteObject(String rawItem) {
        if (rawItem == null || rawItem.isBlank()) return null;
        String clean = rawItem.trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("sprite:")) return resolveSpriteObject(clean);
        int at = clean.indexOf('@');
        if (at > 0) clean = clean.substring(0, at);
        int hash = clean.indexOf('#');
        if (hash > 0) clean = clean.substring(hash + 1);
        if (clean.startsWith("model:")) clean = clean.substring(6);

        try {
            if (clean.contains(":")) {
                String[] parts = clean.split(":", 2);
                String ns = parts[0];
                String path = parts[1];
                if ("minecraft".equals(ns)) {
                    boolean isBlock = isBlockOnlyMaterial(path);
                    String prefix = path.contains("/") ? "" : (isBlock ? "block/" : "item/");
                    Key atlas = (path.startsWith("block/") || isBlock) ? ATLAS_BLOCKS : ATLAS_ITEMS;
                    return Component.object(ObjectContents.sprite(atlas, Key.key(ns, prefix + path)));
                }
                boolean isBlock = path.startsWith("block/");
                String fullPath = path.contains("/") ? path : "item/" + path;
                return Component.object(ObjectContents.sprite(isBlock ? ATLAS_BLOCKS : ATLAS_ITEMS, Key.key(ns, fullPath)));
            }
            boolean blockOnly = isBlockOnlyMaterial(clean);
            Key atlas = blockOnly ? ATLAS_BLOCKS : ATLAS_ITEMS;
            String spritePath = (blockOnly ? "block/" : "item/") + clean;
            return Component.object(ObjectContents.sprite(atlas, Key.key("minecraft", spritePath)));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isBlockOnlyMaterial(String name) {
        if (org.bukkit.Bukkit.getServer() == null) return false;
        try {
            Material mat = Material.matchMaterial(name);
            return mat != null && mat.isBlock() && !mat.isItem();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Component resolveSpriteObject(String rawSpec) {
        if (rawSpec == null || !rawSpec.toLowerCase(Locale.ROOT).startsWith("sprite:")) return null;
        String rest = rawSpec.substring(7).trim();
        if (rest.isEmpty()) return null;
        try {
            String[] parts = rest.split(":", 2);
            if (parts.length == 1) {
                return Component.object(ObjectContents.sprite(Key.key(parts[0].replace("\"", ""))));
            }
            String first = parts[0].replace("\"", "").trim().toLowerCase(Locale.ROOT);
            String second = parts[1].replace("\"", "").trim().toLowerCase(Locale.ROOT);
            if (first.equals("items") || first.equals("blocks") || first.equals("gui") || first.equals("particles")) {
                return Component.object(ObjectContents.sprite(Key.key("minecraft", first), Key.key(second)));
            }
            if (second.contains(":")) {
                String[] sub = second.split(":", 2);
                return Component.object(ObjectContents.sprite(Key.key(first, sub[0]), Key.key(sub[1])));
            }
            return Component.object(ObjectContents.sprite(Key.key(first, second)));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void list(LineComposer frame, boolean grid, Element element, int x, int y, Context context) {
        var rows = context.rows(element.source());
        if (element.type() == Type.BUBBLE_LIST) {
            bubbleList(frame, grid, element, x, y, rows, context);
            return;
        }
        int rowLimit = element.bounds().height() / element.rowHeight();
        int count = Math.min(rowLimit, rows.size());
        for (int index = 0; index < count; index++) {
            int rowY = element.bottomUp() ? y + element.bounds().height() - (index + 1) * element.rowHeight()
                    : y + index * element.rowHeight();
            context.row(rows.get(element.bottomUp() ? rows.size() - 1 - index : index), row -> {
                for (var child : element.children()) draw(frame, grid, child, x, rowY, row);
                return null;
            });
        }
    }

    private void bubbleList(LineComposer frame, boolean grid, Element element, int x, int y,
                            List<java.util.Map<String, Object>> rows, Context context) {
        int areaWidth = element.bounds().width();
        int areaHeight = element.bounds().height();
        int maxText = Math.max(1, areaWidth - 16);
        int cursorY = element.bottomUp() ? y + areaHeight : y;
        int count = rows.size();
        for (int index = 0; index < count; index++) {
            var data = rows.get(element.bottomUp() ? count - 1 - index : index);
            int[] usedHeight = {0};
            boolean[] fits = {true};
            int currentCursor = cursorY;
            context.row(data, row -> {
                Component message = row.text(element.text());
                List<Component> lines = metrics.wrapStyled(message, maxText);
                int maxLineWidth = 0;
                for (Component line : lines) maxLineWidth = Math.max(maxLineWidth, metrics.width(line));
                int bubbleHeight = Math.max(element.rowHeight(), lines.size() * 9 + 7);
                int rowY = element.bottomUp() ? currentCursor - bubbleHeight : currentCursor;
                if (rowY < y || rowY + bubbleHeight > y + areaHeight) {
                    fits[0] = false;
                    return null;
                }
                usedHeight[0] = bubbleHeight;
                int bubbleWidth = Math.min(areaWidth, Math.max(24, maxLineWidth + 12));
                String align = resolveBubbleAlign(element, row);
                int bubbleX = switch (align) {
                    case "right" -> x + areaWidth - bubbleWidth;
                    case "center" -> x + (areaWidth - bubbleWidth) / 2;
                    default -> x;
                };
                ClickEvent<?> click = resolveClick(element, row);
                String skin = bitmap(element.glyph(), row);
                if (nineSlice(frame, grid, skin, bubbleX, rowY, bubbleWidth, bubbleHeight, click)) {
                    drawLines(frame, grid, lines, bubbleX + 6, rowY + 3, bubbleWidth - 12, bubbleHeight - 4, click, "left");
                } else {
                    if (!glyph(frame, grid, skin, bubbleX, rowY, bubbleWidth, click) && click != null) {
                        hitArea(frame, grid, bubbleX, rowY, bubbleWidth, bubbleHeight, click);
                    }
                    drawLines(frame, grid, lines, bubbleX + 2, rowY, bubbleWidth - 4, bubbleHeight, click, "left");
                }
                for (var child : element.children()) draw(frame, grid, child, bubbleX, rowY, row);
                return null;
            });
            if (!fits[0]) break;
            cursorY = element.bottomUp() ? cursorY - usedHeight[0] - 2 : cursorY + usedHeight[0] + 2;
        }
    }

    private String resolveBubbleAlign(Element element, Context row) {
        String configured = resolvePlain(element.align(), row).trim().toLowerCase(Locale.ROOT);
        if (configured.equals("right") || configured.equals("center") || configured.equals("left")) return configured;
        Object rowAlign = row.variable("row.align");
        if (rowAlign != null) {
            String value = rowAlign.toString().trim().toLowerCase(Locale.ROOT);
            if (value.equals("right") || value.equals("center") || value.equals("left")) return value;
        }
        Object outgoing = row.variable("row.self");
        if (outgoing == null) outgoing = row.variable("row.outgoing");
        if (outgoing != null && Boolean.parseBoolean(outgoing.toString())) return "right";
        return "left";
    }

    private boolean nineSlice(LineComposer frame, boolean grid, String id, int x, int y,
                              int width, int height, ClickEvent<?> click) {
        if (grid || width < 16 || height < 16 || id.isBlank() || glyphs.find(id + "/top-left", y) == null) return false;
        int[] xs = slicePositions(x, width, 8);
        int[] ys = slicePositions(y, height, 8);
        for (int row = 0; row < ys.length; row++) {
            int tileY = ys[row];
            String band = row == 0 ? "top" : row == ys.length - 1 ? "bottom" : "middle";
            var left = glyphs.find(id + "/" + band + "-left", tileY);
            var center = glyphs.find(id + "/" + band + "-center", tileY);
            var right = glyphs.find(id + "/" + band + "-right", tileY);
            drawTile(frame, xs[0], left, click);
            for (int column = 1; column < xs.length - 1; column++) drawTile(frame, xs[column], center, click);
            drawTile(frame, xs[xs.length - 1], right, click);
        }
        return true;
    }

    private static int[] slicePositions(int start, int length, int tile) {
        if (length <= tile * 2) return new int[]{start, start + length - tile};
        int innerSpan = length - tile * 2;
        int middleCount = (innerSpan + tile - 1) / tile;
        int[] positions = new int[middleCount + 2];
        positions[0] = start;
        for (int i = 0; i < middleCount; i++) {
            positions[i + 1] = start + tile + i * tile;
        }
        positions[positions.length - 1] = start + length - tile;
        return positions;
    }

    private static void drawTile(LineComposer frame, int x, GlyphBridge.Glyph tile, ClickEvent<?> click) {
        if (tile != null && tile.advance() == 8) {
            Component comp = tile.component().decoration(TextDecoration.BOLD, false);
            if (click != null) comp = comp.clickEvent(click);
            frame.draw(x, 0, comp, 8);
        }
    }

    private void hitArea(LineComposer frame, boolean grid, int x, int y, int width, int height, ClickEvent<?> click) {
        if (click == null || width < 8 || height < 8) return;
        int[] xs = slicePositions(x, Math.max(8, width), 8);
        int[] ys = slicePositions(y, Math.max(8, height), 8);
        for (int tileY : ys) {
            var hit = glyphs.find("hit", grid ? tileY / 9 * 9 : tileY);
            if (hit == null) return;
            Component comp = hit.component().decoration(TextDecoration.BOLD, false).clickEvent(click);
            int line = grid ? tileY / 9 : 0;
            for (int tileX : xs) {
                frame.draw(tileX, line, comp, hit.advance());
            }
        }
    }

    private boolean glyph(LineComposer frame, boolean grid, String id, int x, int y, int width, ClickEvent<?> click) {
        if (id.isBlank()) return false;
        if (grid) y = y / 9 * 9;
        var glyph = glyphs.find(id, y);
        if (glyph != null && glyph.advance() <= width) {
            Component comp = glyph.component().decoration(TextDecoration.BOLD, false);
            if (click != null) comp = comp.clickEvent(click);
            frame.draw(x, grid ? y / 9 : 0, comp, glyph.advance());
            return true;
        }
        return false;
    }

    private void text(LineComposer frame, boolean grid, Component text, int x, int y, int width, int height,
                      ClickEvent<?> click, String align) {
        List<Component> lines = metrics.wrapStyled(text, width);
        drawLines(frame, grid, lines, x, y, width, height, click, align);
    }

    private void drawLines(LineComposer frame, boolean grid, List<Component> lines, int x, int y,
                           int width, int height, ClickEvent<?> click, String align) {
        int line = 0;
        for (Component value : lines) {
            if (line * 9 >= height) break;
            Component styled = shifted(click == null ? value : value.clickEvent(click), grid, y % 9);
            int lineWidth = metrics.width(styled);
            int drawX = switch (align == null ? "" : align.trim().toLowerCase(Locale.ROOT)) {
                case "center" -> x + Math.max(0, (width - lineWidth) / 2);
                case "right" -> x + Math.max(0, width - lineWidth);
                default -> x;
            };
            frame.draw(drawX, y / 9 + line++, styled, lineWidth);
        }
    }

    private Component shifted(Component component, boolean grid, int ascent) {
        return grid ? component : component.font(textFonts.get(Math.clamp(ascent, 0, textFonts.size() - 1)));
    }

    private static String resolvePlain(DialogTemplate template, Context context) {
        if (template == null || template.raw().isEmpty()) return "";
        return context == null ? template.raw() : context.plain(template);
    }

    private String bitmap(String source, Context context) {
        if (source == null || source.isEmpty()) return "";
        if (source.indexOf('{') >= 0 && context != null) {
            if (source.startsWith("{") && source.endsWith("}") && source.indexOf('{', 1) < 0) {
                Object value = context.variable(source.substring(1, source.length() - 1));
                return value == null ? "" : value.toString();
            }
            if (glyphTemplates.size() >= 512) glyphTemplates.clear();
            DialogTemplate tpl = glyphTemplates.computeIfAbsent(source, DialogTemplate::new);
            return context.plain(tpl);
        }
        return source;
    }

    private static double progress(String value) {
        try {
            double parsed = Double.parseDouble(value);
            return Double.isFinite(parsed) ? Math.clamp(parsed, 0.0, 1.0) : 0.0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
