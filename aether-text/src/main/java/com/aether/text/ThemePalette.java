package com.aether.text;

import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.jetbrains.annotations.Nullable;

/**
 * Immutable semantic color palette exposed as first-class MiniMessage tags
 * ({@code <primary>}, {@code <accent>}, {@code <ok>}, {@code <warn>}, {@code <err>},
 * {@code <muted>}, {@code <cmd>}) so server owners can re-skin commands, help pages, and menus
 * from one place.
 */
public record ThemePalette(
        TextColor primary,
        TextColor accent,
        TextColor ok,
        TextColor warn,
        TextColor err,
        TextColor muted,
        TextColor cmd
) {
    public static final ThemePalette DEFAULT = new ThemePalette(
            TextColor.color(0x38BDF8), // sky blue
            TextColor.color(0x5EEAD4), // teal mint
            TextColor.color(0x4ADE80), // emerald green
            TextColor.color(0xFACC15), // amber yellow
            TextColor.color(0xF87171), // coral red
            TextColor.color(0x94A3B8), // slate muted
            TextColor.color(0xFDE047)  // bright command highlight
    );

    public ThemePalette {
        primary = primary != null ? primary : DEFAULT.primary;
        accent = accent != null ? accent : DEFAULT.accent;
        ok = ok != null ? ok : DEFAULT.ok;
        warn = warn != null ? warn : DEFAULT.warn;
        err = err != null ? err : DEFAULT.err;
        muted = muted != null ? muted : DEFAULT.muted;
        cmd = cmd != null ? cmd : DEFAULT.cmd;
    }

    public static TextColor parseColor(@Nullable String raw, TextColor fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String s = raw.trim();
        if (s.startsWith("#")) {
            TextColor hex = TextColor.fromHexString(s);
            return hex != null ? hex : fallback;
        }
        NamedTextColor named = NamedTextColor.NAMES.value(s.toLowerCase(java.util.Locale.ROOT));
        return named != null ? named : fallback;
    }
}
