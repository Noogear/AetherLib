package com.aether.dialog.canvas;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ObjectComponent;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class PixelWidthMetrics {
    public static final int OBJECT_GLYPH_ADVANCE = 9;
    private static final String NARROW = "!:;.,i|'\u0060";

    private sealed interface Run permits TextRun, AtomicRun {}
    private record TextRun(String text, Style style, boolean bold) implements Run {}
    private record AtomicRun(Component component, int width) implements Run {}

    public int width(Component text) { return componentWidth(text, false); }

    public List<Component> wrapStyled(Component component, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Canvas wrap width must be positive");
        List<Run> runs = new ArrayList<>();
        collectRuns(component, Style.empty(), runs);
        List<Component> lines = new ArrayList<>();
        var currentLine = Component.text();
        int lineWidth = 0;
        for (Run run : runs) {
            switch (run) {
                case AtomicRun atomic -> {
                    if (lineWidth > 0 && lineWidth + atomic.width() > limit) {
                        lines.add(currentLine.build());
                        currentLine = Component.text();
                        lineWidth = 0;
                    }
                    currentLine.append(atomic.component());
                    lineWidth += atomic.width();
                }
                case TextRun textRun -> {
                    String text = textRun.text();
                    int start = 0;
                    for (int index = 0; index < text.length();) {
                        int point = text.codePointAt(index);
                        int next = index + Character.charCount(point);
                        if (point == '\n' || point == '\r') {
                            if (index > start) currentLine.append(Component.text(text.substring(start, index), textRun.style()));
                            lines.add(currentLine.build());
                            currentLine = Component.text();
                            lineWidth = 0;
                            start = next;
                        } else {
                            int adv = advance(point) + (textRun.bold() && point != ' ' ? 1 : 0);
                            if (lineWidth > 0 && lineWidth + adv > limit) {
                                if (index > start) currentLine.append(Component.text(text.substring(start, index), textRun.style()));
                                lines.add(currentLine.build());
                                currentLine = Component.text();
                                lineWidth = 0;
                                start = index;
                            }
                            lineWidth += adv;
                        }
                        index = next;
                    }
                    if (start < text.length()) {
                        currentLine.append(Component.text(text.substring(start), textRun.style()));
                    }
                }
            }
        }
        lines.add(currentLine.build());
        return List.copyOf(lines);
    }

    private void collectRuns(Component component, Style inherited, List<Run> out) {
        Style merged = component.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        boolean bold = merged.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
        if (component instanceof ObjectComponent obj) {
            out.add(new AtomicRun(obj.children(List.of()).style(merged), OBJECT_GLYPH_ADVANCE));
        } else if (component instanceof TextComponent literal) {
            if (!literal.content().isEmpty()) {
                out.add(new TextRun(literal.content(), merged, bold));
            }
        } else {
            Component self = component.children(List.of()).style(merged);
            String plain = PlainTextComponentSerializer.plainText().serialize(self);
            int est = plain.isEmpty() ? OBJECT_GLYPH_ADVANCE : stringWidth(plain, bold);
            out.add(new AtomicRun(self, est));
        }
        for (Component child : component.children()) collectRuns(child, merged, out);
    }

    private int componentWidth(Component text, boolean inheritedBold) {
        var own = text.decoration(TextDecoration.BOLD);
        boolean bold = own == TextDecoration.State.NOT_SET ? inheritedBold : own == TextDecoration.State.TRUE;
        int width;
        if (text instanceof ObjectComponent) {
            width = OBJECT_GLYPH_ADVANCE;
        } else if (text instanceof TextComponent literal) {
            width = stringWidth(literal.content(), bold);
        } else {
            String plain = PlainTextComponentSerializer.plainText().serialize(text.children(List.of()));
            width = plain.isEmpty() ? 0 : stringWidth(plain, bold);
        }
        for (var child : text.children()) width += componentWidth(child, bold);
        return width;
    }

    private int stringWidth(String value, boolean bold) {
        int sum = 0;
        for (int i = 0, n = value.length(); i < n;) {
            int point = value.codePointAt(i);
            sum += advance(point) + (bold && point != ' ' ? 1 : 0);
            i += Character.charCount(point);
        }
        return sum;
    }

    public List<String> wrap(String value, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Canvas wrap width must be positive");
        List<String> lines = new ArrayList<>();
        int start = 0;
        int width = 0;
        for (int index = 0; index < value.length();) {
            int point = value.codePointAt(index);
            int next = index + Character.charCount(point);
            int advance = advance(point);
            if (point == '\n' || point == '\r') {
                lines.add(value.substring(start, index));
                start = next;
                width = 0;
            } else {
                if (index > start && width + advance > limit) {
                    lines.add(value.substring(start, index));
                    start = index;
                    width = 0;
                }
                width += advance;
            }
            index = next;
        }
        lines.add(value.substring(start));
        return List.copyOf(lines);
    }

    private static int advance(int point) {
        if (point == ' ') return 4;
        if (point == '\n' || point == '\r' || Character.getType(point) == Character.NON_SPACING_MARK) return 0;
        if (NARROW.indexOf(point) >= 0) return 2;
        if (point == 'l' || point == '"') return 3;
        if ("()[]{}tI*<>".indexOf(point) >= 0) return 4;
        if (point == 'f' || point == 'k') return 5;
        if (point == '@' || point == '~') return 7;
        if (point >= 0x2E80) return 9;
        return 6;
    }
}
