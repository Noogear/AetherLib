package com.aether.text;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Unified entry point and shared runtime configuration for {@code aether-text}:
 * holds the single global {@link ExternalPlaceholderBackend}, active {@link ThemePalette},
 * cached locale-aware {@link MiniMessage} instances equipped with {@link AetherTagPack},
 * and optional {@link Plugin} handle for Paper/Folia scheduled text effects (e.g. timed BossBars).
 */
public final class AetherText {

    private static volatile ThemePalette globalPalette = ThemePalette.DEFAULT;
    private static volatile @Nullable ExternalPlaceholderBackend externalPlaceholderBackend;
    private static volatile @Nullable Plugin defaultPlugin;

    private static volatile MiniMessage defaultMiniMessage = buildMiniMessage(ThemePalette.DEFAULT, Locale.US);
    private static volatile MiniMessage zhMiniMessage = buildMiniMessage(ThemePalette.DEFAULT, Locale.SIMPLIFIED_CHINESE);
    private static final ConcurrentHashMap<String, MiniMessage> LOCALE_CACHE = new ConcurrentHashMap<>();

    private AetherText() {
    }

    public static ThemePalette palette() {
        return globalPalette;
    }

    public static void setPalette(ThemePalette palette) {
        globalPalette = Objects.requireNonNull(palette, "palette");
        defaultMiniMessage = buildMiniMessage(globalPalette, Locale.US);
        zhMiniMessage = buildMiniMessage(globalPalette, Locale.SIMPLIFIED_CHINESE);
        LOCALE_CACHE.clear();
    }

