package com.aether.packet;

import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Unified chunk-bucketed and spatial-radius visibility tracker built on {@link WorldSpatialGrid},
 * {@link PaperChunkVisibilityBridge}, and {@link AsyncSpatialEngine}.
 *
 * <p>Eliminates duplicated chunk-index, viewer-set, pose-hysteresis, and {@link User} resolution
 * boilerplate across holograms, packet NPCs, and static minion scenes while standardizing Paper's
 * canonical chunk-key bit layout {@code (cx & 0xFFFFFFFFL) | (((long) cz) << 32)}.
 */
public final class SpatialVisibilityTracker<K, T> {

    private record ChunkBucketKey(String worldLower, long chunkKey) {}

    private static final ConcurrentHashMap<String, UUID> WORLD_ID_CACHE = new ConcurrentHashMap<>();

    public interface Adapter<T> {
        String worldName(T item);
        double x(T item);
        double y(T item);
        double z(T item);

        default @Nullable VisibilityMode visibilityMode(T item) {
            return null;
        }

        default double viewDistance(T item) {
            return 0.0;
        }

        default boolean canView(T item, UUID playerId) {
            return true;
        }
    }

    public interface Listener<K, T> {
        void onEnter(K key, T item, UUID playerId, User user);

        void onLeave(K key, T item, UUID playerId, User user, boolean playerQuit);

        default void onPose(PlayerPose pose, @Nullable User user, Set<K> worldItems) {}

        default void onPlayerRemoved(UUID playerId) {}
    }

    private final Adapter<T> adapter;
    private final Listener<K, T> listener;
    private final WorldSpatialGrid spatialGrid = new WorldSpatialGrid();

    private final ConcurrentHashMap<K, T> items = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<K, ChunkBucketKey> itemToBucket = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkBucketKey, Set<K>> byChunk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<K>> byWorld = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<K, ConcurrentHashMap<UUID, User>> itemViewers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<K>> playerVisibleItems = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PlayerPose> lastPoses = new ConcurrentHashMap<>();
    private final Set<K> nearRadiusKeys = ConcurrentHashMap.newKeySet();
    private volatile double maxNearRadius = 0.0;

    private volatile @Nullable PaperChunkVisibilityBridge visibilityBridge;
    private volatile @Nullable AsyncSpatialEngine spatialEngine;
    private volatile VisibilityMode defaultMode = VisibilityMode.CHUNK_ONLY;
    private volatile double defaultSearchRadius = 48.0;
    private volatile double hysteresis = 2.0;
    private volatile double moveThreshold = 1.0;
    private volatile long moveIntervalMs = 100L;

    public SpatialVisibilityTracker(Adapter<T> adapter, Listener<K, T> listener) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /** Canonical Paper {@code Chunk.getChunkKey(cx, cz)} packing: low 32 bits X, high 32 bits Z. */
    public static long packChunkKey(int chunkX, int chunkZ) {
        return (chunkX & 0xFFFFFFFFL) | (((long) chunkZ) << 32);
    }

    /** Packs world block coordinates into Paper's canonical chunk key. */
    public static long packChunkKey(double x, double z) {
        return packChunkKey(((int) Math.floor(x)) >> 4, ((int) Math.floor(z)) >> 4);
    }

    public static UUID worldId(String worldLower) {
        return WORLD_ID_CACHE.computeIfAbsent(worldLower,
                w -> UUID.nameUUIDFromBytes(w.getBytes(StandardCharsets.UTF_8)));
    }

    public void configure(VisibilityMode defaultMode, double searchRadius, double moveThreshold, double hysteresis) {
        this.defaultMode = Objects.requireNonNull(defaultMode, "defaultMode");
        this.defaultSearchRadius = Math.max(4.0, searchRadius);
        this.moveThreshold = Math.max(0.25, moveThreshold);
        this.hysteresis = Math.max(0.0, hysteresis);
        refreshNearRadiusIndex();
    }

    public void configureVisibility(double searchRadius, double moveThreshold, double hysteresis) {
        this.defaultSearchRadius = Math.max(4.0, searchRadius);
        this.moveThreshold = Math.max(0.25, moveThreshold);
        this.hysteresis = Math.max(0.0, hysteresis);
    }

