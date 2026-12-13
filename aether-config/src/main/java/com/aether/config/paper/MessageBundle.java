package com.aether.config.paper;

import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.DirectoryConfig;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.text.AetherText;
import com.aether.text.CompiledMessage;
import com.aether.text.MiniMessageLinter;
import com.aether.text.RichMessageSpec;
import com.aether.text.SoundSpec;
import com.aether.text.TagArgs;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Multi-locale YAML message bundle built on {@code aether-text}'s load-time {@link CompiledMessage}
 * engine with pre-compiled static {@link Component} prefixes, non-blocking MiniMessage syntax
 * linting via {@link ConfigDiagnostics}, namespace mounting, and native {@code <lang:key>}
 * {@link TagResolver} support.
 */
public final class MessageBundle {

    private static final Set<String> RICH_MESSAGE_KEYS = Set.of(
            "chat", "actionbar", "title", "subtitle", "fade-in", "stay", "fade-out", "sound",
            "bossbar", "bossbar-color", "bossbar-overlay", "bossbar-progress", "bossbar-duration-ms"
    );

    private record LocaleEntries(
            Locale locale,
            Map<String, CompiledMessage> templates,
            Map<String, RichMessageSpec> rich,
            @Nullable Component precompiledPrefix,
            @Nullable CompiledMessage prefixTemplate
    ) {
    }

    private record ResolvedLocale(
            long stamp,
            Map<String, CompiledMessage> templates,
            Map<String, RichMessageSpec> rich,
            @Nullable Component precompiledPrefix,
            @Nullable CompiledMessage prefixTemplate
    ) {
    }

    private final @Nullable DirectoryConfig<LocaleEntries> directory;
    private final @Nullable LocaleEntries inMemoryEntries;
    private volatile Locale defaultLocale;
    private volatile @Nullable String prefixOverrideRaw;
    private volatile @Nullable Component prefixOverrideComponent;
    private volatile @Nullable Plugin ownerPlugin;
    private volatile @Nullable MessageBundle parent;
    private volatile @Nullable java.util.function.Function<Player, Locale> localeResolver;
    private volatile @Nullable com.aether.text.placeholder.registry.PlaceholderPolicy placeholderPolicy;
    private final java.util.concurrent.atomic.AtomicLong version = new java.util.concurrent.atomic.AtomicLong();
    private final com.github.benmanes.caffeine.cache.Cache<Locale, List<String>> localeCandidates =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(128).build();
    private final com.github.benmanes.caffeine.cache.Cache<Locale, ResolvedLocale> resolvedLocales =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(64).build();
    private final ConcurrentHashMap<String, MessageBundle> mountedNamespaces = new ConcurrentHashMap<>();
    private volatile String missingKeyFormat = "<err>Missing message key: {key}</err>";
    private volatile boolean customMissingKeyFormat;

    private MessageBundle(
            @Nullable DirectoryConfig<LocaleEntries> directory,
            @Nullable LocaleEntries inMemoryEntries,
            Locale defaultLocale,
            @Nullable String prefixOverride
    ) {
        this.directory = directory;
        this.inMemoryEntries = inMemoryEntries;
        this.defaultLocale = Objects.requireNonNull(defaultLocale, "defaultLocale");
        setPrefix(prefixOverride);
    }

    private MessageBundle(DirectoryConfig<LocaleEntries> directory, Locale defaultLocale) {
        this(directory, null, defaultLocale, null);
    }

