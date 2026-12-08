package com.aether.dialog.canvas;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.key.Key;

public record NineSliceSheet(BufferedImage source, int left, int top, int right, int bottom) {
    private static final String[] NAMES = {
            "top-left", "top-center", "top-right",
            "middle-left", "middle-center", "middle-right",
            "bottom-left", "bottom-center", "bottom-right"
    };

    public NineSliceSheet {
        if (left < 0 || right < 0 || top < 0 || bottom < 0
                || left + right >= source.getWidth() || top + bottom >= source.getHeight()) {
            throw new IllegalArgumentException("Invalid nine-slice margins");
        }
    }

    public Map<String, BufferedImage> sliceTiles(int tileSize) {
        if (tileSize < 8 || tileSize > 128) throw new IllegalArgumentException("Invalid tile size " + tileSize);
        int[] sx = {0, left, source.getWidth() - right, source.getWidth()};
        int[] sy = {0, top, source.getHeight() - bottom, source.getHeight()};
        Map<String, BufferedImage> tiles = new LinkedHashMap<>();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                var tile = new BufferedImage(tileSize, tileSize, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = tile.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g.drawImage(source, 0, 0, tileSize, tileSize, sx[col], sy[row], sx[col + 1], sy[row + 1], null);
                } finally {
                    g.dispose();
                }
                tiles.put(NAMES[row * 3 + col], tile);
            }
        }
        return Map.copyOf(tiles);
    }

    public Map<String, String> registerAsShiftAtlas(Map<String, byte[]> files, String namespace, String prefix,
                                                    int offsets) throws IOException {
        var tiles = sliceTiles(8);
        var atlas = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = atlas.createGraphics();
        Map<String, String> glyphChars = new LinkedHashMap<>();
        try {
            int idx = 0;
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    String name = NAMES[idx];
                    g.drawImage(tiles.get(name), col * 8, row * 8, null);
                    glyphChars.put(name, Character.toString((char) ('\uE200' + idx)));
                    idx++;
                }
            }
        } finally {
            g.dispose();
        }
        List<String> rows = List.of("\uE200\uE201\uE202", "\uE203\uE204\uE205", "\uE206\uE207\uE208");
        ShiftFonts.register(files, Key.key(namespace, "font/" + prefix + "_9slice.png"), namespace,
                prefix + "_", offsets, 8, rows, atlas);
        return Map.copyOf(glyphChars);
    }

    public BufferedImage resize(int width, int height) {
        if (width <= left + right || height <= top + bottom || width > 1016 || height > 1024) {
            throw new IllegalArgumentException("Nine-slice dimensions exceed the canvas or leave no center");
        }
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] sx = {0, left, source.getWidth() - right, source.getWidth()};
        int[] sy = {0, top, source.getHeight() - bottom, source.getHeight()};
        int[] dx = {0, left, width - right, width};
        int[] dy = {0, top, height - bottom, height};
        Graphics2D paint = result.createGraphics();
        try {
            paint.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            for (int y = 0; y < 3; y++) {
                for (int x = 0; x < 3; x++) {
                    paint.drawImage(source, dx[x], dy[y], dx[x + 1], dy[y + 1],
                            sx[x], sy[y], sx[x + 1], sy[y + 1], null);
                }
            }
        } finally {
            paint.dispose();
        }
        return result;
    }
}
