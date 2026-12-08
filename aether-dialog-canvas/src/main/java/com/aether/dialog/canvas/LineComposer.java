package com.aether.dialog.canvas;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;

public final class LineComposer {
    private static final TextReplacementConfig STRIP_NEWLINES = TextReplacementConfig.builder()
            .match(Pattern.compile("[\\r\\n]+"))
            .replacement(" ")
            .build();
    private final SpaceFont spacing;
    private final int width;
    private final List<Line> lines;

    private static final class Line {
        final net.kyori.adventure.text.TextComponent.Builder text = Component.text();
        int x;
    }

    public LineComposer(int width, int height, SpaceFont spacing) {
        if (width < 1 || width > 1016 || height < 1 || height > 1024) {
            throw new IllegalArgumentException("Canvas size must fit the 1016×1024 viewport");
        }
        this.width = width;
        this.spacing = spacing;
        lines = new ArrayList<>((height + 8) / 9);
        for (int y = 0; y < height; y += 9) lines.add(new Line());
    }

    public void draw(int x, int line, Component content, int advance) {
        if (line < 0 || line >= lines.size() || x < 0 || x >= width || advance < 0 || advance > width - x) return;
        Line target = lines.get(line);
        Component safe = content.replaceText(STRIP_NEWLINES);
        target.text.append(spacing.move(x - target.x)).append(safe);
        target.x = x + advance;
    }

    public Component compose() {
        var content = Component.text();
        for (int index = 0; index < lines.size(); index++) {
            if (index > 0) content.append(Component.newline());
            var line = lines.get(index);
            content.append(line.text.build()).append(spacing.move(width - line.x));
        }
        return content.build();
    }
}
