package com.aether.config.paper;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.DirectoryConfig;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.format.TextDecoration;
import com.aether.config.core.AetherDataLayout;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Multi-locale MiniMessage bundle backed by {@link DirectoryConfig} with fallback chain resolution
 * ({@code lang_COUNTRY -> lang -> defaultLocale}).
 */
public final class MessageBundle {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();


    private static final java.util.Set<String> RICH_MESSAGE_KEYS = java.util.Set.of(
            "chat", "actionbar", "title", "subtitle", "fade-in", "stay", "fade-out", "sound",
            "bossbar", "bossbar-color", "bossbar-overlay", "bossbar-progress", "bossbar-duration-ms"
    );

    private record LocaleEntries(
            Map<String, MessageTemplate> templates,
            Map<String, RichMessageSpec> rich
    ) {
    }

    private final @Nullable DirectoryConfig<LocaleEntries> directory;
    private final @Nullable Map<String, MessageTemplate> inMemoryMessages;
    private volatile Locale defaultLocale;
    private volatile @Nullable String prefixOverride;
    private volatile @Nullable Plugin ownerPlugin;
    private volatile String missingKeyFormat = "<red>Missing message key: {key}";
    private volatile boolean customMissingKeyFormat;
    private final java.util.concurrent.ConcurrentHashMap<String, Component> staticMessageCache = new java.util.concurrent.ConcurrentHashMap<>();

    private MessageBundle(
            @Nullable DirectoryConfig<LocaleEntries> directory,
            @Nullable Map<String, MessageTemplate> inMemoryMessages,
            Locale defaultLocale,
            @Nullable String prefixOverride
    ) {
        this.directory = directory;
        this.inMemoryMessages = inMemoryMessages;
        this.defaultLocale = Objects.requireNonNull(defaultLocale, "defaultLocale");
        this.prefixOverride = prefixOverride;
    }

    private MessageBundle(DirectoryConfig<LocaleEntries> directory, Locale defaultLocale) {
        this(directory, null, defaultLocale, null);
    }

    public static MessageBundle inMemory(Map<String, String> messages, Locale defaultLocale, @Nullable String prefix) {
        Map<String, MessageTemplate> map = new LinkedHashMap<>();
        if (messages != null) {
            for (Map.Entry<String, String> e : messages.entrySet()) {
                map.put(e.getKey(), MessageTemplate.of(e.getValue()));
            }
        }
        return new MessageBundle(null, Collections.unmodifiableMap(map), defaultLocale, prefix);
    }

    public static MessageBundle inMemory(Map<String, String> messages, @Nullable String prefix) {
        return inMemory(messages, Locale.US, prefix);
    }

    public static MessageBundle inMemory(Map<String, String> messages) {
        return inMemory(messages, Locale.US, null);
    }

    public static MessageBundle loadDefault(
            ConfigManager configManager,
            Path dataDirectory,
            ResourceProvider resourceProvider,
            @Nullable String locale,
            String... defaultLangResources
    ) {
        AetherDataLayout layout = AetherDataLayout.of(dataDirectory);
        String resolved = AetherDataLayout.normalizeLocale(locale);
        String[] resources = (defaultLangResources != null && defaultLangResources.length > 0)
                ? defaultLangResources
                : new String[]{layout.langResource(resolved)};
        return builder(configManager, layout.langDir())
                .defaultLocale(Locale.forLanguageTag(resolved.replace('_', '-')))
                .defaults(resourceProvider, resources)
                .load();
    }

    public static Builder builder(ConfigManager manager, Path langDirectory) {
        return new Builder(manager, langDirectory);
    }

    public Locale defaultLocale() {
        return defaultLocale;
    }

    public void setDefaultLocale(Locale defaultLocale) {
        this.defaultLocale = Objects.requireNonNull(defaultLocale, "defaultLocale");
        staticMessageCache.clear();
    }

    public ConfigDiagnostics diagnostics() {
        return directory != null ? directory.diagnostics() : new ConfigDiagnostics();
    }

