package com.aether.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Plugin-isolated semantic text theme eliminating global mutable {@code AetherText.setPalette(...)}
 * cross-plugin pollution. Each theme maintains its own monotonic epoch and locale-cached {@link MiniMessage}
 * instances so precompiled templates invalidate cleanly when a single plugin reloads its palette.
 */
public final class PluginTextTheme {

    private final String ownerId;
    private final AtomicLong epoch = new AtomicLong(1L);
    private volatile ThemePalette palette;
    private volatile MiniMessage defaultMiniMessage;
    private volatile MiniMessage zhMiniMessage;
    private final ConcurrentHashMap<String, MiniMessage> localeCache = new ConcurrentHashMap<>();

    public PluginTextTheme(String ownerId, ThemePalette initialPalette) {
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        ThemePalette safe = initialPalette != null ? initialPalette : ThemePalette.DEFAULT;
        this.palette = safe;
        this.defaultMiniMessage = AetherText.buildMiniMessage(safe, Locale.US);
        this.zhMiniMessage = AetherText.buildMiniMessage(safe, Locale.SIMPLIFIED_CHINESE);
    }

    public static PluginTextTheme defaults(String ownerId) {
        return new PluginTextTheme(ownerId, ThemePalette.DEFAULT);
    }

    public String ownerId() {
        return ownerId;
    }

    public ThemePalette palette() {
        return palette;
    }

    public long epoch() {
        return epoch.get();
    }

    public MiniMessage miniMessage() {
        return defaultMiniMessage;
    }

    public MiniMessage miniMessage(@Nullable Locale locale) {
        if (locale == null) return defaultMiniMessage;
        String lang = locale.getLanguage();
        if ("zh".equalsIgnoreCase(lang)) return zhMiniMessage;
        if ("en".equalsIgnoreCase(lang) || lang.isEmpty()) return defaultMiniMessage;
        return localeCache.computeIfAbsent(lang.toLowerCase(Locale.ROOT),
                _ -> AetherText.buildMiniMessage(palette, locale));
    }

    public void updatePalette(ThemePalette next) {
        ThemePalette safe = next != null ? next : ThemePalette.DEFAULT;
        if (safe.equals(this.palette)) {
            return;
        }
        this.palette = safe;
        this.defaultMiniMessage = AetherText.buildMiniMessage(safe, Locale.US);
        this.zhMiniMessage = AetherText.buildMiniMessage(safe, Locale.SIMPLIFIED_CHINESE);
        this.localeCache.clear();
        this.epoch.incrementAndGet();
    }

    public Component parse(String raw, TagResolver... resolvers) {
        return parse(null, raw, resolvers);
    }

    public Component parse(@Nullable Locale locale, String raw, TagResolver... resolvers) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        MiniMessage mm = miniMessage(locale);
        if (resolvers == null || resolvers.length == 0) {
            return mm.deserialize(raw);
        }
        return mm.deserialize(raw, TagResolver.resolver(resolvers));
    }
}
