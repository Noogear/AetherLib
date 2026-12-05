package com.aether.hook.placeholder;

import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.hook.DeferredPluginHook;
import me.clip.placeholderapi.expansion.Cacheable;
import me.clip.placeholderapi.expansion.Cleanable;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.clip.placeholderapi.expansion.Relational;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Single ecosystem PlaceholderAPI bridge providing:
 * <ul>
 *   <li>O(1) outbound namespace routing ({@code %<id>_<ns>_<key>%}) with optional short-TTL result caching</li>
 *   <li>Outbound {@link Relational} placeholder export ({@code %rel_<id>_<key>%})</li>
 *   <li>Lifecycle integration with PAPI's {@link Cacheable}, {@link Cleanable}, and {@code /papi info} placeholder docs</li>
 *   <li>Zero-hard-dependency lock-free inbound engine access ({@link #attachExternalEngine(Plugin)})</li>
 * </ul>
 */
public final class ModularPlaceholderBridge {

    @FunctionalInterface
    public interface PlaceholderResolver {
        @Nullable String resolve(@Nullable OfflinePlayer player, String params);
    }

    @FunctionalInterface
    public interface RelationalResolver {
        @Nullable String resolve(Player viewer, Player target, String params);
    }

    private record RelCacheKey(UUID targetId, String params) {
    }

    private record CacheEntry(@Nullable String value, long expiresAtMs) {
    }

    private static final int MAX_GLOBAL_CACHE_ENTRIES = 512;
    private static final int MAX_PLAYER_CACHE_BUCKETS = 4096;
    private static final int MAX_PER_PLAYER_CACHE_ENTRIES = 128;
    private static final int MAX_PER_VIEWER_REL_ENTRIES = 1024;

    private final String identifier;
    private final String author;
    private final String version;

    private volatile @Nullable PlaceholderResolver rootResolver;
    private volatile @Nullable RelationalResolver rootRelationalResolver;
    private volatile boolean hasMultiSegmentNamespace;
    private volatile boolean hasMultiSegmentRelNamespace;
    private volatile long outboundCacheTtlMs;
    private volatile long relationalCacheTtlOverrideMs = -1L;

    private final ConcurrentHashMap<String, PlaceholderResolver> namespaces = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> namespaceCacheTtls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RelationalResolver> relationalNamespaces = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CacheEntry> globalCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, CacheEntry>> playerCaches = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<RelCacheKey, CacheEntry>> relationalCaches = new ConcurrentHashMap<>();
    private final CopyOnWriteArraySet<String> placeholderDocs = new CopyOnWriteArraySet<>();

    private volatile @Nullable Object activeExpansion;

    public ModularPlaceholderBridge(String identifier, String author, String version) {
        this.identifier = Objects.requireNonNull(identifier, "identifier").trim().toLowerCase(Locale.ROOT);
        this.author = Objects.requireNonNull(author, "author");
        this.version = Objects.requireNonNull(version, "version");
    }

    public String identifier() {
        return identifier;
    }

    public void setRootResolver(@Nullable PlaceholderResolver rootResolver) {
        this.rootResolver = rootResolver;
    }

    public void setRootRelationalResolver(@Nullable RelationalResolver rootRelationalResolver) {
        this.rootRelationalResolver = rootRelationalResolver;
    }

    /**
     * Enables an optional default short-TTL outbound cache (milliseconds, {@code 0} disables)
     * protecting expensive placeholders queried at 20Hz by scoreboard/TAB plugins.
     * Also acts as the default TTL for relational placeholders unless overridden via
     * {@link #setRelationalCacheTtlMs(long)}.
     */
    public void setOutboundCacheTtlMs(long ttlMs) {
        this.outboundCacheTtlMs = Math.max(0L, ttlMs);
        if (this.outboundCacheTtlMs == 0L) {
            globalCache.clear();
            playerCaches.clear();
            if (this.relationalCacheTtlOverrideMs < 0L) {
                relationalCaches.clear();
            }
        }
    }

    public long outboundCacheTtlMs() {
        return outboundCacheTtlMs;
    }

    /**
     * Overrides the short-TTL cache duration for relational ({@code %rel_<id>_*%}) placeholders.
     * Pass {@code 0} to disable relational caching independently of {@link #setOutboundCacheTtlMs(long)}.
     */
    public void setRelationalCacheTtlMs(long ttlMs) {
        this.relationalCacheTtlOverrideMs = Math.max(0L, ttlMs);
        if (this.relationalCacheTtlOverrideMs == 0L) {
            relationalCaches.clear();
        }
    }

    public long relationalCacheTtlMs() {
        long override = this.relationalCacheTtlOverrideMs;
        return override >= 0L ? override : this.outboundCacheTtlMs;
    }

    public void registerPlaceholderDocs(Collection<String> docs) {
        if (docs == null || docs.isEmpty()) {
            return;
        }
        for (String doc : docs) {
            if (doc != null && !doc.isBlank()) {
                placeholderDocs.add(doc.trim());
            }
        }
    }

    public List<String> registeredPlaceholderDocs() {
        return List.copyOf(placeholderDocs);
    }

    public AutoCloseable registerNamespace(String namespace, PlaceholderResolver resolver) {
        return registerCachedNamespace(namespace, -1L, resolver);
    }

    public AutoCloseable registerCachedNamespace(String namespace, long cacheTtlMs, PlaceholderResolver resolver) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(resolver, "resolver");
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Placeholder namespace must not be blank");
        }
        namespaces.put(norm, resolver);
        if (cacheTtlMs >= 0L) {
            namespaceCacheTtls.put(norm, cacheTtlMs);
        } else {
            namespaceCacheTtls.remove(norm);
        }
        recomputeMultiSegmentFlags();
        return () -> {
            if (namespaces.remove(norm, resolver)) {
                namespaceCacheTtls.remove(norm);
                recomputeMultiSegmentFlags();
            }
        };
    }

    public boolean unregisterNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return false;
        }
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        boolean removed = namespaces.remove(norm) != null;
        if (removed) {
            namespaceCacheTtls.remove(norm);
            recomputeMultiSegmentFlags();
        }
        return removed;
    }

    public AutoCloseable registerRelationalNamespace(String namespace, RelationalResolver resolver) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(resolver, "resolver");
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Relational placeholder namespace must not be blank");
        }
        relationalNamespaces.put(norm, resolver);
        recomputeMultiSegmentFlags();
        return () -> {
            if (relationalNamespaces.remove(norm, resolver)) {
                recomputeMultiSegmentFlags();
            }
        };
    }

    public boolean unregisterRelationalNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return false;
        }
        boolean removed = relationalNamespaces.remove(namespace.trim().toLowerCase(Locale.ROOT)) != null;
        if (removed) {
            recomputeMultiSegmentFlags();
        }
        return removed;
    }

    public Set<String> registeredNamespaces() {
        return Set.copyOf(namespaces.keySet());
    }

    public Set<String> registeredRelationalNamespaces() {
        return Set.copyOf(relationalNamespaces.keySet());
    }

    public void invalidateCache() {
        globalCache.clear();
        playerCaches.clear();
        relationalCaches.clear();
    }

    public void invalidatePlayerCache(@Nullable UUID playerId) {
        if (playerId == null) {
            return;
        }
        playerCaches.remove(playerId);
        relationalCaches.remove(playerId);
    }

    /**
     * Event-driven targeted invalidation: removes only cached entries belonging to {@code namespace}
     * (and root entries if {@code namespace} is null/blank) for {@code playerId}.
     */
    public void invalidatePlayer(@Nullable UUID playerId, @Nullable String namespace) {
        if (playerId == null) {
            return;
        }
        if (namespace == null || namespace.isBlank()) {
            invalidatePlayerCache(playerId);
            return;
        }
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        String prefix = norm + "_";
        ConcurrentHashMap<String, CacheEntry> bucket = playerCaches.get(playerId);
        if (bucket != null) {
            bucket.keySet().removeIf(key -> key.equals(norm) || key.startsWith(prefix));
        }
        ConcurrentHashMap<RelCacheKey, CacheEntry> relBucket = relationalCaches.get(playerId);
        if (relBucket != null) {
            relBucket.keySet().removeIf(k -> k.params().equals(norm) || k.params().startsWith(prefix));
        }
    }

    /**
     * Event-driven targeted invalidation across global and all player buckets for a single namespace
     * (e.g. bank ranking / island tax / upgrade level changes).
     */
    public void invalidateGlobal(@Nullable String namespace) {
        if (namespace == null || namespace.isBlank()) {
            invalidateCache();
            return;
        }
        String norm = namespace.trim().toLowerCase(Locale.ROOT);
        String prefix = norm + "_";
        globalCache.keySet().removeIf(key -> key.equals(norm) || key.startsWith(prefix));
        for (ConcurrentHashMap<String, CacheEntry> bucket : playerCaches.values()) {
            bucket.keySet().removeIf(key -> key.equals(norm) || key.startsWith(prefix));
        }
        for (ConcurrentHashMap<RelCacheKey, CacheEntry> relBucket : relationalCaches.values()) {
            relBucket.keySet().removeIf(k -> k.params().equals(norm) || k.params().startsWith(prefix));
        }
    }

    public void invalidateRelational(@Nullable UUID playerId) {
        if (playerId == null) {
            relationalCaches.clear();
            return;
        }
        relationalCaches.remove(playerId);
        for (ConcurrentHashMap<RelCacheKey, CacheEntry> relBucket : relationalCaches.values()) {
            relBucket.keySet().removeIf(k -> playerId.equals(k.targetId()));
        }
    }

    /**
     * Resolves a standard placeholder parameter string in O(1) without requiring PlaceholderAPI at runtime.
     */
    public @Nullable String resolve(@Nullable OfflinePlayer player, @Nullable String params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        String norm = normalizeKey(params);
        if (norm.isEmpty()) {
            return "";
        }

        String matchedNs = matchNamespace(norm, namespaces, hasMultiSegmentNamespace);
        long effectiveTtl = resolveEffectiveTtl(matchedNs);
        UUID playerId = player != null ? player.getUniqueId() : null;
        ConcurrentHashMap<String, CacheEntry> bucket = null;
        long nowMs = 0L;
        if (effectiveTtl > 0L) {
            nowMs = System.currentTimeMillis();
            bucket = playerId != null ? playerCaches.get(playerId) : globalCache;
            if (bucket != null) {
                CacheEntry entry = bucket.get(norm);
                if (entry != null && nowMs < entry.expiresAtMs()) {
                    return entry.value();
                }
            }
        }

        String result = null;
        if (matchedNs != null) {
            PlaceholderResolver resolver = namespaces.get(matchedNs);
            if (resolver != null) {
                String subKey = norm.length() == matchedNs.length() ? "" : norm.substring(matchedNs.length() + 1);
                result = resolver.resolve(player, subKey);
            }
        }
        if (result == null) {
            PlaceholderResolver root = this.rootResolver;
            if (root != null) {
                result = root.resolve(player, norm);
            }
        }

        if (effectiveTtl > 0L) {
            storeStandardCache(playerId, bucket, norm, result, nowMs, effectiveTtl);
        }
        return result;
    }

    /**
     * Resolves a relational placeholder parameter string ({@code %rel_<id>_<params>%}) in O(1),
     * backed by a per-viewer short-TTL cache to protect against O(N^2) TAB/nametag refreshes.
     */
    public @Nullable String resolveRelational(
            @Nullable Player viewer,
            @Nullable Player target,
            @Nullable String params
    ) {
        if (viewer == null || target == null || params == null || params.isEmpty()) {
            return null;
        }
        String norm = normalizeKey(params);
        if (norm.isEmpty()) {
            return null;
        }

        long effectiveTtl = relationalCacheTtlMs();
        UUID viewerId = viewer.getUniqueId();
        UUID targetId = target.getUniqueId();
        ConcurrentHashMap<RelCacheKey, CacheEntry> viewerBucket = null;
        RelCacheKey relKey = null;
        long nowMs = 0L;
        if (effectiveTtl > 0L) {
            nowMs = System.currentTimeMillis();
            relKey = new RelCacheKey(targetId, norm);
            viewerBucket = relationalCaches.get(viewerId);
            if (viewerBucket != null) {
                CacheEntry entry = viewerBucket.get(relKey);
                if (entry != null && nowMs < entry.expiresAtMs()) {
                    return entry.value();
                }
            }
        }

        String result = null;
        String matchedNs = matchNamespace(norm, relationalNamespaces, hasMultiSegmentRelNamespace);
        if (matchedNs != null) {
            RelationalResolver resolver = relationalNamespaces.get(matchedNs);
            if (resolver != null) {
                String subKey = norm.length() == matchedNs.length() ? "" : norm.substring(matchedNs.length() + 1);
                result = resolver.resolve(viewer, target, subKey);
            }
        }
        if (result == null) {
            RelationalResolver root = this.rootRelationalResolver;
            if (root != null) {
                result = root.resolve(viewer, target, norm);
            }
        }

        if (effectiveTtl > 0L && relKey != null) {
            storeRelationalCache(viewerId, viewerBucket, relKey, result, nowMs, effectiveTtl);
        }
        return result;
    }

    /**
     * Attaches this bridge to a plugin lifecycle using {@link DeferredPluginHook}.
     */
    public AutoCloseable attachToPlugin(Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        AutoCloseable deferred = DeferredPluginHook.whenEnabled(
                owner,
                "PlaceholderAPI",
                this::registerWithPlaceholderApi,
                this::unregisterFromPlaceholderApi
        );
        return () -> {
            try {
                deferred.close();
            } catch (Exception ignored) {
            }
            unregisterFromPlaceholderApi();
        };
    }

    public boolean registerWithPlaceholderApi() {
        if (activeExpansion != null) {
            return true;
        }
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return false;
        }
        try {
            PapiExpansionAdapter adapter = new PapiExpansionAdapter(this);
            if (adapter.register()) {
                this.activeExpansion = adapter;
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public void unregisterFromPlaceholderApi() {
        Object exp = this.activeExpansion;
        this.activeExpansion = null;
        invalidateCache();
        if (exp != null) {
            try {
                ((PapiExpansionAdapter) exp).unregister();
            } catch (Throwable ignored) {
            }
        }
    }

    public boolean isRegistered() {
        return activeExpansion != null;
    }

    /**
     * Attaches the shared lock-free PlaceholderAPI inbound engine to {@code owner} and returns the
     * {@link ExternalPlaceholderBackend} ready to bind onto {@code MessageBundle} and {@code GuiItems}.
     */
    public static ExternalPlaceholderBackend attachExternalEngine(Plugin owner) {
        LockFreePapiEngine engine = LockFreePapiEngine.instance();
        engine.attach(owner);
        return engine;
    }

    public static void detachExternalEngine(Plugin owner) {
        LockFreePapiEngine.instance().detach(owner);
    }

    public static ExternalPlaceholderBackend externalBackend() {
        return LockFreePapiEngine.instance();
    }

    private void storeStandardCache(
            @Nullable UUID playerId,
            @Nullable ConcurrentHashMap<String, CacheEntry> existingBucket,
            String norm,
            @Nullable String result,
            long nowMs,
            long effectiveTtl
    ) {
        ConcurrentHashMap<String, CacheEntry> bucket = existingBucket;
        if (playerId == null) {
            bucket = globalCache;
            if (bucket.size() >= MAX_GLOBAL_CACHE_ENTRIES && !bucket.containsKey(norm)) {
                evictExpiredEntries(bucket, nowMs);
                if (bucket.size() >= MAX_GLOBAL_CACHE_ENTRIES) {
                    bucket.clear();
                }
            }
            bucket.put(norm, new CacheEntry(result, nowMs + effectiveTtl));
            return;
        }
        if (bucket == null) {
            if (playerCaches.size() >= MAX_PLAYER_CACHE_BUCKETS) {
                evictExpiredBuckets(playerCaches, nowMs);
                if (playerCaches.size() >= MAX_PLAYER_CACHE_BUCKETS) {
                    return;
                }
            }
            bucket = playerCaches.computeIfAbsent(playerId, k -> new ConcurrentHashMap<>());
        }
        if (bucket.size() >= MAX_PER_PLAYER_CACHE_ENTRIES && !bucket.containsKey(norm)) {
            evictExpiredEntries(bucket, nowMs);
            if (bucket.size() >= MAX_PER_PLAYER_CACHE_ENTRIES) {
                bucket.clear();
            }
        }
        bucket.put(norm, new CacheEntry(result, nowMs + effectiveTtl));
    }

    private void storeRelationalCache(
            UUID viewerId,
            @Nullable ConcurrentHashMap<RelCacheKey, CacheEntry> existingBucket,
            RelCacheKey relKey,
            @Nullable String result,
            long nowMs,
            long effectiveTtl
    ) {
        ConcurrentHashMap<RelCacheKey, CacheEntry> bucket = existingBucket;
        if (bucket == null) {
            if (relationalCaches.size() >= MAX_PLAYER_CACHE_BUCKETS) {
                evictExpiredBuckets(relationalCaches, nowMs);
                if (relationalCaches.size() >= MAX_PLAYER_CACHE_BUCKETS) {
                    return;
                }
            }
            bucket = relationalCaches.computeIfAbsent(viewerId, k -> new ConcurrentHashMap<>());
        }
        if (bucket.size() >= MAX_PER_VIEWER_REL_ENTRIES && !bucket.containsKey(relKey)) {
            evictExpiredEntries(bucket, nowMs);
            if (bucket.size() >= MAX_PER_VIEWER_REL_ENTRIES) {
                bucket.clear();
            }
        }
        bucket.put(relKey, new CacheEntry(result, nowMs + effectiveTtl));
    }

    private static <K> void evictExpiredEntries(ConcurrentHashMap<K, CacheEntry> map, long nowMs) {
        map.entrySet().removeIf(e -> nowMs >= e.getValue().expiresAtMs());
    }

    private static <K> void evictExpiredBuckets(
            ConcurrentHashMap<UUID, ConcurrentHashMap<K, CacheEntry>> buckets,
            long nowMs
    ) {
        buckets.entrySet().removeIf(e -> {
            ConcurrentHashMap<K, CacheEntry> inner = e.getValue();
            evictExpiredEntries(inner, nowMs);
            return inner.isEmpty();
        });
    }

    /**
     * Zero-allocation fast path for the common case where {@code raw} is already trimmed lowercase ASCII.
     */
    private static String normalizeKey(String raw) {
        int len = raw.length();
        int start = 0;
        int end = len;
        while (start < end && raw.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && raw.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start == end) {
            return "";
        }
        boolean needsLower = false;
        for (int i = start; i < end; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 127) {
                needsLower = true;
                break;
            }
        }
        if (!needsLower) {
            return (start == 0 && end == len) ? raw : raw.substring(start, end);
        }
        String trimmed = (start == 0 && end == len) ? raw : raw.substring(start, end);
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private long resolveEffectiveTtl(@Nullable String matchedNs) {
        if (matchedNs != null) {
            Long override = namespaceCacheTtls.get(matchedNs);
            if (override != null) {
                return override;
            }
        }
        return outboundCacheTtlMs;
    }

    private void recomputeMultiSegmentFlags() {
        boolean multi = false;
        for (String ns : namespaces.keySet()) {
            if (ns.indexOf('_') >= 0) {
                multi = true;
                break;
            }
        }
        this.hasMultiSegmentNamespace = multi;

        boolean multiRel = false;
        for (String ns : relationalNamespaces.keySet()) {
            if (ns.indexOf('_') >= 0) {
                multiRel = true;
                break;
            }
        }
        this.hasMultiSegmentRelNamespace = multiRel;
    }

    private static @Nullable String matchNamespace(
            String norm,
            ConcurrentHashMap<String, ?> map,
            boolean multiSegment
    ) {
        if (map.isEmpty()) {
            return null;
        }
        if (!multiSegment) {
            int sep = norm.indexOf('_');
            String prefix = sep > 0 ? norm.substring(0, sep) : norm;
            return map.containsKey(prefix) ? prefix : null;
        }
        if (map.containsKey(norm)) {
            return norm;
        }
        int idx = norm.lastIndexOf('_');
        while (idx > 0) {
            String candidate = norm.substring(0, idx);
            if (map.containsKey(candidate)) {
                return candidate;
            }
            idx = norm.lastIndexOf('_', idx - 1);
        }
        return null;
    }

    private static final class PapiExpansionAdapter extends PlaceholderExpansion
            implements Relational, Cacheable, Cleanable {

        private final ModularPlaceholderBridge bridge;

        private PapiExpansionAdapter(ModularPlaceholderBridge bridge) {
            this.bridge = bridge;
        }

        @Override
        public @NotNull String getIdentifier() {
            return bridge.identifier;
        }

        @Override
        public @NotNull String getAuthor() {
            return bridge.author;
        }

        @Override
        public @NotNull String getVersion() {
            return bridge.version;
        }

        @Override
        public boolean persist() {
            return true;
        }

        @Override
        public @NotNull List<String> getPlaceholders() {
            return bridge.registeredPlaceholderDocs();
        }

        @Override
        public @Nullable String onRequest(OfflinePlayer player, @NotNull String params) {
            return bridge.resolve(player, params);
        }

        @Override
        public @Nullable String onPlaceholderRequest(Player one, Player two, String identifier) {
            return bridge.resolveRelational(one, two, identifier);
        }

        @Override
        public void clear() {
            bridge.invalidateCache();
        }

        @Override
        public void cleanup(Player player) {
            if (player != null) {
                bridge.invalidatePlayerCache(player.getUniqueId());
            }
        }
    }
}
