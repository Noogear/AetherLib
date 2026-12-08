package com.aether.dialog.canvas;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class PixelWidthMetrics {
    private static final String NARROW = "!:;.,i|'\u0060";

    private record Run(String text, Style style, boolean bold) {}

    public int width(Component text) { return componentWidth(text, false); }

    public List<Component> wrapStyled(Component component, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Canvas wrap width must be positive");
        List<Run> runs = new ArrayList<>();
        collectRuns(component, Style.empty(), runs);
        List<Component> lines = new ArrayList<>();
        var currentLine = Component.text();
        int lineWidth = 0;
        for (Run run : runs) {
            String text = run.text();
            int start = 0;
            for (int index = 0; index < text.length();) {
                int point = text.codePointAt(index);
                int next = index + Character.charCount(point);
                if (point == '\n' || point == '\r') {
                    if (index > start) currentLine.append(Component.text(text.substring(start, index), run.style()));
                    lines.add(currentLine.build());
                    currentLine = Component.text();
                    lineWidth = 0;
                    start = next;
                } else {
                    int adv = advance(point) + (run.bold() && point != ' ' ? 1 : 0);
                    if (lineWidth > 0 && lineWidth + adv > limit) {
                        if (index > start) currentLine.append(Component.text(text.substring(start, index), run.style()));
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
                currentLine.append(Component.text(text.substring(start), run.style()));
            }
        }
        lines.add(currentLine.build());
        return List.copyOf(lines);
    }

    private static void collectRuns(Component component, Style inherited, List<Run> out) {
        Style merged = component.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        boolean bold = merged.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
        String own = component instanceof TextComponent literal ? literal.content()
                : PlainTextComponentSerializer.plainText().serialize(component.children(List.of()));
        if (!own.isEmpty()) out.add(new Run(own, merged, bold));
        for (Component child : component.children()) collectRuns(child, merged, out);
    }

    private int componentWidth(Component text, boolean inheritedBold) {
        var own = text.decoration(TextDecoration.BOLD);
        boolean bold = own == TextDecoration.State.NOT_SET ? inheritedBold : own == TextDecoration.State.TRUE;
        int width = text instanceof TextComponent literal ? stringWidth(literal.content(), bold)
                : stringWidth(PlainTextComponentSerializer.plainText().serialize(text.children(List.of())), bold);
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
        if ((point >= 0x2E80 && point <= 0x9FFF)
                || (point >= 0xAC00 && point <= 0xD7AF)
                || (point >= 0xFF00 && point <= 0xFFEF)
                || (point >= 0x1F000 && point <= 0x1FAFF)
                || (point >= 0x20000 && point <= 0x2FA1F)) return 9;
        return 6;
    }
}