    public static MessageBundle inMemory(Map<String, String> messages, Locale defaultLocale, @Nullable String prefix) {
        Map<String, CompiledMessage> map = new LinkedHashMap<>();
        if (messages != null) {
            for (Map.Entry<String, String> e : messages.entrySet()) {
                map.put(e.getKey(), CompiledMessage.compile(e.getValue(), defaultLocale));
            }
            addMessagesAliases(map);
        }
        CompiledMessage prefTpl = map.get("prefix");
        Component prefComp = (prefTpl != null && !prefTpl.hasExternalPlaceholders() && !prefTpl.isEmpty())
                ? prefTpl.render(defaultLocale) : null;
        LocaleEntries entries = new LocaleEntries(defaultLocale, Collections.unmodifiableMap(map), Map.of(), prefComp, prefTpl);
        return new MessageBundle(null, entries, defaultLocale, prefix);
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

    private void invalidateCaches() {
        version.incrementAndGet();
        localeCandidates.invalidateAll();
        resolvedLocales.invalidateAll();
    }

    public long version() {
        return effectiveStamp(0);
    }

    private long effectiveStamp(int depth) {
        long h = version.get();
        MessageBundle p = this.parent;
        if (p != null && p != this && depth < 16) {
            h = h * 31L + System.identityHashCode(p) * 17L + p.effectiveStamp(depth + 1);
        }
        return h;
    }

    private Locale canonicalCacheLocale(@Nullable Locale locale) {
        if (locale == null || locale.equals(defaultLocale)) {
            return defaultLocale;
        }
        if (directory == null) {
            return parent != null ? parent.canonicalCacheLocale(locale) : defaultLocale;
        }
        Map<String, LocaleEntries> all = directory.all();
        String lang = locale.getLanguage().toLowerCase(Locale.ROOT);
        if (lang.isEmpty()) {
            return defaultLocale;
        }
        String country = locale.getCountry().toUpperCase(Locale.ROOT);
        if (!country.isEmpty() && all.containsKey(lang + "_" + country)) {
            return locale;
        }
        if (all.containsKey(lang)) {
            return Locale.of(lang);
        }
        String prefix = lang + "_";
        for (String key : all.keySet()) {
            if (key.startsWith(prefix)) {
                return Locale.of(lang);
            }
        }
        return parent != null ? parent.canonicalCacheLocale(locale) : defaultLocale;
    }

    private ResolvedLocale resolved(@Nullable Locale locale) {
        Locale eff = canonicalCacheLocale(locale);
        long stamp = effectiveStamp(0);
        ResolvedLocale cached = resolvedLocales.getIfPresent(eff);
        if (cached != null && cached.stamp() == stamp) {
            return cached;
        }
        ResolvedLocale built = buildResolvedLocale(eff, stamp, 0);
        resolvedLocales.put(eff, built);
        return built;
    }

    private ResolvedLocale buildResolvedLocale(Locale eff, long stamp, int depth) {
        java.util.HashMap<String, CompiledMessage> mergedTpl = new java.util.HashMap<>();
        java.util.HashMap<String, RichMessageSpec> mergedRich = new java.util.HashMap<>();
        Component prefComp = null;
        CompiledMessage prefTpl = null;

        if (directory == null) {
            if (inMemoryEntries != null) {
                mergedTpl.putAll(inMemoryEntries.templates());
                mergedRich.putAll(inMemoryEntries.rich());
                prefComp = inMemoryEntries.precompiledPrefix();
                prefTpl = inMemoryEntries.prefixTemplate();
            }
        } else {
            Map<String, LocaleEntries> all = directory.all();
            for (String candidate : candidateLocaleKeys(eff)) {
                LocaleEntries entries = all.get(candidate);
                if (entries == null) continue;
                entries.templates().forEach(mergedTpl::putIfAbsent);
                entries.rich().forEach(mergedRich::putIfAbsent);
                if (prefComp == null && prefTpl == null
                        && (entries.precompiledPrefix() != null || entries.prefixTemplate() != null)) {
                    prefComp = entries.precompiledPrefix();
                    prefTpl = entries.prefixTemplate();
                }
            }
        }

        MessageBundle p = this.parent;
        if (p != null && p != this && depth < 16) {
            ResolvedLocale pr = p.buildResolvedLocale(eff, p.effectiveStamp(depth + 1), depth + 1);
            pr.templates().forEach(mergedTpl::putIfAbsent);
            pr.rich().forEach(mergedRich::putIfAbsent);
            if (prefComp == null && prefTpl == null) {
                prefComp = pr.precompiledPrefix();
                prefTpl = pr.prefixTemplate();
            }
        }

        return new ResolvedLocale(stamp, mergedTpl, mergedRich, prefComp, prefTpl);
    }

    private static <T> void addMessagesAliases(Map<String, T> map) {
        List<Map.Entry<String, T>> aliases = null;
        for (Map.Entry<String, T> e : map.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("messages.")) {
                String shortKey = k.substring(9);
                if (!map.containsKey(shortKey)) {
                    if (aliases == null) aliases = new ArrayList<>();
                    aliases.add(Map.entry(shortKey, e.getValue()));
                }
            }
        }
        if (aliases != null) {
            for (Map.Entry<String, T> e : aliases) {
                map.putIfAbsent(e.getKey(), e.getValue());
            }
        }
    }

    public void setDefaultLocale(Locale defaultLocale) {
        this.defaultLocale = Objects.requireNonNull(defaultLocale, "defaultLocale");
        invalidateCaches();
    }

