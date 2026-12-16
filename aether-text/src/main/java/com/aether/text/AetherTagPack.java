package com.aether.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * Shared design-system MiniMessage tag pack providing semantic theme colors
 * ({@code <primary>}, {@code <accent>}, {@code <ok>}, {@code <warn>}, {@code <err>},
 * {@code <muted>}, {@code <cmd>}) and interactive button shorthands
 * ({@code <btn_run>}, {@code <btn_suggest>}, {@code <btn_copy>}).
 */
public final class AetherTagPack {

    private AetherTagPack() {
    }

    public static TagResolver build(ThemePalette palette, @Nullable Locale locale) {
        Objects.requireNonNull(palette, "palette");
        return TagResolver.builder()
                .tag("primary", Tag.styling(palette.primary()))
                .tag("accent", Tag.styling(palette.accent()))
                .tag("ok", Tag.styling(palette.ok()))
                .tag("warn", Tag.styling(palette.warn()))
                .tag("err", Tag.styling(palette.err()))
                .tag("muted", Tag.styling(palette.muted()))
                .tag("cmd", Tag.styling(palette.cmd()))
                .tag("btn_run", (args, ctx) -> buildButton(ClickEvent::runCommand, args, ctx))
                .tag("btn_suggest", (args, ctx) -> buildButton(ClickEvent::suggestCommand, args, ctx))
                .tag("btn_copy", (args, ctx) -> buildButton(ClickEvent::copyToClipboard, args, ctx))
                .build();
    }

    private static @Nullable Tag buildButton(
            java.util.function.Function<String, ClickEvent> action,
            ArgumentQueue args,
            net.kyori.adventure.text.minimessage.Context ctx
    ) {
        if (!args.hasNext()) {
            return null;
        }
        String rawValue = args.pop().value();
        String value = rawValue.indexOf('<') >= 0 ? SafeMiniMessage.plainText(ctx.deserialize(rawValue)) : rawValue;
        String hoverRaw = args.hasNext() ? args.pop().value() : null;
        ClickEvent click = action.apply(value);
        Component hoverComp = (hoverRaw != null && !hoverRaw.isEmpty())
                ? ctx.deserialize(hoverRaw)
                : null;
        return Tag.styling(builder -> {
            builder.clickEvent(click);
            if (hoverComp != null) {
                builder.hoverEvent(HoverEvent.showText(hoverComp));
            }
        });
    }

    public static long parseDurationSeconds(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException ignored) {
        }
        long total = 0L;
        long current = 0L;
        boolean hasDigit = false;
        boolean matchedAny = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                current = current * 10L + (c - '0');
                hasDigit = true;
            } else if (hasDigit) {
                long mult = switch (c) {
                    case 's' -> 1L;
                    case 'm' -> 60L;
                    case 'h' -> 3600L;
                    case 'd' -> 86400L;
                    default -> -1L;
                };
                if (mult < 0L) {
                    return -1L;
                }
                total += current * mult;
                current = 0L;
                hasDigit = false;
                matchedAny = true;
            } else {
                return -1L;
            }
        }
        if (hasDigit) {
            total += current;
            matchedAny = true;
        }
        return matchedAny ? total : -1L;
    }

    public static String formatDuration(long totalSeconds, boolean zh) {
        if (totalSeconds <= 0L) {
            return zh ? "0秒" : "0s";
        }
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        long mins = (totalSeconds % 3600L) / 60L;
        long secs = totalSeconds % 60L;
        StringBuilder sb = new StringBuilder(16);
        if (days > 0) sb.append(days).append(zh ? "天" : "d ");
        if (hours > 0) sb.append(hours).append(zh ? "小时" : "h ");
        if (mins > 0) sb.append(mins).append(zh ? "分" : "m ");
        if (secs > 0 || sb.isEmpty()) sb.append(secs).append(zh ? "秒" : "s");
        return sb.toString().trim();
    }
}
