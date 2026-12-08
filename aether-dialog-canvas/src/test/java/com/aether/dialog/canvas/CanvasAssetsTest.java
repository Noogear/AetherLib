package com.aether.dialog.canvas;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CanvasAssetsTest {
    @TempDir Path directory;

    @Test void repeatsZipDeterministicallyAndGridWritesNothing() throws Exception {
        var assets = Map.of("assets/aether_dialog/font/space.json", SpaceFont.asset(),
                "pack.mcmeta", "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var zip = new PackSyncTarget(PackSyncTarget.Mode.PROVIDED_ZIP, directory.resolve("canvas.zip"));
        var first = zip.sync(assets);
        var second = zip.sync(assets);
        assertTrue(first.changed());
        assertFalse(second.changed());
        assertEquals(first.sha1(), second.sha1());
        assertEquals(first.fingerprint(), second.fingerprint());
        var unused = directory.resolve("unused");
        assertFalse(new PackSyncTarget(PackSyncTarget.Mode.GRID_SNAP_ONLY, unused).sync(assets).changed());
        assertFalse(Files.exists(unused));
        assertThrows(IllegalArgumentException.class,
                () -> zip.sync(Map.of("assets/aether_dialog/../../escape", new byte[0])));
    }

    @Test void clampsBitmapCellDimensionsAndWrapsCjkByCodePoint() {
        var cells = ShiftFonts.split(new BufferedImage(129, 130, BufferedImage.TYPE_INT_ARGB));
        assertEquals(4, cells.size());
        assertEquals(1, cells.getLast().image().getWidth());
        assertEquals(8, cells.getLast().image().getHeight());
        assertEquals(java.util.List.of("你好", "世界"), new PixelWidthMetrics().wrap("你好世界", 18));
    }

    @Test void panelTilingUsesFixedTilesAtEachRequestedPixelOffset() {
        var tiles = new java.util.HashSet<String>();
        var renderer = new CanvasBodyContributor((id, y) -> {
            tiles.add(id + "@" + y);
            return new com.aether.dialog.GlyphBridge.Glyph("x", SpaceFont.FONT, 8);
        }, SpaceFont.FONT);
        var panel = new CanvasBodyContributor.Element("panel", CanvasBodyContributor.Type.PANEL,
                new CanvasBodyContributor.Rect(0, 5, 32, 24), com.aether.dialog.DialogTemplate.EMPTY,
                "skin", "", com.aether.dialog.DialogTemplate.EMPTY, null, 8, false, java.util.List.of());
        renderer.compose(new CanvasBodyContributor.Layout(32, 30, false, java.util.List.of(panel)), null);
        assertTrue(tiles.contains("skin/top-left@5"));
        assertTrue(tiles.contains("skin/middle-center@13"));
        assertTrue(tiles.contains("skin/bottom-right@21"));
    }

    @Test void generatesTextShiftFontsHitBlockAndNineSliceAtlasWithCustomNamespace() throws Exception {
        var files = new java.util.LinkedHashMap<String, byte[]>();
        ShiftFonts.registerTextShiftFonts(files, "custom_ui");
        ShiftFonts.registerHitBlock(files, "custom_ui", 16);
        for (int i = 0; i <= 8; i++) {
            assertTrue(files.containsKey("assets/custom_ui/font/t" + i + ".json"), "Missing t" + i);
        }
        assertTrue(files.containsKey("assets/custom_ui/textures/font/hit8.png"));
        assertTrue(files.containsKey("assets/custom_ui/font/hit0.json"));
        assertTrue(files.containsKey("assets/custom_ui/font/hit15.json"));

        var sheet = new NineSliceSheet(new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB), 8, 8, 8, 8);
        var chars = sheet.registerAsShiftAtlas(files, "custom_ui", "panel", 4);
        assertEquals(9, chars.size());
        assertTrue(files.containsKey("assets/custom_ui/textures/font/panel_9slice.png"));
        assertTrue(files.containsKey("assets/custom_ui/font/panel_3.json"));

        var syncDir = directory.resolve("pack_root");
        var target = new PackSyncTarget(PackSyncTarget.Mode.CRAFT_ENGINE, syncDir, "custom_ui");
        assertTrue(target.sync(files).changed());
        assertTrue(Files.exists(syncDir.resolve("assets/custom_ui/font/t8.json")));
        files.remove("assets/custom_ui/font/panel_3.json");
        assertTrue(target.sync(files).changed());
        assertFalse(Files.exists(syncDir.resolve("assets/custom_ui/font/panel_3.json")), "Stale file should be pruned");
    }

    @Test void nonMultipleNineSliceStyledWrapAndLineNewlineSanitization() {
        var tiles = new java.util.HashSet<String>();
        var renderer = new CanvasBodyContributor((id, y) -> {
            tiles.add(id + "@" + y);
            return new com.aether.dialog.GlyphBridge.Glyph("x", SpaceFont.FONT, 8);
        }, SpaceFont.FONT);
        var panel = new CanvasBodyContributor.Element("panel", CanvasBodyContributor.Type.PANEL,
                new CanvasBodyContributor.Rect(0, 0, 106, 220), com.aether.dialog.DialogTemplate.EMPTY,
                "skin", "", com.aether.dialog.DialogTemplate.EMPTY, null, 8, false, java.util.List.of());
        renderer.compose(new CanvasBodyContributor.Layout(106, 220, false, java.util.List.of(panel)), null);
        assertTrue(tiles.contains("skin/bottom-right@212"), "Bottom-right tile must sit at height - 8 = 212");

        var styled = net.kyori.adventure.text.Component.text("你好世界", net.kyori.adventure.text.format.NamedTextColor.GOLD);
        var wrapped = new PixelWidthMetrics().wrapStyled(styled, 18);
        assertEquals(2, wrapped.size());
        assertEquals(net.kyori.adventure.text.format.NamedTextColor.GOLD, wrapped.getFirst().children().getFirst().color());

        var composer = new LineComposer(100, 18, new SpaceFont(SpaceFont.FONT));
        composer.draw(0, 0, net.kyori.adventure.text.Component.text("A\nB\r\nC"), 24);
        String rendered = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(composer.compose());
        assertEquals(2, rendered.split("\n", -1).length, "Embedded newlines must not add extra canvas rows");
    }

    @Test void parsesExternalGlyphsSupportsTtfShiftFontsAndRejectsTinyNineSliceTiles() {
        var ce = CanvasGlyphBridge.parseMiniMessageGlyph("<font:ce:icons>\uE001</font>", 12);
        assertNotNull(ce);
        assertEquals("\uE001", ce.value());
        assertEquals(net.kyori.adventure.key.Key.key("ce:icons"), ce.font());
        assertEquals(12, ce.advance());
        assertEquals("AB", CanvasGlyphBridge.flattenUnicodes(new char[]{'A', 'B'}));
        assertEquals("CD", CanvasGlyphBridge.flattenUnicodes(java.util.List.of("C", "D")));

        var files = new java.util.LinkedHashMap<String, byte[]>();
        ShiftFonts.registerTextShiftFonts(files, "cjk_ui", net.kyori.adventure.key.Key.key("cjk_ui:font.ttf"), 11.0f, 2.0f);
        String t3 = new String(files.get("assets/cjk_ui/font/t3.json"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(t3.contains("\"type\":\"ttf\""));
        assertTrue(t3.contains("\"shift\":[0,-3]"));

        var sheet = new NineSliceSheet(new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB), 8, 8, 8, 8);
        assertThrows(IllegalArgumentException.class, () -> sheet.sliceTiles(4));
        var schemas = com.aether.dialog.DialogSchemaRegistry.defaults();
        CanvasBodyContributor.registerSchemas(schemas);
        assertFalse(schemas.properties("body.canvas").isEmpty());
    }
}