    public ConfigDiagnostics diagnostics() {
        return directory != null ? directory.diagnostics() : new ConfigDiagnostics();
    }

    public ReloadResult<Map<String, Map<String, CompiledMessage>>> reload() {
        if (directory == null) {
            return new ReloadResult<>(true, false, Map.of(), new ConfigDiagnostics());
        }
        var result = unwrapReloadResult(directory.reload());
        invalidateCaches();
        return result;
    }

    public CompletableFuture<ReloadResult<Map<String, Map<String, CompiledMessage>>>> reloadAsync(Executor executor) {
        if (directory == null) {
            return CompletableFuture.completedFuture(new ReloadResult<>(true, false, Map.of(), new ConfigDiagnostics()));
        }
        return directory.reloadAsync(executor).thenApply(result -> {
            invalidateCaches();
            return unwrapReloadResult(result);
        });
    }

    private static ReloadResult<Map<String, Map<String, CompiledMessage>>> unwrapReloadResult(
            ReloadResult<Map<String, LocaleEntries>> raw
    ) {
        Map<String, Map<String, CompiledMessage>> mapped = new LinkedHashMap<>();
        if (raw.value() != null) {
            raw.value().forEach((k, v) -> mapped.put(k, v != null ? v.templates() : Map.of()));
        }
        return new ReloadResult<>(raw.success(), raw.changed(), Collections.unmodifiableMap(mapped), raw.diagnostics());
    }

    public void setMissingKeyFormat(@Nullable String format) {
        if (format == null || format.isBlank()) {
            this.missingKeyFormat = "<err>Missing message key: {key}</err>";
            this.customMissingKeyFormat = false;
        } else {
            this.missingKeyFormat = format;
            this.customMissingKeyFormat = true;
        }
    }

    public String missingKeyFormat() {
        return missingKeyFormat;
    }

    public void setPlugin(@Nullable Plugin plugin) {
        this.ownerPlugin = plugin;
        if (plugin != null && AetherText.plugin() == null) {
            AetherText.setPlugin(plugin);
        }
    }

    public void setParent(@Nullable MessageBundle parent) {
        this.parent = (parent == this) ? null : parent;
        invalidateCaches();
    }

    public @Nullable MessageBundle parent() {
        return parent;
    }

    public void setLocaleResolver(@Nullable java.util.function.Function<Player, Locale> localeResolver) {
        this.localeResolver = localeResolver;
    }

    public void setPlaceholderPolicy(com.aether.text.placeholder.registry.PlaceholderPolicy policy) {
        this.placeholderPolicy = policy;
    }

    public @Nullable ExternalPlaceholderBackend externalPlaceholderBackend() {
        return effectiveExternalPlaceholderBackend();
    }

    private @Nullable ExternalPlaceholderBackend effectiveExternalPlaceholderBackend() {
        var policy = this.placeholderPolicy;
        if (policy != null) {
            return AetherText.placeholderView(policy);
        }
        MessageBundle p = this.parent;
        if (p != null) {
            ExternalPlaceholderBackend parentBackend = p.effectiveExternalPlaceholderBackend();
            if (parentBackend != null) {
                return parentBackend;
            }
        }
        return ownerPlugin == null ? AetherText.externalPlaceholderBackend()
                : AetherText.externalPlaceholderBackend(ownerPlugin);
    }

    public String applyExternalPlaceholders(@Nullable OfflinePlayer player, String text) {
        return applyExternalPlaceholders(player, player instanceof Player p ? p : null, text);
    }

    public String applyExternalPlaceholders(@Nullable OfflinePlayer owner, @Nullable Player viewer, String text) {
        if (text == null || text.isEmpty()) {
            return text != null ? text : "";
        }
        ExternalPlaceholderBackend backend = effectiveExternalPlaceholderBackend();
        if (backend == null || !backend.isAvailable()) {
            return text;
        }
        return com.aether.text.placeholder.CompiledPlaceholderTemplate.compileCached(text)
                .evaluatePlain(backend, owner, viewer);
    }

    public Component renderExternal(
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            String raw,
            TagResolver... resolvers
    ) {
        Locale loc = viewer != null ? resolveLocale(viewer) : defaultLocale;
        return AetherText.withPlaceholderBackend(effectiveExternalPlaceholderBackend(),
                () -> AetherText.renderFor(owner, viewer, loc, raw, resolvers));
    }

