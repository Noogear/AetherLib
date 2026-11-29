package com.aether.config.paper;

import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ReloadResult;
import com.aether.config.diagnostic.ConfigDiagnostics;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Reusable Adventure MiniMessage localization renderer backed by {@code aether-config}
 * {@link ConfigHandle} (or an in-memory map).
 *
 * <p>Supports {@code <key>}, {@code {key}}, and {@code <lang:{key}>} placeholders via a single-pass
 * zero-regex scanner, optional auto-prefixed messages, italic-disabled UI rendering, and static caching.
 *
 * @param <C> the plugin's messages config type
 */
public final class AetherMessageService<C> {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final @Nullable ConfigHandle<C> handle;
    private final Function<C, Map<String, String>> mapExtractor;
    private final Function<C, String> prefixExtractor;
    private final ConcurrentHashMap<String, Component> staticCache = new ConcurrentHashMap<>();

    private volatile @Nullable C snapshot;
    private volatile Map<String, String> messages = Map.of();
    private volatile String prefix = "";

    public AetherMessageService(Map<String, String> defaultMessages, String defaultPrefix) {
        this.handle = null;
        this.mapExtractor = ignored -> defaultMessages;
        this.prefixExtractor = ignored -> defaultPrefix;
        this.messages = defaultMessages != null ? Collections.unmodifiableMap(defaultMessages) : Map.of();
        this.prefix = defaultPrefix != null ? defaultPrefix : "";
    }

    public AetherMessageService(
            ConfigHandle<C> handle,
            Function<C, Map<String, String>> mapExtractor,
            Function<C, String> prefixExtractor
    ) {
        this.handle = Objects.requireNonNull(handle, "handle");
        this.mapExtractor = Objects.requireNonNull(mapExtractor, "mapExtractor");
        this.prefixExtractor = Objects.requireNonNull(prefixExtractor, "prefixExtractor");
        applySnapshot(handle.get());
    }

    public @Nullable ReloadResult<C> reload() {
        if (handle == null) {
            return null;
        }
        ReloadResult<C> result = handle.reload();
        if (result.success()) {
            applySnapshot(result.value());
        }
        return result;
    }

    public void applySnapshot(C config) {
        this.snapshot = config;
        Map<String, String> extracted = config != null ? mapExtractor.apply(config) : Map.of();
        String extractedPrefix = config != null ? prefixExtractor.apply(config) : "";
        this.messages = extracted != null ? Collections.unmodifiableMap(extracted) : Map.of();
        this.prefix = extractedPrefix != null ? extractedPrefix : "";
        this.staticCache.clear();
    }

    public @Nullable C snapshot() {
        return snapshot;
    }

    public @Nullable ConfigDiagnostics lastDiagnostics() {
        return handle != null ? handle.lastDiagnostics() : null;
    }

    public String prefix() {
        return prefix;
    }

    public String raw(String key) {
        return messages.getOrDefault(key, key);
    }

    public boolean hasKey(String key) {
        return messages.containsKey(key);
    }

    public Component deserialize(String template, TagResolver... resolvers) {
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        String normalized = normalizePlaceholders(template);
        if (resolvers == null || resolvers.length == 0) {
            return staticCache.computeIfAbsent(normalized, MINI_MESSAGE::deserialize);
        }
        return MINI_MESSAGE.deserialize(normalized, TagResolver.resolver(resolvers));
    }

    public Component deserializeUi(String template, TagResolver... resolvers) {
        return deserialize(template, resolvers)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public Component render(String key, TagResolver... resolvers) {
        return renderWithPrefix(key, true, resolvers);
    }

    public Component renderRaw(String key, TagResolver... resolvers) {
        return renderWithPrefix(key, false, resolvers);
    }

    public Component renderWithPrefix(String key, boolean includePrefix, TagResolver... resolvers) {
        String template = raw(key);
        if (template.isEmpty()) {
            return Component.empty();
        }
        String full = includePrefix && !prefix.isEmpty() ? prefix + template : template;
        return deserialize(full, resolvers);
    }

    public void send(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null || raw(key).isEmpty()) {
            return;
        }
        sender.sendMessage(renderWithPrefix(key, true, resolvers));
    }

    public void sendRaw(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null || raw(key).isEmpty()) {
            return;
        }
        sender.sendMessage(renderWithPrefix(key, false, resolvers));
    }

    public void sendLines(@Nullable CommandSender sender, List<String> lines, TagResolver... resolvers) {
        if (sender == null || lines == null || lines.isEmpty()) {
            return;
        }
        for (String line : lines) {
            sender.sendMessage(deserialize(line, resolvers));
        }
    }

    public static TagResolver placeholder(String key, @Nullable Object value) {
        return Placeholder.unparsed(key.toLowerCase(Locale.ROOT), value == null ? "" : String.valueOf(value));
    }

    public static TagResolver parsed(String key, @Nullable String miniMessageValue) {
        return Placeholder.parsed(key.toLowerCase(Locale.ROOT), miniMessageValue == null ? "" : miniMessageValue);
    }

    public static TagResolver component(String key, Component value) {
        return Placeholder.component(key.toLowerCase(Locale.ROOT), value == null ? Component.empty() : value);
    }

    /**
     * Single-pass zero-regex conversion of {@code {key}} and {@code <lang:{key}>} tokens
     * into lowercase MiniMessage {@code <key>} tags.
     */
    public static String normalizePlaceholders(@Nullable String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int firstBrace = input.indexOf('{');
        if (firstBrace < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char c = input.charAt(i);
            if (c == '{') {
                int end = i + 1;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > i + 1 && end < len && input.charAt(end) == '}') {
                    sb.append('<');
                    for (int k = i + 1; k < end; k++) {
                        sb.append(Character.toLowerCase(input.charAt(k)));
                    }
                    sb.append('>');
                    i = end + 1;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static boolean isPlaceholderChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }
}
