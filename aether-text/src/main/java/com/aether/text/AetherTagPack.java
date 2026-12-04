package com.aether.text;

import com.aether.common.format.NumberFormatUtil;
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
 * Shared design-system MiniMessage tag pack providing:
 * <ul>
 *   <li>Theme color tags: {@code <primary>}, {@code <accent>}, {@code <ok>}, {@code <warn>},
 *       {@code <err>}, {@code <muted>}, {@code <cmd>}</li>
 *   <li>Injection-safe interactive button tags: {@code <btn_run:'cmd':'hover'>label</btn_run>},
 *       {@code <btn_suggest:'cmd':'hover'>label</btn_suggest>},
 *       {@code <btn_copy:'value':'hover'>label</btn_copy>}</li>
 *   <li>Locale-aware value formatters: {@code <bool:true>}, {@code <time:90s>},
 *       {@code <num:125000>}, {@code <bar:0.65:10>}</li>
 * </ul>
 */
public final class AetherTagPack {

    private AetherTagPack() {
    }

    public static TagResolver build(ThemePalette palette, @Nullable Locale locale) {
        Objects.requireNonNull(palette, "palette");
        boolean zh = isChinese(locale);
        return TagResolver.builder()
                .tag("primary", Tag.styling(palette.primary()))
                .tag("accent", Tag.styling(palette.accent()))
                .tag("ok", Tag.styling(palette.ok()))
                .tag("warn", Tag.styling(palette.warn()))
                .tag("err", Tag.styling(palette.err()))
                .tag("muted", Tag.styling(palette.muted()))
                .tag("cmd", Tag.styling(palette.cmd()))
                .tag("btn_run", (args, ctx) -> buildButton(ClickEvent.Action.RUN_COMMAND, args, ctx))
                .tag("btn_suggest", (args, ctx) -> buildButton(ClickEvent.Action.SUGGEST_COMMAND, args, ctx))
                .tag("btn_copy", (args, ctx) -> buildButton(ClickEvent.Action.COPY_TO_CLIPBOARD, args, ctx))
                .tag("bool", (args, ctx) -> resolveBool(args, palette, zh))
                .tag("time", (args, ctx) -> resolveTime(args, zh))
                .tag("num", (args, ctx) -> resolveNumber(args))
                .tag("bar", (args, ctx) -> resolveProgressBar(args, palette))
                .build();
    }

    private static @Nullable Tag buildButton(
            ClickEvent.Action action,
            ArgumentQueue args,
            net.kyori.adventure.text.minimessage.Context ctx
    ) {
        if (!args.hasNext()) {
            return null;
        }
        String rawValue = args.pop().value();
        String value = rawValue.indexOf('<') >= 0 ? SafeMiniMessage.plainText(ctx.deserialize(rawValue)) : rawValue;
        String hoverRaw = args.hasNext() ? args.pop().value() : null;
        ClickEvent click = switch (action) {
            case RUN_COMMAND -> ClickEvent.runCommand(value);
            case SUGGEST_COMMAND -> ClickEvent.suggestCommand(value);
            case COPY_TO_CLIPBOARD -> ClickEvent.copyToClipboard(value);
            default -> null;
        };
        if (click == null) {
            return null;
        }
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

    private static @Nullable Tag resolveBool(ArgumentQueue args, ThemePalette palette, boolean zh) {
        if (!args.hasNext()) {
            return null;
        }
        String raw = args.pop().value().trim().toLowerCase(Locale.ROOT);
        boolean truthy = "true".equals(raw) || "yes".equals(raw) || "on".equals(raw) || "1".equals(raw);
        String label = truthy ? (zh ? "已启用" : "Enabled") : (zh ? "已禁用" : "Disabled");
        return Tag.selfClosingInserting(Component.text(label, truthy ? palette.ok() : palette.err()));
    }

    private static @Nullable Tag resolveTime(ArgumentQueue args, boolean zh) {
        if (!args.hasNext()) {
            return null;
        }
        String raw = args.pop().value().trim();
        long seconds = parseDurationSeconds(raw);
        if (seconds < 0L) {
            return Tag.selfClosingInserting(Component.text(raw));
        }
        return Tag.selfClosingInserting(Component.text(formatDuration(seconds, zh)));
    }

    private static @Nullable Tag resolveNumber(ArgumentQueue args) {
        if (!args.hasNext()) {
            return null;
        }
        String raw = args.pop().value().trim();
        try {
            double val = Double.parseDouble(raw);
            return Tag.selfClosingInserting(Component.text(NumberFormatUtil.formatCompact(val)));
        } catch (NumberFormatException ignored) {
            return Tag.selfClosingInserting(Component.text(raw));
        }
    }

    private static @Nullable Tag resolveProgressBar(ArgumentQueue args, ThemePalette palette) {
        if (!args.hasNext()) {
            return null;
        }
        double ratio;
        try {
            ratio = Double.parseDouble(args.pop().value().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
        int width = 10;
        if (args.hasNext()) {
            try {
                width = Math.max(2, Math.min(40, Integer.parseInt(args.pop().value().trim())));
            } catch (NumberFormatException ignored) {
            }
        }
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        int filled = (int) Math.round(clamped * width);
        String filledPart = "█".repeat(filled);
        String emptyPart = "░".repeat(width - filled);
        Component comp = Component.empty()
                .append(Component.text(filledPart, palette.ok()))
                .append(Component.text(emptyPart, palette.muted()));
        return Tag.selfClosingInserting(comp);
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

    private static boolean isChinese(@Nullable Locale locale) {
        return locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
    }
}