    /**
     * Publishes this plugin's authoritative {@link ThemePalette} into Bukkit's {@link org.bukkit.plugin.ServicesManager}
     * (using relocation-safe hex array payload via {@link java.util.function.Supplier}) so sibling shadow-relocated
     * Aether plugins can synchronize one server-wide palette in a single call.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void publishGlobalPalette(Plugin owner, ThemePalette palette) {
        Objects.requireNonNull(owner, "owner");
        setPalette(palette);
        if (org.bukkit.Bukkit.getServer() == null) {
            return;
        }
        String[] hexes = new String[]{
                "aether:theme:v1",
                palette.primary().asHexString(),
                palette.accent().asHexString(),
                palette.ok().asHexString(),
                palette.warn().asHexString(),
                palette.err().asHexString(),
                palette.muted().asHexString(),
                palette.cmd().asHexString()
        };
        java.util.function.Supplier<String[]> provider = () -> hexes.clone();
        org.bukkit.plugin.ServicesManager sm = org.bukkit.Bukkit.getServicesManager();
        for (var reg : sm.getRegistrations(java.util.function.Supplier.class)) {
            if (reg.getPlugin() == owner) {
                try {
                    Object probe = reg.getProvider().get();
                    if (probe instanceof String[] arr && arr.length == 8 && "aether:theme:v1".equals(arr[0])) {
                        sm.unregister(java.util.function.Supplier.class, reg.getProvider());
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        sm.register((Class) java.util.function.Supplier.class, provider, owner, org.bukkit.plugin.ServicePriority.High);
    }

    /**
     * Synchronizes {@link #palette()} from the authoritative global {@link ThemePalette} published
     * by AetherSky (or another Aether host) via Bukkit {@link org.bukkit.plugin.ServicesManager}.
     *
     * @return {@code true} if a shared palette was discovered and applied
     */
    public static boolean syncFromGlobalPalette() {
        if (org.bukkit.Bukkit.getServer() == null) {
            return false;
        }
        try {
            for (var reg : org.bukkit.Bukkit.getServicesManager().getRegistrations(java.util.function.Supplier.class)) {
                Object val = reg.getProvider().get();
                if (val instanceof String[] arr && arr.length == 8 && "aether:theme:v1".equals(arr[0])) {
                    ThemePalette synced = new ThemePalette(
                            ThemePalette.parseColor(arr[1], ThemePalette.DEFAULT.primary()),
                            ThemePalette.parseColor(arr[2], ThemePalette.DEFAULT.accent()),
                            ThemePalette.parseColor(arr[3], ThemePalette.DEFAULT.ok()),
                            ThemePalette.parseColor(arr[4], ThemePalette.DEFAULT.warn()),
                            ThemePalette.parseColor(arr[5], ThemePalette.DEFAULT.err()),
                            ThemePalette.parseColor(arr[6], ThemePalette.DEFAULT.muted()),
                            ThemePalette.parseColor(arr[7], ThemePalette.DEFAULT.cmd())
                    );
                    setPalette(synced);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static @Nullable ExternalPlaceholderBackend externalPlaceholderBackend() {
        return externalPlaceholderBackend;
    }

    public static void setExternalPlaceholderBackend(@Nullable ExternalPlaceholderBackend backend) {
        externalPlaceholderBackend = backend;
    }

    public static @Nullable Plugin plugin() {
        return defaultPlugin;
    }

    public static void setPlugin(@Nullable Plugin plugin) {
        defaultPlugin = plugin;
    }

    public static MiniMessage miniMessage() {
        return defaultMiniMessage;
    }

    public static MiniMessage miniMessage(@Nullable Locale locale) {
        if (locale == null) {
            return defaultMiniMessage;
        }
        String lang = locale.getLanguage();
        if ("zh".equalsIgnoreCase(lang)) {
            return zhMiniMessage;
        }
        if ("en".equalsIgnoreCase(lang) || lang.isEmpty()) {
            return defaultMiniMessage;
        }
        return LOCALE_CACHE.computeIfAbsent(lang.toLowerCase(Locale.ROOT),
                ignored -> buildMiniMessage(globalPalette, locale));
    }

    public static MiniMessage buildMiniMessage(ThemePalette palette, @Nullable Locale locale) {
        return MiniMessage.builder()
                .tags(TagResolver.resolver(StandardTags.defaults(), AetherTagPack.build(palette, locale)))
                .build();
    }

    public static Component render(@Nullable String markup, TagResolver... resolvers) {
        return render((Locale) null, markup, resolvers);
    }

    public static Component render(@Nullable Locale locale, @Nullable String markup, TagResolver... resolvers) {
        if (markup == null || markup.isEmpty()) {
            return Component.empty();
        }
        if ((resolvers == null || resolvers.length == 0) && isPurePlainNoBraces(markup)) {
            return Component.text(markup);
        }
        TagResolver combined = TagArgs.combine(resolvers);
        String normalized = normalizePlaceholders(markup, combined == TagResolver.empty() ? null : combined);
        MiniMessage mm = miniMessage(locale);
        return combined == TagResolver.empty() ? mm.deserialize(normalized) : mm.deserialize(normalized, combined);
    }

    public static Component renderNoItalic(@Nullable String markup, TagResolver... resolvers) {
        return renderNoItalic(null, markup, resolvers);
    }

    public static Component renderNoItalic(@Nullable Locale locale, @Nullable String markup, TagResolver... resolvers) {
        return render(locale, markup, resolvers).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static Component renderFor(
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            @Nullable String markup,
            TagResolver... resolvers
    ) {
        return renderFor(owner, viewer, viewer != null ? viewer.locale() : null, markup, resolvers);
    }

    public static Component renderFor(
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            @Nullable Locale locale,
            @Nullable String markup,
            TagResolver... resolvers
    ) {
        if (markup == null || markup.isEmpty()) {
            return Component.empty();
        }
        TagResolver combined = TagArgs.combine(resolvers);
        String normalized = normalizePlaceholders(markup, combined == TagResolver.empty() ? null : combined);
        ExternalPlaceholderBackend backend = externalPlaceholderBackend;
        MiniMessage mm = miniMessage(locale);
        if (backend != null && backend.isAvailable() && CompiledPlaceholderTemplate.hasPotentialToken(normalized)) {
            return CompiledPlaceholderTemplate.compileCached(normalized)
                    .renderComponent(backend, owner, viewer, mm, combined);
        }
        if (combined == TagResolver.empty() && isPurePlainNoBraces(normalized)) {
            return Component.text(normalized);
        }
        return combined == TagResolver.empty() ? mm.deserialize(normalized) : mm.deserialize(normalized, combined);
    }

    public static String applyExternalPlaceholders(@Nullable OfflinePlayer owner, @Nullable Player viewer, @Nullable String text) {
        if (text == null || text.isEmpty()) {
            return text != null ? text : "";
        }
        ExternalPlaceholderBackend backend = externalPlaceholderBackend;
        if (backend == null || !backend.isAvailable() || !CompiledPlaceholderTemplate.hasPotentialToken(text)) {
            return text;
        }
        return CompiledPlaceholderTemplate.compileCached(text).evaluatePlain(backend, owner, viewer);
    }

    /**
     * Single-pass zero-regex conversion of {@code {key}} and {@code <lang:{key}>} tokens
     * into lowercase MiniMessage {@code <key>} tags.
     */
    public static String normalizePlaceholders(@Nullable String input, @Nullable TagResolver resolver) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        if (input.indexOf('{') < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            if (resolver != null && input.startsWith("<lang:{", i)) {
                int start = i + 7;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > start && end + 1 < len && input.charAt(end) == '}' && input.charAt(end + 1) == '>') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (resolver.has(lowerKey)) {
                        sb.append('<').append(lowerKey).append('>');
                        i = end + 2;
                        continue;
                    }
                }
            }
            if (input.charAt(i) == '{') {
                int start = i + 1;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > start && end < len && input.charAt(end) == '}') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (resolver == null || resolver.has(lowerKey)) {
                        sb.append('<').append(lowerKey).append('>');
                        i = end + 1;
                        continue;
                    }
                }
            }
            sb.append(input.charAt(i));
            i++;
        }
        return sb.toString();
    }

    public static String normalizePlaceholders(@Nullable String input) {
        return normalizePlaceholders(input, null);
    }

    static boolean isPurePlainNoBraces(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '<' || c == '\\' || c == '{' || c == '%' || c == '&' || c == '§') {
                return false;
            }
        }
        return true;
    }

    private static boolean isPlaceholderChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }
}