    public Locale resolveLocale(@Nullable Player player) {
        if (player == null) {
            return defaultLocale;
        }
        var resolver = this.localeResolver;
        if (resolver != null) {
            try {
                Locale custom = resolver.apply(player);
                if (custom != null) {
                    return custom;
                }
            } catch (Throwable ignored) {
            }
        }
        return player.locale();
    }

    public Locale resolveLocale(@Nullable CommandSender sender) {
        return sender instanceof Player p ? resolveLocale(p) : defaultLocale;
    }

    public AutoCloseable mountNamespace(String namespace, MessageBundle child) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(child, "child");
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Namespace must not be blank");
        }
        mountedNamespaces.put(norm, child);
        return () -> mountedNamespaces.remove(norm, child);
    }

    public boolean unmountNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return false;
        }
        return mountedNamespaces.remove(namespace.trim().toLowerCase(Locale.ROOT)) != null;
    }

    public @Nullable MessageBundle mountedNamespace(@Nullable String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return null;
        }
        return mountedNamespaces.get(namespace.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Exposes this bundle (and all mounted child namespaces) as a native MiniMessage
     * {@code <lang:key>} / {@code <lang:ns:key>} {@link TagResolver}, eliminating multi-pass
     * string expansion in declarative GUIs and nested templates.
     */
    public TagResolver asLangTagResolver(@Nullable Locale locale, TagResolver... nestedResolvers) {
        Locale effLocale = locale != null ? locale : defaultLocale;
        TagResolver nested = TagArgs.combine(nestedResolvers);
        return TagResolver.resolver("lang", (args, ctx) -> {
            if (!args.hasNext()) {
                return null;
            }
            StringBuilder sb = new StringBuilder(args.pop().value());
            while (args.hasNext()) {
                sb.append(':').append(args.pop().value());
            }
            String key = sb.toString().trim();
            if (key.isEmpty() || !hasKey(effLocale, key)) {
                return null;
            }
            return Tag.selfClosingInserting(render(effLocale, key, nested));
        });
    }

    public CompiledMessage template(@Nullable Locale locale, String key) {
        MessageBundle mounted = resolveMountedBundle(key);
        if (mounted != null) {
            return mounted.template(locale, stripNamespace(key));
        }
        CompiledMessage tpl = resolved(locale).templates().get(key);
        if (tpl != null) {
            return tpl;
        }
        return CompiledMessage.compile(missingKeyFormat.replace("{key}", key).replace("<key>", key), locale);
    }

    public @Nullable RichMessageSpec richMessage(@Nullable Locale locale, String key) {
        MessageBundle mounted = resolveMountedBundle(key);
        if (mounted != null) {
            return mounted.richMessage(locale, stripNamespace(key));
        }
        return resolved(locale).rich().get(key);
    }

    public boolean hasKey(@Nullable Locale locale, String key) {
        MessageBundle mounted = resolveMountedBundle(key);
        if (mounted != null) {
            return mounted.hasKey(locale, stripNamespace(key));
        }
        ResolvedLocale r = resolved(locale);
        return r.templates().containsKey(key) || r.rich().containsKey(key);
    }

    public List<Locale> loadedLocales() {
        if (directory == null) {
            return List.of(defaultLocale);
        }
        List<Locale> list = directory.all().values().stream().map(LocaleEntries::locale).distinct().toList();
        return list.isEmpty() ? List.of(defaultLocale) : list;
    }

    public List<Locale> missingLocales(String key) {
        MessageBundle mounted = resolveMountedBundle(key);
        if (mounted != null) return mounted.missingLocales(stripNamespace(key));
        if (directory == null) return hasKey(defaultLocale, key) ? List.of() : List.of(defaultLocale);
        return directory.all().values().stream().map(LocaleEntries::locale).distinct()
                .filter(locale -> !hasExactKey(locale, key)).toList();
    }

    private boolean hasExactKey(Locale locale, String key) {
        if (directory == null) {
            return inMemoryEntries != null && inMemoryEntries.templates().containsKey(key);
        }
        boolean local = directory.all().values().stream().anyMatch(entry -> locale.equals(entry.locale())
                && (entry.templates().containsKey(key) || entry.rich().containsKey(key)));
        MessageBundle fallback = parent;
        return local || fallback != null && fallback != this && fallback.hasExactKey(locale, key);
    }

    public void setPrefix(@Nullable String prefix) {
        this.prefixOverrideRaw = prefix;
        this.prefixOverrideComponent = (prefix != null && !prefix.isEmpty())
                ? AetherText.render(defaultLocale, prefix) : null;
    }

    public String prefix(@Nullable Locale locale) {
        String override = this.prefixOverrideRaw;
        if (override != null) {
            return override;
        }
        CompiledMessage tpl = resolved(locale).templates().get("prefix");
        return tpl != null ? tpl.raw() : "";
    }

    public @Nullable Component prefixComponent(@Nullable Locale locale, @Nullable OfflinePlayer target, @Nullable Player viewer) {
        if (prefixOverrideRaw != null) {
            return prefixOverrideComponent;
        }
        Locale eff = locale != null ? locale : defaultLocale;
        ResolvedLocale r = resolved(eff);
        if (r.precompiledPrefix() != null) {
            return r.precompiledPrefix();
        }
        if (r.prefixTemplate() != null) {
            return r.prefixTemplate().renderWithPrefix(eff, null, effectiveExternalPlaceholderBackend(), target, viewer);
        }
        return null;
    }

    public String raw(String key) {
        return raw(defaultLocale, key);
    }

    public String raw(String key, String fallback) {
        return raw(defaultLocale, key, fallback);
    }

    public String raw(@Nullable Locale locale, String key) {
        String raw = rawOrNull(locale, key);
        return raw == null ? "" : raw;
    }

    public String raw(@Nullable Locale locale, String key, String fallback) {
        String raw = rawOrNull(locale, key);
        return (raw != null && !raw.isBlank()) ? raw : fallback;
    }

    public String raw(@Nullable CommandSender sender, String key) {
        return raw(resolveLocale(sender), key);
    }

    public String raw(@Nullable CommandSender sender, String key, String fallback) {
        return raw(resolveLocale(sender), key, fallback);
    }

    /** Resolves inline MiniMessage or {@code lang:<key>} references against this bundle. */
    public String resolveMarkup(@Nullable Locale locale, @Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        if (raw.startsWith("lang:")) {
            return raw(locale, raw.substring("lang:".length()).trim());
        }
        return raw;
    }

    public @Nullable String rawOrNull(@Nullable Locale locale, String key) {
        MessageBundle mounted = resolveMountedBundle(key);
        if (mounted != null) {
            return mounted.rawOrNull(locale, stripNamespace(key));
        }
        CompiledMessage tpl = resolved(locale).templates().get(key);
        return tpl != null ? tpl.raw() : null;
    }

    public List<String> list(String key) {
        return list(defaultLocale, key);
    }

    public List<String> list(@Nullable Locale locale, String key) {
        String r = raw(locale, key);
        return r.isEmpty() ? List.of() : List.of(r.split("\n"));
    }

    public Component render(String key, TagResolver... resolvers) {
        return render(defaultLocale, key, resolvers);
    }

    public Component render(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        return render(resolveLocale(sender), key, resolvers);
    }

    public Component render(@Nullable Locale locale, String key, TagResolver... resolvers) {
        Locale eff = locale != null ? locale : defaultLocale;
        CompiledMessage tpl = template(eff, key);
        if (tpl.isEmpty()) {
            return Component.empty();
        }
        Component pref = tpl.hasExplicitPrefixTag() ? prefixComponent(eff, null, null) : null;
        return tpl.renderWithPrefix(eff, pref, effectiveExternalPlaceholderBackend(), null, null, resolvers);
    }

    public Component renderArgs(@Nullable Locale locale, String key, Object... keyValues) {
        return render(locale, key, TagArgs.of(keyValues));
    }

    public Component renderArgs(@Nullable CommandSender sender, String key, Object... keyValues) {
        return render(resolveLocale(sender), key, TagArgs.of(keyValues));
    }

    public Component message(String key, TagResolver... resolvers) {
        return message(defaultLocale, key, resolvers);
    }

    public Component message(@Nullable Locale locale, String key, TagResolver... resolvers) {
        return messageFor(null, locale, key, resolvers);
    }

    public Component messageFor(@Nullable OfflinePlayer target, @Nullable Locale locale, String key, TagResolver... resolvers) {
        Locale eff = locale != null ? locale : defaultLocale;
        MessageBundle mounted = resolveMountedBundle(key);
        CompiledMessage tpl;
        if (mounted != null) {
            String subKey = stripNamespace(key);
            tpl = mounted.resolved(eff).templates().get(subKey);
            if (tpl == null) {
                tpl = customMissingKeyFormat
                        ? CompiledMessage.compile(missingKeyFormat.replace("{key}", key).replace("<key>", key), eff)
                        : CompiledMessage.compile(key, eff);
            }
        } else {
            tpl = resolved(eff).templates().get(key);
            if (tpl == null) {
                tpl = customMissingKeyFormat
                        ? CompiledMessage.compile(missingKeyFormat.replace("{key}", key).replace("<key>", key), eff)
                        : CompiledMessage.compile(key, eff);
            }
        }
        if (tpl.isEmpty()) {
            return Component.empty();
        }
        Player viewer = target instanceof Player p ? p : (target != null ? target.getPlayer() : null);
        Component pref = ("prefix".equals(key) || tpl.suppressPrefix()) ? null : prefixComponent(eff, target, viewer);
        return tpl.renderWithPrefix(eff, pref, effectiveExternalPlaceholderBackend(), target, viewer, resolvers);
    }

    public void send(@Nullable Audience audience, @Nullable Locale locale, String key, TagResolver... resolvers) {
        if (audience == null) {
            return;
        }
        Locale eff = locale != null ? locale : defaultLocale;
        OfflinePlayer placeholderTarget = audience instanceof OfflinePlayer op ? op : null;
        Player viewerTarget = audience instanceof Player p ? p : null;
        ExternalPlaceholderBackend extBackend = effectiveExternalPlaceholderBackend();
        RichMessageSpec rich = richMessage(eff, key);
        if (rich != null) {
            Component pref = "prefix".equals(key) ? null : prefixComponent(eff, placeholderTarget, viewerTarget);
            rich.deliver(audience, eff, pref, TagArgs.combine(resolvers), ownerPlugin, extBackend, placeholderTarget, viewerTarget);
            return;
        }
        Component rendered = messageFor(placeholderTarget, eff, key, resolvers);
        if (!rendered.equals(Component.empty())) {
            audience.sendMessage(rendered);
        }
    }

    public void send(@Nullable Player player, String key, TagResolver... resolvers) {
        if (player != null) {
            send((Audience) player, resolveLocale(player), key, resolvers);
        }
    }

    public void send(@Nullable CommandSender sender, String key, TagResolver... resolvers) {
        if (sender != null) {
            Locale loc = sender instanceof Player p ? resolveLocale(p) : defaultLocale;
            send((Audience) sender, loc, key, resolvers);
        }
    }

    public void sendArgs(@Nullable CommandSender sender, String key, Object... keyValues) {
        send(sender, key, TagArgs.of(keyValues));
    }

    public Component deserialize(@Nullable String miniMessage, TagResolver... resolvers) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        TagResolver combined = TagArgs.combine(resolvers);
        if (miniMessage.contains("<prefix>") || miniMessage.contains("{prefix}")) {
            Component pref = prefixComponent(defaultLocale, null, null);
            if (pref != null && !pref.equals(Component.empty())) {
                TagResolver prefRes = Placeholder.component("prefix", pref);
                combined = (combined == TagResolver.empty()) ? prefRes : TagResolver.resolver(prefRes, combined);
            }
        }
        return AetherText.renderNoItalic(defaultLocale, miniMessage, combined);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... resolvers) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        TagResolver base = TagArgs.combine(resolvers);
        TagResolver withPrefix = null;
        Locale def = defaultLocale;
        List<Component> out = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.isEmpty()) {
                out.add(Component.empty());
                continue;
            }
            TagResolver eff = base;
            if (line.contains("<prefix>") || line.contains("{prefix}")) {
                if (withPrefix == null) {
                    Component pref = prefixComponent(def, null, null);
                    if (pref != null && !pref.equals(Component.empty())) {
                        TagResolver prefRes = Placeholder.component("prefix", pref);
                        withPrefix = (base == TagResolver.empty()) ? prefRes : TagResolver.resolver(prefRes, base);
                    } else {
                        withPrefix = base;
                    }
                }
                eff = withPrefix;
            }
            out.add(AetherText.renderNoItalic(def, line, eff));
        }
        return out;
    }

    public static TagResolver unparsed(String key, String value) {
        return Placeholder.unparsed(key, value != null ? value : "");
    }

    public static TagResolver unparsed(String key, @Nullable Object value) {
        return Placeholder.unparsed(key, value != null ? String.valueOf(value) : "");
    }

    public static TagResolver parsed(String key, String value) {
        return Placeholder.parsed(key, value != null ? value : "");
    }

    public static TagResolver component(String key, Component value) {
        return Placeholder.component(key, value != null ? value : Component.empty());
    }

    public static String normalizePlaceholders(@Nullable String input) {
        return AetherText.normalizePlaceholders(input);
    }

    public static String normalizePlaceholders(@Nullable String input, @Nullable TagResolver resolver) {
        return AetherText.normalizePlaceholders(input, resolver);
    }

    private @Nullable MessageBundle resolveMountedBundle(@Nullable String key) {
        if (key == null || mountedNamespaces.isEmpty()) {
            return null;
        }
        int colon = key.indexOf(':');
        if (colon <= 0 || colon >= key.length() - 1) {
            return null;
        }
        String ns = key.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        return mountedNamespaces.get(ns);
    }

    private static String stripNamespace(String key) {
        int colon = key.indexOf(':');
        return colon > 0 && colon < key.length() - 1 ? key.substring(colon + 1) : key;
    }

    private List<String> candidateLocaleKeys(Locale locale) {
        return localeCandidates.get(locale, this::computeLocaleKeys);
    }

    private List<String> computeLocaleKeys(Locale locale) {
        List<String> candidates = new ArrayList<>(4);
        String lang = locale.getLanguage().toLowerCase(Locale.ROOT);
        String country = locale.getCountry().toUpperCase(Locale.ROOT);
        if (!lang.isEmpty() && !country.isEmpty()) {
            candidates.add(lang + "_" + country);
        }
        if (!lang.isEmpty()) {
            candidates.add(lang);
            String prefix = lang + "_";
            if (directory != null) {
                for (String key : directory.all().keySet()) {
                    if (key.startsWith(prefix) && !candidates.contains(key)) {
                        candidates.add(key);
                    }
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
        return List.copyOf(candidates);
    }

    private static LocaleEntries flattenSection(String localeId, ConfigSection root) {
        Locale loc = Locale.forLanguageTag(AetherDataLayout.normalizeLocale(localeId).replace('_', '-'));
        Map<String, CompiledMessage> out = new LinkedHashMap<>();
        Map<String, RichMessageSpec> rich = new LinkedHashMap<>();
        collect("", root.node(), loc, root.diagnostics(), out, rich);
        addMessagesAliases(out);
        addMessagesAliases(rich);

        CompiledMessage prefTpl = out.get("prefix");
        Component precompiledPrefix = (prefTpl != null && !prefTpl.isEmpty() && !prefTpl.hasExternalPlaceholders())
                ? prefTpl.render(loc)
                : null;
        return new LocaleEntries(loc, Collections.unmodifiableMap(out), Collections.unmodifiableMap(rich), precompiledPrefix, prefTpl);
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

    private static RichMessageSpec parseRichMap(ConfigNode.MapNode node, Locale locale, String path, ConfigDiagnostics diagnostics) {
        String chat = extractRichText(node.child("chat"));
        String actionbar = extractRichText(node.child("actionbar"));
        String title = extractRichText(node.child("title"));
        String subtitle = extractRichText(node.child("subtitle"));
        long fadeIn = parseRichLong(node.child("fade-in"), RichMessageSpec.DEFAULT_FADE_IN_MS);
        long stay = parseRichLong(node.child("stay"), RichMessageSpec.DEFAULT_STAY_MS);
        long fadeOut = parseRichLong(node.child("fade-out"), RichMessageSpec.DEFAULT_FADE_OUT_MS);
        SoundSpec sound = PaperCodecs.decodeSoundNode(node.child("sound"));
        String bossbar = extractRichText(node.child("bossbar"));
        BossBar.Color barColor = RichMessageSpec.parseBossBarColor(extractRichText(node.child("bossbar-color")), BossBar.Color.PURPLE);
        BossBar.Overlay barOverlay = RichMessageSpec.parseBossBarOverlay(extractRichText(node.child("bossbar-overlay")), BossBar.Overlay.PROGRESS);
        float barProgress = (float) parseRichDouble(node.child("bossbar-progress"), 1.0);
        long barDuration = parseRichLong(node.child("bossbar-duration-ms"), RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS);

        lintEntry(diagnostics, node, path + ".chat", chat);
        lintEntry(diagnostics, node, path + ".actionbar", actionbar);
        lintEntry(diagnostics, node, path + ".title", title);
        lintEntry(diagnostics, node, path + ".subtitle", subtitle);
        lintEntry(diagnostics, node, path + ".bossbar", bossbar);

        return new RichMessageSpec(
                chat, actionbar, title, subtitle, fadeIn, stay, fadeOut, sound,
                bossbar, barColor, barOverlay, barProgress, barDuration, locale
        );
    }

    private static void collect(
            String prefix,
            ConfigNode.MapNode node,
            Locale locale,
            ConfigDiagnostics diagnostics,
            Map<String, CompiledMessage> out,
            Map<String, RichMessageSpec> rich
    ) {
        for (ConfigNode.MapEntry entry : node.entries().values()) {
            String path = prefix.isEmpty() ? entry.key() : prefix + "." + entry.key();
            ConfigNode val = entry.value();
            if (val instanceof ConfigNode.MapNode nested) {
                if (isRichMessageMap(nested)) {
                    RichMessageSpec spec = parseRichMap(nested, locale, path, diagnostics);
                    rich.put(path, spec);
                    if (spec.compiledChat() != null) out.put(path, spec.compiledChat());
                    else if (spec.compiledActionbar() != null) out.put(path, spec.compiledActionbar());
                    else if (spec.compiledTitle() != null) out.put(path, spec.compiledTitle());
                    else if (spec.compiledBossbar() != null) out.put(path, spec.compiledBossbar());
                    else out.put(path, CompiledMessage.EMPTY);
                } else {
                    collect(path, nested, locale, diagnostics, out, rich);
                }
            } else if (val instanceof ConfigNode.ListNode listNode) {
                StringBuilder joined = new StringBuilder();
                List<ConfigNode> elems = listNode.elements();
                for (int i = 0; i < elems.size(); i++) {
                    if (i > 0) joined.append('\n');
                    Object raw = elems.get(i).rawValue();
                    joined.append(raw != null ? String.valueOf(raw) : "");
                }
                String text = joined.toString();
                lintEntry(diagnostics, val, path, text);
                out.put(path, CompiledMessage.compile(text, locale));
            } else if (!(val instanceof ConfigNode.NullNode)) {
                Object raw = val.rawValue();
                String text = raw != null ? String.valueOf(raw) : "";
                lintEntry(diagnostics, val, path, text);
                out.put(path, CompiledMessage.compile(text, locale));
            }
        }
    }

    private static void lintEntry(@Nullable ConfigDiagnostics diagnostics, ConfigNode node, String path, @Nullable String text) {
        if (diagnostics == null || text == null || text.isEmpty()) {
            return;
        }
        List<MiniMessageLinter.LintIssue> issues = MiniMessageLinter.lint(text);
        for (MiniMessageLinter.LintIssue issue : issues) {
            diagnostics.warn(
                    DiagnosticCategory.VALIDATION,
                    node.span(),
                    path,
                    "MiniMessage syntax warning: " + issue.message()
            );
        }
    }

    private static @Nullable String extractRichText(@Nullable ConfigNode node) {
        if (node == null || node instanceof ConfigNode.NullNode) return null;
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
        if (node == null || node instanceof ConfigNode.NullNode) return fallback;
        Object raw = node.rawValue();
        if (raw instanceof Number n) return n.longValue();
        if (raw != null) {
            try { return Long.parseLong(String.valueOf(raw).trim()); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static double parseRichDouble(@Nullable ConfigNode node, double fallback) {
        if (node == null || node instanceof ConfigNode.NullNode) return fallback;
        Object raw = node.rawValue();
        if (raw instanceof Number n) return n.doubleValue();
        if (raw != null) {
            try { return Double.parseDouble(String.valueOf(raw).trim()); } catch (NumberFormatException ignored) {}
        }
        return fallback;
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
        private @Nullable MessageBundle parent;
        private @Nullable java.util.function.Function<Player, Locale> localeResolver;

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

        public Builder parent(@Nullable MessageBundle parent) {
            this.parent = parent;
            return this;
        }

        public Builder localeResolver(@Nullable java.util.function.Function<Player, Locale> localeResolver) {
            this.localeResolver = localeResolver;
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
                    .factory(MessageBundle::flattenSection)
                    .fileAsEntry(false);
            if (resourceProvider != null && defaultResources.length > 0) {
                dirBuilder.defaults(resourceProvider, seedPolicy, defaultResources);
            }
            MessageBundle bundle = new MessageBundle(dirBuilder.load(), defaultLocale);
            bundle.setPlugin(ownerPlugin);
            bundle.setParent(parent);
            bundle.setLocaleResolver(localeResolver);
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
