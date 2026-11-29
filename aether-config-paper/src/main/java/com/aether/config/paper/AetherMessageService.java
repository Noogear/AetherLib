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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reusable Adventure MiniMessage localization renderer backed by {@code aether-config}
 * {@link ConfigHandle} (or an in-memory map), unifying the duplicated {@code MessageService}
 * across Aether plugins.
 *
 * <p>Supports {@code <key>}, {@code {key}}, and {@code <lang:{key}>} placeholders, optional
 * auto-prefixed messages, italic-disabled UI component rendering, and lock-free static caching.
 *
 * @param <C> the plugin's messages config type
 */
public final class AetherMessageService<C> {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Pattern BRACE_PLACEHOLDER_PATTERN = Pattern.compile("\\{([a-zA-Z0-9_-]+)}");
    private static final Pattern LANG_BRACE_PATTERN = Pattern.compile("<lang:\\{([a-zA-Z0-9_-]+)}>");

    private final @Nullable ConfigHandle<C> handle;
    private final Function<C, Map<String, String>> mapExtractor;
    private final Function<C, String> prefixExtractor;
    private final ConcurrentHashMap<String, Component> staticCache = new ConcurrentHashMap<>();

    private volatile @Nullable C snapshot;
    private volatile Map<String, String> messages = Map.of();
    private volatile String prefix = "";

    public AetherMessageService(
            Map<String, String> defaultMessages,
            String defaultPrefix
    ) {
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
        if (sender == null) {
            return;
        }
        String template = raw(key);
        if (template.isEmpty()) {
            return;
        }
        sender.sendMessage(renderWithPrefix(key, true, resolvers));
    }

    public void sendRaw(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null) {
            return;
        }
        String template = raw(key);
        if (template.isEmpty()) {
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
     * Converts {@code {key}} and {@code <lang:{key}>} tokens into lowercase MiniMessage {@code <key>} tags.
     */
    public static String normalizePlaceholders(String input) {
        if (input == null || input.indexOf('{') < 0) {
            return input == null ? "" : input;
        }
        String stage1 = LANG_BRACE_PATTERN.matcher(input).replaceAll(m ->
                "<lang:<" + m.group(1).toLowerCase(Locale.ROOT) + ">>");
        Matcher matcher = BRACE_PLACEHOLDER_PATTERN.matcher(stage1);
        StringBuilder sb = new StringBuilder(stage1.length());
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement("<" + matcher.group(1).toLowerCase(Locale.ROOT) + ">"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
