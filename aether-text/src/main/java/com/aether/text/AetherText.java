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
    private static final ScopedValue<ExternalPlaceholderBackend> PLACEHOLDER_VIEW = ScopedValue.newInstance();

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

    public static @Nullable ExternalPlaceholderBackend externalPlaceholderBackend() {
        return PLACEHOLDER_VIEW.isBound() ? PLACEHOLDER_VIEW.get() : externalPlaceholderBackend;
    }

    public static @Nullable ExternalPlaceholderBackend externalPlaceholderBackend(@Nullable Plugin owner) {
        var backend = externalPlaceholderBackend;
        return backend instanceof com.aether.text.placeholder.registry.AetherPlaceholderHub hub
                ? hub.viewFor(owner) : backend;
    }

    public static @Nullable ExternalPlaceholderBackend placeholderView(
            com.aether.text.placeholder.registry.PlaceholderPolicy policy
    ) {
        var backend = externalPlaceholderBackend;
        if (backend instanceof com.aether.text.placeholder.registry.AetherPlaceholderHub hub) {
            return hub.view(policy);
        }
        return policy == com.aether.text.placeholder.registry.PlaceholderPolicy.ALL
                ? backend : com.aether.text.placeholder.registry.AetherPlaceholderHub.disabledView();
    }

    public static <T> T withPlaceholderBackend(@Nullable ExternalPlaceholderBackend backend,
                                                java.util.function.Supplier<T> action) {
        if (backend == null || externalPlaceholderBackend() == backend) {
            return action.get();
        }
        return ScopedValue.where(PLACEHOLDER_VIEW, backend).call(action::get);
    }

    public static void setExternalPlaceholderBackend(@Nullable ExternalPlaceholderBackend backend) {
        externalPlaceholderBackend = backend;
    }

    public static @Nullable Plugin plugin() {
        return defaultPlugin;
    }

    public static void setPlugin(@Nullable Plugin plugin) {
        Plugin previous = defaultPlugin;
        if (plugin == null || previous == null || !previous.getName().equals("AetherLib")) {
            defaultPlugin = plugin;
        }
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
        return renderNormalizedFor(owner, viewer, locale, normalized, combined);
    }

    public static Component renderNormalizedFor(@Nullable OfflinePlayer owner, @Nullable Player viewer,
                                                 @Nullable Locale locale, String normalized, TagResolver... resolvers) {
        TagResolver combined = TagArgs.combine(resolvers);
        ExternalPlaceholderBackend backend = externalPlaceholderBackend();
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
        ExternalPlaceholderBackend backend = externalPlaceholderBackend();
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
        return normalizePlaceholders(input, resolver, false);
    }

    public static String normalizePlaceholders(@Nullable String input, @Nullable TagResolver resolver, boolean replaceDots) {
        if (input == null || input.indexOf('{') < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            if (resolver != null && input.startsWith("<lang:{", i)) {
                int start = i + 7;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end), replaceDots)) {
                    end++;
                }
                if (end > start && end + 1 < len && input.charAt(end) == '}' && input.charAt(end + 1) == '>') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (replaceDots) lowerKey = lowerKey.replace('.', '_');
                    if (resolver.has(lowerKey)) {
                        sb.append('<').append(lowerKey).append('>');
                        i = end + 2;
                        continue;
                    }
                }
            }
            int tokenEnd = CompiledPlaceholderTemplate.externalTokenEnd(input, i);
            if (tokenEnd > i) {
                sb.append(input, i, tokenEnd + 1);
                i = tokenEnd + 1;
                continue;
            }
            if (input.charAt(i) == '{') {
                int start = i + 1;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end), replaceDots)) {
                    end++;
                }
                if (end > start && end < len && input.charAt(end) == '}') {
                    String lowerKey = input.substring(start, end).toLowerCase(Locale.ROOT);
                    if (replaceDots) lowerKey = lowerKey.replace('.', '_');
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

    private static boolean isPlaceholderChar(char c, boolean allowDots) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-'
                || (allowDots && c == '.');
    }
}
