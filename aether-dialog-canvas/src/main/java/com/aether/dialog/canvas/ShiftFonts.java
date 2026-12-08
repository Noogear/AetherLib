package com.aether.dialog.canvas;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import net.kyori.adventure.key.Key;

public final class ShiftFonts {
    public record Cell(int x, int y, BufferedImage image) {}

    public static List<Cell> split(BufferedImage image) {
        List<Cell> cells = new ArrayList<>();
        for (int y = 0; y < image.getHeight(); y += 128) {
            for (int x = 0; x < image.getWidth(); x += 128) {
                int width = Math.min(128, image.getWidth() - x);
                int height = Math.min(128, image.getHeight() - y);
                var cell = new BufferedImage(width, Math.max(8, height), BufferedImage.TYPE_INT_ARGB);
                cell.setRGB(0, 0, width, height, image.getRGB(x, y, width, height, null, 0, width), 0, width);
                cells.add(new Cell(x, y, cell));
            }
        }
        return List.copyOf(cells);
    }

    public static void register(Map<String, byte[]> files, Key atlas, String prefix, int offsets,
                                int cellHeight, List<String> rows, BufferedImage image) throws IOException {
        register(files, atlas, atlas.namespace(), prefix, offsets, cellHeight, rows, image);
    }

    public static void register(Map<String, byte[]> files, Key atlas, String fontNamespace, String prefix, int offsets,
                                int cellHeight, List<String> rows, BufferedImage image) throws IOException {
        if (!prefix.matches("[a-z0-9_]+") || offsets < 1 || offsets > 1024 || cellHeight < 8 || cellHeight > 128
                || rows.isEmpty() || image.getHeight() != rows.size() * cellHeight) {
            throw new IllegalArgumentException("Invalid bitmap font layout");
        }
        int columns = rows.getFirst().codePointCount(0, rows.getFirst().length());
        if (columns < 1 || image.getWidth() % columns != 0 || image.getWidth() / columns > 128
                || rows.stream().anyMatch(row -> row.codePointCount(0, row.length()) != columns
                || row.codePoints().anyMatch(cp -> cp < 32 || cp == '"' || cp == '\\'))) {
            throw new IllegalArgumentException("Invalid bitmap font rows");
        }
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", png);
        files.put("assets/" + atlas.namespace() + "/textures/" + atlas.value(), png.toByteArray());
        String chars = String.join("\",\"", rows);
        for (int offset = 0; offset < offsets; offset++) {
            String json = "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"" + atlas.asString()
                    + "\",\"ascent\":" + (7 - offset) + ",\"height\":" + cellHeight + ",\"chars\":[\"" + chars + "\"]}]}";
            files.put("assets/" + fontNamespace + "/font/" + prefix + offset + ".json", json.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void registerTextShiftFonts(Map<String, byte[]> files, String namespace) {
        registerTextShiftFonts(files, namespace, null, 11.0f, 2.0f);
    }

    /**
     * Generates {@code t0..t8} vertical shift fonts. When {@code ttfFont} is supplied (e.g. a bundled
     * CJK/Unicode TTF resource pack font like {@code my_pack:cjk.ttf}), every Unicode code point—including
     * CJK—receives exact sub-row {@code shift: [0, -offset]} positioning; otherwise ASCII uses shifted
     * bitmap glyphs and non-ASCII falls back to {@code minecraft:default}.
     */
    public static void registerTextShiftFonts(Map<String, byte[]> files, String namespace,
                                              Key ttfFont, float ttfSize, float ttfOversample) {
        String asciiChars = "[\"\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\","
                + "\"\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\\u0000\","
                + "\" !\\\"#$%&'()*+,-./\","
                + "\"0123456789:;<=>?\","
                + "\"@ABCDEFGHIJKLMNO\","
                + "\"PQRSTUVWXYZ[\\\\]^_\","
                + "\"`abcdefghijklmno\","
                + "\"pqrstuvwxyz{|}~\\u0000\"]";
        for (int offset = 0; offset <= 8; offset++) {
            StringBuilder providers = new StringBuilder();
            providers.append("{\"providers\":[");
            providers.append("{\"type\":\"bitmap\",\"file\":\"minecraft:font/ascii.png\",\"ascent\":").append(7 - offset)
                    .append(",\"height\":8,\"chars\":").append(asciiChars).append("},");
            if (ttfFont != null) {
                providers.append("{\"type\":\"ttf\",\"file\":\"").append(ttfFont.asString())
                        .append("\",\"shift\":[0,").append(-offset)
                        .append("],\"size\":").append(ttfSize)
                        .append(",\"oversample\":").append(ttfOversample).append("},");
            }
            providers.append("{\"type\":\"reference\",\"id\":\"minecraft:default\"}]}");
            files.put("assets/" + namespace + "/font/t" + offset + ".json",
                    providers.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void registerHitBlock(Map<String, byte[]> files, String namespace, int offsets) throws IOException {
        var hit = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                hit.setRGB(x, y, 0x01FFFFFF);
            }
        }
        register(files, Key.key(namespace, "font/hit8.png"), namespace, "hit", Math.clamp(offsets, 1, 1024),
                8, List.of("\uE000"), hit);
    }

    private ShiftFonts() {}
}