    public ReloadResult<Map<String, Map<String, MessageTemplate>>> reload() {
        if (directory == null) {
            return new ReloadResult<>(true, false, Map.of(), new ConfigDiagnostics());
        }
        var r = directory.reload();
        staticMessageCache.clear();
        return unwrapReloadResult(r);
    }

    public CompletableFuture<ReloadResult<Map<String, Map<String, MessageTemplate>>>> reloadAsync(Executor executor) {
        if (directory == null) {
            return CompletableFuture.completedFuture(new ReloadResult<>(true, false, Map.of(), new ConfigDiagnostics()));
        }
        return directory.reloadAsync(executor)
                .whenComplete((r, e) -> staticMessageCache.clear())
                .thenApply(MessageBundle::unwrapReloadResult);
    }

    private static ReloadResult<Map<String, Map<String, MessageTemplate>>> unwrapReloadResult(
            ReloadResult<Map<String, LocaleEntries>> raw
    ) {
        Map<String, Map<String, MessageTemplate>> mapped = new LinkedHashMap<>();
        if (raw.value() != null) {
            raw.value().forEach((k, v) -> mapped.put(k, v != null ? v.templates() : Map.of()));
        }
        return new ReloadResult<>(raw.success(), raw.changed(), Collections.unmodifiableMap(mapped), raw.diagnostics());
    }

    public void setMissingKeyFormat(@Nullable String format) {
        if (format == null || format.isBlank()) {
            this.missingKeyFormat = "<red>Missing message key: {key}";
            this.customMissingKeyFormat = false;
        } else {
            this.missingKeyFormat = format;
            this.customMissingKeyFormat = true;
        }
        staticMessageCache.clear();
    }

    public String missingKeyFormat() {
        return missingKeyFormat;
    }

    public void setPlugin(@Nullable Plugin plugin) {
        this.ownerPlugin = plugin;
    }

    private MessageTemplate missingTemplate(String key) {
        return MessageTemplate.of(missingKeyFormat.replace("{key}", key).replace("<key>", key));
    }

    public MessageTemplate template(@Nullable Locale locale, String key) {
        String nestedKey = key.startsWith("messages.") ? null : "messages." + key;
        if (directory == null) {
            MessageTemplate tpl = inMemoryMessages != null ? inMemoryMessages.get(key) : null;
            if (tpl == null && nestedKey != null && inMemoryMessages != null) {
                tpl = inMemoryMessages.get(nestedKey);
            }
            return tpl != null ? tpl : missingTemplate(key);
        }
        Map<String, LocaleEntries> all = directory.all();
        for (String candidate : candidateLocaleKeys(locale != null ? locale : defaultLocale)) {
            LocaleEntries entries = all.get(candidate);
            if (entries != null) {
                Map<String, MessageTemplate> map = entries.templates();
                MessageTemplate tpl = map.get(key);
                if (tpl != null) {
                    return tpl;
                }
                if (nestedKey != null) {
                    tpl = map.get(nestedKey);
                    if (tpl != null) {
                        return tpl;
                    }
                }
            }
        }
        return missingTemplate(key);
    }

    public @Nullable RichMessageSpec richMessage(@Nullable Locale locale, String key) {
        if (directory == null) {
            return null;
        }
        String nestedKey = key.startsWith("messages.") ? null : "messages." + key;
        Map<String, LocaleEntries> all = directory.all();
        for (String candidate : candidateLocaleKeys(locale != null ? locale : defaultLocale)) {
            LocaleEntries entries = all.get(candidate);
            if (entries != null) {
                RichMessageSpec spec = entries.rich().get(key);
                if (spec != null) {
                    return spec;
                }
                if (nestedKey != null) {
                    spec = entries.rich().get(nestedKey);
                    if (spec != null) {
                        return spec;
                    }
                }
            }
        }
        return null;
    }