    public void setDefaultMode(VisibilityMode mode) {
        this.defaultMode = Objects.requireNonNull(mode, "mode");
        refreshNearRadiusIndex();
    }

    private void refreshNearRadiusIndex() {
        nearRadiusKeys.clear();
        double max = 0.0;
        for (Map.Entry<K, T> entry : items.entrySet()) {
            T item = entry.getValue();
            if (effectiveMode(item) == VisibilityMode.NEAR_RADIUS) {
                nearRadiusKeys.add(entry.getKey());
                max = Math.max(max, effectiveRadius(item));
            }
        }
        this.maxNearRadius = max;
    }

    public VisibilityMode defaultMode() {
        return defaultMode;
    }

    public double defaultSearchRadius() {
        return defaultSearchRadius;
    }

    public double hysteresis() {
        return hysteresis;
    }

    public void setMoveIntervalMs(long moveIntervalMs) {
        this.moveIntervalMs = Math.max(25L, moveIntervalMs);
    }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner) {
        return attach(owner, PaperChunkVisibilityBridge.sharedOrLocal(owner));
    }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner, PaperChunkVisibilityBridge bridge) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(bridge, "bridge");
        this.visibilityBridge = bridge;
        AsyncSpatialEngine spatial = AsyncSpatialEngine.sharedOrLocal(owner);
        this.spatialEngine = spatial;
        var chunkHandle = bridge.subscribe(owner, this::onChunkChange, this::removePlayer);
        var moveHandle = spatial.subscribeAsync(owner, moveThreshold, moveIntervalMs, null, this::onPlayerPose);
        return () -> {
            chunkHandle.close();
            moveHandle.close();
        };
    }

    public WorldSpatialGrid spatialGrid() {
        return spatialGrid;
    }

    public @Nullable AsyncSpatialEngine spatialEngine() {
        return spatialEngine;
    }

    public @Nullable PaperChunkVisibilityBridge visibilityBridge() {
        return visibilityBridge;
    }

    public @Nullable T get(K key) {
        return items.get(key);
    }

    public Collection<T> all() {
        return List.copyOf(items.values());
    }

    public Set<K> keys() {
        return Set.copyOf(items.keySet());
    }

    public int size() {
        return items.size();
    }

    public boolean hasViewers(K key) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map != null && !map.isEmpty();
    }

    public int viewerCount(K key) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map == null ? 0 : map.size();
    }

    public void forEachViewer(K key, Consumer<User> action) {
        if (action == null) return;
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        if (map == null || map.isEmpty()) return;
        for (User user : map.values()) {
            if (user != null) action.accept(user);
        }
    }

    public boolean isViewer(K key, UUID playerId) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map != null && map.containsKey(playerId);
    }

    public boolean isViewer(K key, UUID playerId, User user) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map != null && map.get(playerId) == user;
    }

    public @Nullable User viewerUser(K key, UUID playerId) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map != null ? map.get(playerId) : null;
    }

    public Collection<User> viewerUsers(K key) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map == null || map.isEmpty() ? List.of() : List.copyOf(map.values());
    }

    public Set<UUID> viewerIds(K key) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map == null || map.isEmpty() ? Set.of() : Set.copyOf(map.keySet());
    }

    /**
     * Zero-copy live view of current viewers for immediate synchronous fan-out; callers must not
     * retain or mutate the returned view.
     */
    public Collection<User> viewerValues(K key) {
        ConcurrentHashMap<UUID, User> map = itemViewers.get(key);
        return map == null || map.isEmpty() ? List.of() : java.util.Collections.unmodifiableCollection(map.values());
    }

    public @Nullable PlayerPose lastPose(UUID playerId) {
        return lastPoses.get(playerId);
    }

    /** Registers or replaces {@code key}, indexes its chunk/world bucket, and refreshes viewers. */
    public @Nullable T register(K key, T item) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(item, "item");
        AtomicReference<@Nullable T> prevHolder = new AtomicReference<>();
        items.compute(key, (k, old) -> {
            prevHolder.set(old);
            if (old != null) {
                unindex(k);
            }
            index(k, item);
            return item;
        });
        itemViewers.computeIfAbsent(key, _ -> new ConcurrentHashMap<>());
        refresh(key, item);
        return prevHolder.get();
    }

    /** Unregisters {@code key}, notifies active viewers via {@link Listener#onLeave}, and clears its index. */
    public @Nullable T unregister(K key) {
        T removed = items.remove(key);
        unindex(key);
        ConcurrentHashMap<UUID, User> viewers = itemViewers.remove(key);
        if (removed != null && viewers != null && !viewers.isEmpty()) {
            for (Map.Entry<UUID, User> e : List.copyOf(viewers.entrySet())) {
                detachPlayerVisibility(e.getKey(), key);
                listener.onLeave(key, removed, e.getKey(), e.getValue(), false);
            }
        }
        return removed;
    }

    public void refresh(K key) {
        T item = items.get(key);
        if (item != null) {
            refresh(key, item);
        }
    }

    public void refresh(K key, T item) {
        String worldLower = adapter.worldName(item).toLowerCase(Locale.ROOT);
        VisibilityMode mode = effectiveMode(item);
        if (mode == VisibilityMode.NEAR_RADIUS) {
            nearRadiusKeys.add(key);
            double radius = effectiveRadius(item);
            if (radius > maxNearRadius) {
                maxNearRadius = radius;
            }
        } else {
            nearRadiusKeys.remove(key);
        }
        if (mode == VisibilityMode.CHUNK_ONLY) {
            PaperChunkVisibilityBridge bridge = this.visibilityBridge;
            if (bridge == null) return;
            long chunkKey = packChunkKey(adapter.x(item), adapter.z(item));
            Set<UUID> viewers = bridge.viewers(worldLower, chunkKey);
            for (UUID viewer : viewers) {
                User user = resolveUser(viewer);
                if (user != null && adapter.canView(item, viewer)) {
                    enter(key, item, viewer, user);
                } else {
                    leave(key, item, viewer, false);
                }
            }
            ConcurrentHashMap<UUID, User> activeMap = itemViewers.get(key);
            if (activeMap != null) {
                for (UUID active : List.copyOf(activeMap.keySet())) {
                    if (!viewers.contains(active) || !adapter.canView(item, active)) {
                        leave(key, item, active, false);
                    }
                }
            }
            return;
        }
        UUID worldUuid = worldId(worldLower);
        double radius = effectiveRadius(item);
        List<WorldSpatialGrid.ViewerEntry> nearby = spatialGrid.queryNearbyUsers(
                worldUuid, adapter.x(item), adapter.y(item), adapter.z(item), radius);
        Set<UUID> inRange = new HashSet<>(Math.max(4, nearby.size() * 2));
        for (WorldSpatialGrid.ViewerEntry entry : nearby) {
            if (adapter.canView(item, entry.uuid())) {
                inRange.add(entry.uuid());
                enter(key, item, entry.uuid(), entry.user());
            }
        }
        double leaveRadius = radius + hysteresis;
        ConcurrentHashMap<UUID, User> activeMap = itemViewers.get(key);
        if (activeMap != null) {
            double ix = adapter.x(item);
            double iy = adapter.y(item);
            double iz = adapter.z(item);
            for (UUID active : List.copyOf(activeMap.keySet())) {
                if (inRange.contains(active)) continue;
                if (!adapter.canView(item, active)
                        || !spatialGrid.isWithinDistance(active, worldUuid, ix, iy, iz, leaveRadius)) {
                    leave(key, item, active, false);
                }
            }
        }
    }

    public Collection<User> nearbyUsers(String world, double x, double y, double z, double distance) {
        if (world == null || distance <= 0) return List.of();
        List<WorldSpatialGrid.ViewerEntry> entries = spatialGrid.queryNearbyUsers(
                worldId(world.toLowerCase(Locale.ROOT)), x, y, z, distance);
        if (entries.isEmpty()) return List.of();
        List<User> out = new ArrayList<>(entries.size());
        for (WorldSpatialGrid.ViewerEntry entry : entries) {
            out.add(entry.user());
        }
        return out;
    }

    public List<UUID> candidateViewers(K key) {
        T item = items.get(key);
        if (item == null) return List.of();
        String worldLower = adapter.worldName(item).toLowerCase(Locale.ROOT);
        if (effectiveMode(item) == VisibilityMode.CHUNK_ONLY) {
            PaperChunkVisibilityBridge bridge = this.visibilityBridge;
            if (bridge == null) return List.of();
            return List.copyOf(bridge.viewers(worldLower, packChunkKey(adapter.x(item), adapter.z(item))));
        }
        double radius = effectiveRadius(item);
        return spatialGrid.queryNearby(worldId(worldLower), adapter.x(item), adapter.y(item), adapter.z(item), radius);
    }

    public void removePlayer(UUID playerId) {
        lastPoses.remove(playerId);
        spatialGrid.removePlayer(playerId);
        Set<K> visible = playerVisibleItems.remove(playerId);
        if (visible != null && !visible.isEmpty()) {
            for (K key : visible) {
                ConcurrentHashMap<UUID, User> viewers = itemViewers.get(key);
                if (viewers == null) continue;
                User removed = viewers.remove(playerId);
                if (removed != null) {
                    T item = items.get(key);
                    if (item != null) {
                        listener.onLeave(key, item, playerId, removed, true);
                    }
                }
            }
        }
        listener.onPlayerRemoved(playerId);
    }

    public void clear() {
        for (K key : List.copyOf(items.keySet())) {
            unregister(key);
        }
        items.clear();
        itemToBucket.clear();
        byChunk.clear();
        byWorld.clear();
        itemViewers.clear();
        playerVisibleItems.clear();
        lastPoses.clear();
        spatialGrid.clear();
        nearRadiusKeys.clear();
        maxNearRadius = 0.0;
    }

    public @Nullable User resolveUser(UUID playerId) {
        User cached = spatialGrid.cachedUser(playerId);
        if (cached != null) return cached;
        User ingress = AetherNettyIngress.user(playerId);
        if (ingress != null) return ingress;
        if (Bukkit.getServer() == null) return null;
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) return null;
        try {
            var api = PacketEvents.getAPI();
            return (api != null && api.isLoaded()) ? api.getPlayerManager().getUser(player) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    void onChunkChange(UUID playerId, String worldLower, long chunkKey, boolean sent) {
        onChunkChangeWithUser(playerId, worldLower, chunkKey, sent, sent ? resolveUser(playerId) : null);
    }

    void onChunkChangeWithUser(UUID playerId, String worldLower, long chunkKey, boolean sent, @Nullable User user) {
        Set<K> ids = byChunk.get(new ChunkBucketKey(worldLower, chunkKey));
        if (ids == null || ids.isEmpty()) return;
        for (K key : ids) {
            T item = items.get(key);
            if (item == null) continue;
            if (sent) {
                if (effectiveMode(item) == VisibilityMode.CHUNK_ONLY && user != null && adapter.canView(item, playerId)) {
                    enter(key, item, playerId, user);
                }
            } else {
                leave(key, item, playerId, false);
            }
        }
    }

    void onPlayerPose(PlayerPose pose) {
        onPlayerPoseWithUser(pose, resolveUser(pose.playerId()));
    }

    void onPlayerPoseWithUser(PlayerPose pose, @Nullable User user) {
        UUID playerId = pose.playerId();
        String worldLower = pose.worldKey().toLowerCase(Locale.ROOT);
        UUID worldUuid = worldId(worldLower);
        lastPoses.put(playerId, pose);
        spatialGrid.updatePlayer(playerId, user, worldUuid, pose.x(), pose.y(), pose.z());
        Set<K> worldIds = byWorld.getOrDefault(worldLower, Set.of());

        Set<K> visible = playerVisibleItems.get(playerId);
        if (visible != null && !visible.isEmpty()) {
            for (K key : visible) {
                T item = items.get(key);
                if (item == null) {
                    ConcurrentHashMap<UUID, User> viewers = itemViewers.get(key);
                    if (viewers != null) viewers.remove(playerId);
                    detachPlayerVisibility(playerId, key);
                    continue;
                }
                if (effectiveMode(item) != VisibilityMode.NEAR_RADIUS) {
                    continue;
                }
                double leaveRadius = effectiveRadius(item) + hysteresis;
                if (!worldIds.contains(key)
                        || !adapter.canView(item, playerId)
                        || distSq(item, pose.x(), pose.y(), pose.z()) > leaveRadius * leaveRadius) {
                    leave(key, item, playerId, false);
                }
            }
        }

        if (!nearRadiusKeys.isEmpty() && user != null) {
            int chunkRadius = Math.max(1, (int) Math.ceil(maxNearRadius / 16.0));
            int centerX = ((int) Math.floor(pose.x())) >> 4;
            int centerZ = ((int) Math.floor(pose.z())) >> 4;
            for (int cx = centerX - chunkRadius; cx <= centerX + chunkRadius; cx++) {
                for (int cz = centerZ - chunkRadius; cz <= centerZ + chunkRadius; cz++) {
                    Set<K> keys = byChunk.get(new ChunkBucketKey(worldLower, packChunkKey(cx, cz)));
                    if (keys == null || keys.isEmpty()) continue;
                    for (K key : keys) {
                        T item = items.get(key);
                        if (item == null || effectiveMode(item) != VisibilityMode.NEAR_RADIUS) continue;
                        double radius = effectiveRadius(item);
                        double distSq = distSq(item, pose.x(), pose.y(), pose.z());
                        if (distSq <= radius * radius && adapter.canView(item, playerId)) {
                            enter(key, item, playerId, user);
                        }
                    }
                }
            }
        }

        listener.onPose(pose, user, worldIds);
    }

    private void enter(K key, T item, UUID playerId, User user) {
        ConcurrentHashMap<UUID, User> viewers = itemViewers.computeIfAbsent(key, _ -> new ConcurrentHashMap<>());
        User prev = viewers.put(playerId, user);
        if (prev != user) {
            playerVisibleItems.compute(playerId, (_, set) -> {
                Set<K> visible = set != null ? set : ConcurrentHashMap.newKeySet();
                visible.add(key);
                return visible;
            });
            listener.onEnter(key, item, playerId, user);
        }
    }

    private void leave(K key, T item, UUID playerId, boolean playerQuit) {
        ConcurrentHashMap<UUID, User> viewers = itemViewers.get(key);
        if (viewers == null) return;
        User removed = viewers.remove(playerId);
        if (removed != null) {
            detachPlayerVisibility(playerId, key);
            listener.onLeave(key, item, playerId, removed, playerQuit);
        }
    }

    private void detachPlayerVisibility(UUID playerId, K key) {
        playerVisibleItems.computeIfPresent(playerId, (_, set) -> {
            set.remove(key);
            return set.isEmpty() ? null : set;
        });
    }

    private VisibilityMode effectiveMode(T item) {
        VisibilityMode perItem = adapter.visibilityMode(item);
        return perItem != null ? perItem : defaultMode;
    }

    private double effectiveRadius(T item) {
        double perItem = adapter.viewDistance(item);
        return Math.max(4.0, perItem > 0.0 ? perItem : defaultSearchRadius);
    }

    private double distSq(T item, double x, double y, double z) {
        double dx = x - adapter.x(item);
        double dy = y - adapter.y(item);
        double dz = z - adapter.z(item);
        return dx * dx + dy * dy + dz * dz;
    }

    private void index(K key, T item) {
        String worldLower = adapter.worldName(item).toLowerCase(Locale.ROOT);
        ChunkBucketKey bucket = new ChunkBucketKey(worldLower, packChunkKey(adapter.x(item), adapter.z(item)));
        itemToBucket.put(key, bucket);
        byChunk.computeIfAbsent(bucket, _ -> ConcurrentHashMap.newKeySet()).add(key);
        byWorld.computeIfAbsent(worldLower, _ -> ConcurrentHashMap.newKeySet()).add(key);
        if (effectiveMode(item) == VisibilityMode.NEAR_RADIUS) {
            nearRadiusKeys.add(key);
            double radius = effectiveRadius(item);
            if (radius > maxNearRadius) {
                maxNearRadius = radius;
            }
        } else {
            nearRadiusKeys.remove(key);
        }
    }

    private void unindex(K key) {
        nearRadiusKeys.remove(key);
        ChunkBucketKey bucket = itemToBucket.remove(key);
        if (bucket != null) {
            byChunk.computeIfPresent(bucket, (_, set) -> {
                set.remove(key);
                return set.isEmpty() ? null : set;
            });
            byWorld.computeIfPresent(bucket.worldLower(), (_, set) -> {
                set.remove(key);
                return set.isEmpty() ? null : set;
            });
        }
    }
}
