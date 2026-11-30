package com.aether.config.paper;

import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Unified Adventure MiniMessage localization renderer backed by {@code aether-config}
 * {@link ConfigHandle} (or an in-memory map).
 *
 * <p>Supports {@code <key>}, {@code {key}}, and {@code <lang:{key}>} placeholders via a single-pass
 * zero-regex scanner, automatic {@code <prefix>} / {@code {prefix}} binding, literal preservation of
 * unbound braces, italic-disabled UI rendering, and static component caching.
 *
 * @param <C> the plugin's messages config type
 */
public final class AetherMessageService<C> {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final @Nullable ConfigHandle<C> handle;
    private final @Nullable C defaultConfig;
    private final Function<C, Map<String, String>> mapExtractor;
    private final Function<C, String> prefixExtractor;
    private final ConcurrentHashMap<String, Component> staticCache = new ConcurrentHashMap<>();

    private volatile @Nullable C snapshot;
    private volatile Map<String, String> messages = Map.of();
    private volatile String prefix = "";
    private volatile @Nullable MessageBundle bundle;
    private volatile @Nullable Predicate<String> skipPrefixPredicate;

    public AetherMessageService(Map<String, String> defaultMessages, String defaultPrefix) {
        this.handle = null;
        this.defaultConfig = null;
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
        this(handle, null, mapExtractor, prefixExtractor);
    }

    public AetherMessageService(
            ConfigManager configManager,
            Path file,
            ResourceProvider resourceProvider,
            String resourceName,
            Class<C> configClass,
            C defaultConfig,
            Function<C, Map<String, String>> mapExtractor,
            Function<C, String> prefixExtractor
    ) {
        this(
                Objects.requireNonNull(configManager, "configManager")
                        .load(configClass, Objects.requireNonNull(file, "file"), resourceProvider, resourceName),
                defaultConfig,
                mapExtractor,
                prefixExtractor
        );
    }

    private AetherMessageService(
            ConfigHandle<C> handle,
            @Nullable C defaultConfig,
            Function<C, Map<String, String>> mapExtractor,
            Function<C, String> prefixExtractor
    ) {
        this.handle = Objects.requireNonNull(handle, "handle");
        this.defaultConfig = defaultConfig;
        this.mapExtractor = Objects.requireNonNull(mapExtractor, "mapExtractor");
        this.prefixExtractor = Objects.requireNonNull(prefixExtractor, "prefixExtractor");
        applySnapshot(handle.get());
    }