    public boolean hasKey(@Nullable Locale locale, String key) {
        String nestedKey = key.startsWith("messages.") ? null : "messages." + key;
        if (directory == null) {
            return inMemoryMessages != null && (inMemoryMessages.containsKey(key) || (nestedKey != null && inMemoryMessages.containsKey(nestedKey)));
        }
        Map<String, LocaleEntries> all = directory.all();
        for (String candidate : candidateLocaleKeys(locale != null ? locale : defaultLocale)) {
            LocaleEntries entries = all.get(candidate);
            if (entries != null) {
                Map<String, MessageTemplate> map = entries.templates();
                if (map.containsKey(key) || (nestedKey != null && map.containsKey(nestedKey))
                        || entries.rich().containsKey(key) || (nestedKey != null && entries.rich().containsKey(nestedKey))) {
                    return true;
                }
            }
        }
        return false;
    }

    public Component render(@Nullable Locale locale, String key, TagResolver... resolvers) {
        String raw = template(locale, key).raw();
        if (raw.isEmpty()) {
            return Component.empty();
        }
        TagResolver combined = buildCombinedResolver(locale, resolvers);
        String normalized = normalizePlaceholders(raw, combined);
        return MINI_MESSAGE.deserialize(normalized, combined);
    }

    public void send(@Nullable Audience audience, @Nullable Locale locale, String key, TagResolver... resolvers) {
        if (audience == null) {
            return;
        }
        RichMessageSpec rich = richMessage(locale, key);
        if (rich != null) {
            TagResolver combined = buildCombinedResolver(locale, resolvers);
            rich.deliver(audience, "prefix".equals(key) ? "" : prefix(locale), combined, ownerPlugin);
            return;
        }
        Component rendered = message(locale, key, resolvers);
        if (!rendered.equals(Component.empty())) {
            audience.sendMessage(rendered);
        }
    }

    public void send(@Nullable Player player, String key, TagResolver... resolvers) {
        if (player == null) {
            return;
        }
        send((Audience) player, player.locale(), key, resolvers);
    }

    public void setPrefix(@Nullable String prefix) {
        this.prefixOverride = prefix;
        staticMessageCache.clear();
    }

    public String prefix(@Nullable Locale locale) {
        String override = this.prefixOverride;
        if (override != null) {
            return override;
        }
        if (hasKey(locale, "prefix")) {
            return template(locale, "prefix").raw();
        }
        return "";
    }

    public String raw(String key) {
        return raw(defaultLocale, key);
    }

    public String raw(@Nullable Locale locale, String key) {
        if (!hasKey(locale, key)) {
            return "";
        }
        return template(locale, key).raw();
    }

    public List<String> list(String key) {
        return list(defaultLocale, key);
    }

    public List<String> list(@Nullable Locale locale, String key) {
        String r = raw(locale, key);
        if (r.isEmpty()) {
            return List.of();
        }
        return List.of(r.split("\n"));
    }

    public Component render(String key, TagResolver... resolvers) {
        return render(defaultLocale, key, resolvers);
    }

    public Component message(String key, TagResolver... resolvers) {
        return message(defaultLocale, key, resolvers);
    }

    private TagResolver buildCombinedResolver(@Nullable Locale locale, TagResolver... resolvers) {
        TagResolver.Builder b = TagResolver.builder();
        String pref = prefix(locale);
        if (!pref.isEmpty()) {
            b.resolver(Placeholder.parsed("prefix", pref));
        }
        if (resolvers != null) {
            for (TagResolver r : resolvers) {
                if (r != null) {
                    b.resolver(r);
                }
            }
        }
        return b.build();
    }

    public Component message(@Nullable Locale locale, String key, TagResolver... resolvers) {
        boolean cacheable = resolvers == null || resolvers.length == 0;
        String cacheKey = cacheable ? ((locale != null ? locale.toLanguageTag() : defaultLocale.toLanguageTag()) + "|" + key) : null;
        if (cacheKey != null) {
            Component cached = staticMessageCache.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        String body;
        if (hasKey(locale, key)) {
            body = template(locale, key).raw();
        } else if (customMissingKeyFormat) {
            body = missingTemplate(key).raw();
        } else {
            body = key;
        }
        if (body.isEmpty()) {
            return Component.empty();
        }
        boolean suppressPrefix = body.contains("<noprefix>");
        if (suppressPrefix) {
            body = body.replace("<noprefix>", "");
            if (body.isEmpty()) {
                return Component.empty();
            }
        }
        String pref = ("prefix".equals(key) || suppressPrefix) ? "" : prefix(locale);
        String full = (!pref.isEmpty() && !body.contains("<prefix>") && !body.contains("{prefix}"))
                ? pref + body
                : body;
        TagResolver combined = buildCombinedResolver(locale, resolvers);
        String normalized = normalizePlaceholders(full, combined);
        Component rendered = MINI_MESSAGE.deserialize(normalized, combined);
        if (cacheKey != null) {
            staticMessageCache.put(cacheKey, rendered);
        }
        return rendered;
    }

    public void send(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender == null) {
            return;
        }
        Locale loc = sender instanceof Player p ? p.locale() : defaultLocale;
        send((Audience) sender, loc, key, resolvers);
    }