    public ReloadResult<C> reload() {
        if (handle == null) {
            return new ReloadResult<>(true, false, defaultConfig, new ConfigDiagnostics());
        }
        ReloadResult<C> result = handle.reload();
        if (result.success()) {
            applySnapshot(result.value());
        }
        MessageBundle b = this.bundle;
        if (b != null) {
            b.reload();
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

    public @Nullable ConfigHandle<C> handle() {
        return handle;
    }

    public @Nullable C snapshot() {
        return snapshot;
    }

    public ConfigDiagnostics lastDiagnostics() {
        return handle != null ? handle.lastDiagnostics() : new ConfigDiagnostics();
    }

    public String prefix() {
        return prefix;
    }

    public void setPrefix(@Nullable String prefix) {
        this.prefix = prefix == null ? "" : prefix;
        this.staticCache.clear();
    }

    public String raw(String key) {
        return messages.getOrDefault(key, key);
    }

    public @Nullable String rawOrNull(String key) {
        return messages.get(key);
    }

    public boolean hasKey(String key) {
        return messages.containsKey(key);
    }

    public Component deserialize(@Nullable String template, TagResolver... resolvers) {
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        boolean hasExtra = resolvers != null && resolvers.length > 0;
        String currentPrefix = this.prefix;
        if (!hasExtra && template.indexOf('{') < 0 && !template.contains("<prefix>")) {
            Component cached = staticCache.get(template);
            if (cached != null) {
                return cached;
            }
            Component parsed = MINI_MESSAGE.deserialize(template);
            if (staticCache.size() < 4096) {
                staticCache.putIfAbsent(template, parsed);
            }
            return parsed;
        }
        TagResolver combined = buildResolver(currentPrefix, resolvers);
        String normalized = normalizePlaceholders(template, combined);
        return MINI_MESSAGE.deserialize(normalized, combined);
    }

    public Component deserializeUi(@Nullable String template, TagResolver... resolvers) {
        return deserialize(template, resolvers)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... resolvers) {
        if (lines == null || lines.isEmpty()) {
            return Collections.emptyList();
        }
        return lines.stream().map(line -> deserializeUi(line, resolvers)).toList();
    }

    public Component render(String key, TagResolver... resolvers) {
        return renderWithPrefix(key, true, resolvers);
    }

    public Component renderRaw(String key, TagResolver... resolvers) {
        return renderWithPrefix(key, false, resolvers);
    }

    public Component renderWithPrefix(String key, boolean includePrefix, TagResolver... resolvers) {
        String template = messages.get(key);
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        String full = (includePrefix && !prefix.isEmpty()
                && !template.contains("<prefix>") && !template.contains("{prefix}"))
                ? prefix + template
                : template;
        return deserialize(full, resolvers);
    }

    public AetherMessageService<C> attachBundle(@Nullable MessageBundle bundle) {
        this.bundle = bundle;
        return this;
    }

    public AetherMessageService<C> skipPrefixWhen(@Nullable Predicate<String> predicate) {
        this.skipPrefixPredicate = predicate;
        return this;
    }

    public @Nullable MessageBundle bundle() {
        return bundle;
    }

    public Component renderFor(@Nullable CommandSender sender, String key, boolean includePrefix, TagResolver... resolvers) {
        MessageBundle b = this.bundle;
        if (b != null && sender instanceof Player player) {
            Locale loc = player.locale();
            if (b.hasKey(loc, key)) {
                MessageTemplate tpl = b.template(loc, key);
                if (!tpl.isEmpty()) {
                    String raw = tpl.raw();
                    String localizedPrefix = b.hasKey(loc, "prefix") ? b.template(loc, "prefix").raw() : this.prefix;
                    boolean effectivePrefix = includePrefix && !shouldSkipPrefix(key);
                    String full = (effectivePrefix && !localizedPrefix.isEmpty()
                            && !raw.contains("<prefix>") && !raw.contains("{prefix}"))
                            ? localizedPrefix + raw
                            : raw;
                    return deserialize(full, resolvers);
                }
            }
        }
        boolean effectivePrefix = includePrefix && !shouldSkipPrefix(key);
        return renderWithPrefix(key, effectivePrefix, resolvers);
    }

    public void send(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null) {
            return;
        }
        Component rendered = renderFor(sender, key, true, resolvers);
        if (!rendered.equals(Component.empty())) {
            sender.sendMessage(rendered);
        }
    }

    public void sendRaw(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null) {
            return;
        }
        Component rendered = renderFor(sender, key, false, resolvers);
        if (!rendered.equals(Component.empty())) {
            sender.sendMessage(rendered);
        }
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

    private boolean shouldSkipPrefix(String key) {
        Predicate<String> pred = this.skipPrefixPredicate;
        return pred != null && key != null && pred.test(key);
    }

    private static TagResolver buildResolver(String currentPrefix, @Nullable TagResolver[] extra) {
        TagResolver.Builder builder = TagResolver.builder()
                .resolver(Placeholder.parsed("prefix", currentPrefix));
        if (extra != null && extra.length > 0) {
            builder.resolvers(extra);
        }
        return builder.build();
    }

    /**
     * Single-pass zero-regex conversion of {@code {key}} and {@code <lang:{key}>} tokens
     * into lowercase MiniMessage {@code <key>} tags.
     */
    public static String normalizePlaceholders(@Nullable String input) {
        return normalizePlaceholders(input, null);
    }

    /**
     * Single-pass zero-regex conversion of {@code {key}} and {@code <lang:{key}>} tokens
     * into lowercase MiniMessage {@code <key>} tags, preserving unknown literal braces when a
     * {@link TagResolver} is supplied.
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

    private static boolean isPlaceholderChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-';
    }
}