    public Component deserialize(@Nullable String miniMessage, TagResolver... resolvers) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        TagResolver combined = buildCombinedResolver(defaultLocale, resolvers);
        String normalized = normalizePlaceholders(miniMessage, combined);
        return MINI_MESSAGE.deserialize(normalized, combined)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... resolvers) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<Component> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            out.add(deserialize(line, resolvers));
        }
        return out;
    }

    public static TagResolver unparsed(String key, String value) {
        return Placeholder.unparsed(key, value != null ? value : "");
    }

    public static TagResolver parsed(String key, String value) {
        return Placeholder.parsed(key, value != null ? value : "");
    }

    public static TagResolver component(String key, Component value) {
        return Placeholder.component(key, value != null ? value : Component.empty());
    }

    private List<String> candidateLocaleKeys(Locale locale) {
        List<String> candidates = new ArrayList<>(4);
        String lang = locale.getLanguage().toLowerCase(Locale.ROOT);
        String country = locale.getCountry().toUpperCase(Locale.ROOT);
        if (!lang.isEmpty() && !country.isEmpty()) {
            candidates.add(lang + "_" + country);
        }
        if (!lang.isEmpty()) {
            candidates.add(lang);
            // Match any bundle sharing the language prefix (e.g. "en" -> "en_US")
            String prefix = lang + "_";
            if (directory != null) for (String key : directory.all().keySet()) {
                if (key.startsWith(prefix) && !candidates.contains(key)) {
                    candidates.add(key);
                }
            }
        }
        String defLang = defaultLocale.getLanguage().toLowerCase(Locale.ROOT);
        String defCountry = defaultLocale.getCountry().toUpperCase(Locale.ROOT);
        if (!defLang.isEmpty() && !defCountry.isEmpty()) {
            String defFull = defLang + "_" + defCountry;
            if (!candidates.contains(defFull)) {
                candidates.add(defFull);
            }
        }
        if (!defLang.isEmpty() && !candidates.contains(defLang)) {
            candidates.add(defLang);
        }
        return candidates;
    }

    private static LocaleEntries flattenSection(ConfigSection root) {
        Map<String, MessageTemplate> out = new LinkedHashMap<>();
        Map<String, RichMessageSpec> rich = new LinkedHashMap<>();
        collect("", root.node(), out, rich);
        return new LocaleEntries(Collections.unmodifiableMap(out), Collections.unmodifiableMap(rich));
    }

    private static boolean isRichMessageMap(ConfigNode.MapNode node) {
        if (node.entries().isEmpty()) {
            return false;
        }
        boolean hasDeliveryChannel = false;
        for (ConfigNode.MapEntry entry : node.entries().values()) {
            String k = entry.key().toLowerCase(Locale.ROOT);
            if (!RICH_MESSAGE_KEYS.contains(k)) {
                return false;
            }
            if (entry.value() instanceof ConfigNode.MapNode && !"sound".equals(k)) {
                return false;
            }
            if ("chat".equals(k) || "actionbar".equals(k) || "title".equals(k) || "subtitle".equals(k)
                    || "sound".equals(k) || "bossbar".equals(k)) {
                hasDeliveryChannel = true;
            }
        }
        return hasDeliveryChannel;
    }

    private static RichMessageSpec parseRichMap(ConfigNode.MapNode node) {
        String chat = extractRichText(node.child("chat"));
        String actionbar = extractRichText(node.child("actionbar"));
        String title = extractRichText(node.child("title"));
        String subtitle = extractRichText(node.child("subtitle"));
        long fadeIn = parseRichLong(node.child("fade-in"), RichMessageSpec.DEFAULT_FADE_IN_MS);
        long stay = parseRichLong(node.child("stay"), RichMessageSpec.DEFAULT_STAY_MS);
        long fadeOut = parseRichLong(node.child("fade-out"), RichMessageSpec.DEFAULT_FADE_OUT_MS);
        SoundSpec sound = parseRichSound(node.child("sound"));
        String bossbar = extractRichText(node.child("bossbar"));
        BossBar.Color barColor = RichMessageSpec.parseBossBarColor(extractRichText(node.child("bossbar-color")), BossBar.Color.PURPLE);
        BossBar.Overlay barOverlay = RichMessageSpec.parseBossBarOverlay(extractRichText(node.child("bossbar-overlay")), BossBar.Overlay.PROGRESS);
        float barProgress = (float) parseRichDouble(node.child("bossbar-progress"), 1.0);
        long barDuration = parseRichLong(node.child("bossbar-duration-ms"), RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS);
        return new RichMessageSpec(
                chat, actionbar, title, subtitle, fadeIn, stay, fadeOut, sound,
                bossbar, barColor, barOverlay, barProgress, barDuration
        );
    }

    private static @Nullable String extractRichText(@Nullable ConfigNode node) {
        if (node == null || node instanceof ConfigNode.NullNode) {
            return null;
        }
        if (node instanceof ConfigNode.ListNode listNode) {
            StringBuilder joined = new StringBuilder();
            List<ConfigNode> elems = listNode.elements();
            for (int i = 0; i < elems.size(); i++) {
                if (i > 0) joined.append('\n');
                Object raw = elems.get(i).rawValue();
                joined.append(raw != null ? String.valueOf(raw) : "");
            }
            return joined.toString();
        }
        Object raw = node.rawValue();
        return raw != null ? String.valueOf(raw) : null;
    }

    private static long parseRichLong(@Nullable ConfigNode node, long fallback) {
        if (node == null || node instanceof ConfigNode.NullNode) {
            return fallback;
        }
        Object raw = node.rawValue();
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static @Nullable SoundSpec parseRichSound(@Nullable ConfigNode node) {
        if (node == null || node instanceof ConfigNode.NullNode) {
            return null;
        }
        if (node instanceof ConfigNode.MapNode map) {
            ConfigNode enNode = map.child("enabled");
            Object en = enNode != null ? enNode.rawValue() : null;
            if (Boolean.FALSE.equals(en)) {
                return SoundSpec.NONE;
            }
            String key = extractRichText(map.child("key"));
            if (key == null) key = extractRichText(map.child("sound"));
            if (key == null || key.isBlank()) {
                return SoundSpec.NONE;
            }
            net.kyori.adventure.sound.Sound.Source src = SoundSpec.trySource(extractRichText(map.child("source")));
            float vol = (float) parseRichDouble(map.child("volume"), 1.0);
            float pitch = (float) parseRichDouble(map.child("pitch"), 1.0);
            return new SoundSpec(key, src != null ? src : net.kyori.adventure.sound.Sound.Source.MASTER, vol, pitch);
        }
        Object raw = node.rawValue();
        return raw != null ? SoundSpec.parse(String.valueOf(raw)) : null;
    }

    private static double parseRichDouble(@Nullable ConfigNode node, double fallback) {
        if (node == null || node instanceof ConfigNode.NullNode) {
            return fallback;
        }
        Object raw = node.rawValue();
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw != null) {
            try {
                return Double.parseDouble(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static void collect(
            String prefix,
            ConfigNode.MapNode node,
            Map<String, MessageTemplate> out,
            Map<String, RichMessageSpec> rich
    ) {
        for (ConfigNode.MapEntry entry : node.entries().values()) {
            String path = prefix.isEmpty() ? entry.key() : prefix + "." + entry.key();
            ConfigNode val = entry.value();
            if (val instanceof ConfigNode.MapNode nested) {
                if (isRichMessageMap(nested)) {
                    RichMessageSpec spec = parseRichMap(nested);
                    rich.put(path, spec);
                    if (spec.chat() != null) {
                        out.put(path, MessageTemplate.of(spec.chat()));
                    } else if (spec.actionbar() != null) {
                        out.put(path, MessageTemplate.of(spec.actionbar()));
                    } else if (spec.title() != null) {
                        out.put(path, MessageTemplate.of(spec.title()));
                    } else if (spec.bossbar() != null) {
                        out.put(path, MessageTemplate.of(spec.bossbar()));
                    } else {
                        out.put(path, MessageTemplate.EMPTY);
                    }
                } else {
                    collect(path, nested, out, rich);
                }
            } else if (val instanceof ConfigNode.ListNode listNode) {
                StringBuilder joined = new StringBuilder();
                List<ConfigNode> elems = listNode.elements();
                for (int i = 0; i < elems.size(); i++) {
                    if (i > 0) {
                        joined.append('\n');
                    }
                    Object raw = elems.get(i).rawValue();
                    joined.append(raw != null ? String.valueOf(raw) : "");
                }
                out.put(path, MessageTemplate.of(joined.toString()));
            } else if (!(val instanceof ConfigNode.NullNode)) {
                Object raw = val.rawValue();
                out.put(path, MessageTemplate.of(raw != null ? String.valueOf(raw) : ""));
            }
        }
    }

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

    public static final class Builder {
        private final ConfigManager manager;
        private final Path directory;
        private Locale defaultLocale = Locale.US;
        private @Nullable ResourceProvider resourceProvider;
        private DirectoryConfig.DefaultSeedPolicy seedPolicy = DirectoryConfig.DefaultSeedPolicy.FILL_MISSING;
        private String[] defaultResources = new String[0];
        private @Nullable String missingKeyFormat;
        private @Nullable Plugin ownerPlugin;

        private Builder(ConfigManager manager, Path directory) {
            this.manager = Objects.requireNonNull(manager, "manager");
            this.directory = Objects.requireNonNull(directory, "directory");
        }

        public Builder defaultLocale(Locale defaultLocale) {
            this.defaultLocale = Objects.requireNonNull(defaultLocale, "defaultLocale");
            return this;
        }

        public Builder missingKeyFormat(@Nullable String format) {
            this.missingKeyFormat = format;
            return this;
        }

        public Builder plugin(@Nullable Plugin plugin) {
            this.ownerPlugin = plugin;
            return this;
        }

        public Builder defaults(ResourceProvider provider, String... resourcePaths) {
            return defaults(provider, DirectoryConfig.DefaultSeedPolicy.FILL_MISSING, resourcePaths);
        }

        public Builder defaults(
                ResourceProvider provider,
                DirectoryConfig.DefaultSeedPolicy seedPolicy,
                String... resourcePaths
        ) {
            this.resourceProvider = provider;
            this.seedPolicy = seedPolicy;
            this.defaultResources = resourcePaths != null ? resourcePaths : new String[0];
            return this;
        }

        public MessageBundle load() {
            DirectoryConfig.Builder<LocaleEntries> dirBuilder = manager.directory(directory)
                    .factory((id, section) -> flattenSection(section))
                    .fileAsEntry(false);
            if (resourceProvider != null && defaultResources.length > 0) {
                dirBuilder.defaults(resourceProvider, seedPolicy, defaultResources);
            }
            MessageBundle bundle = new MessageBundle(dirBuilder.load(), defaultLocale);
            bundle.setPlugin(ownerPlugin);
            if (missingKeyFormat != null && !missingKeyFormat.isBlank()) {
                bundle.setMissingKeyFormat(missingKeyFormat);
            } else if (bundle.hasKey(defaultLocale, "common.missing-key-format")) {
                bundle.setMissingKeyFormat(bundle.raw(defaultLocale, "common.missing-key-format"));
            } else if (bundle.hasKey(defaultLocale, "missing-key-format")) {
                bundle.setMissingKeyFormat(bundle.raw(defaultLocale, "missing-key-format"));
            }
            return bundle;
        }
    }
}
