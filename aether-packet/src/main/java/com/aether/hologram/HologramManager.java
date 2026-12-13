package com.aether.hologram;

import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PaperChunkVisibilityBridge;
import com.aether.packet.VisibilityMode;
import com.aether.packet.WorldSpatialGrid;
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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class HologramManager {
    private record ChunkBucketKey(String worldLower, long chunkKey) {}

    private final EntityIdAllocator entityIdAllocator;
    private final PacketDispatcher dispatcher;
    private final WorldSpatialGrid spatialGrid = new WorldSpatialGrid();
    private volatile @Nullable Plugin ownerPlugin;
    private volatile @Nullable PaperChunkVisibilityBridge visibilityBridge;
    private volatile double defaultSearchRadius = 48.0;
    private volatile double hysteresis = 2.0;

    private final ConcurrentHashMap<String, AetherHologram> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ChunkBucketKey> idToBucket = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkBucketKey, Set<String>> byChunk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> byWorld = new ConcurrentHashMap<>();

    public HologramManager() {
        this(new EntityIdAllocator(), new PacketDispatcher());
    }

    public HologramManager(EntityIdAllocator entityIdAllocator, PacketDispatcher dispatcher) {
        this.entityIdAllocator = Objects.requireNonNull(entityIdAllocator);
        this.dispatcher = Objects.requireNonNull(dispatcher);
    }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner, PaperChunkVisibilityBridge bridge) {
        this.ownerPlugin = owner;
        this.visibilityBridge = bridge;
        PacketDispatcher.eventLoops(owner, 0);
        AsyncSpatialEngine spatial = AsyncSpatialEngine.sharedOrLocal(owner);
        var chunkHandle = bridge.subscribe(owner, this::onChunkChange, this::removePlayer);
        var moveHandle = spatial.subscribeAsync(owner, 1.0, 100L, null, this::onPlayerPose);
        return () -> {
            chunkHandle.close();
            moveHandle.close();
        };
    }

    public WorldSpatialGrid spatialGrid() { return spatialGrid; }
    public EntityIdAllocator entityIdAllocator() { return entityIdAllocator; }
    public PacketDispatcher dispatcher() { return dispatcher; }
    public int allocateEntityId() { return entityIdAllocator.nextEntityId(); }
    public @Nullable AetherHologram get(String id) { return byId.get(id); }
    public Collection<AetherHologram> all() { return List.copyOf(byId.values()); }
    public int size() { return byId.size(); }

    public void configureVisibility(double searchRadius, double moveThreshold, double hysteresis) {
        this.defaultSearchRadius = Math.max(4.0, searchRadius);
        this.hysteresis = Math.max(0.0, hysteresis);
    }

    public void register(AetherHologram hologram) {
        byId.compute(hologram.id(), (id, old) -> {
            if (old != hologram) {
                if (old != null) {
                    old.markDestroyed();
                    unindex(id);
                }
                index(hologram);
            }
            return hologram;
        });
        refreshVisibility(hologram);
    }

    public void unregister(String id) {
        byId.computeIfPresent(id, (key, hologram) -> {
            hologram.markDestroyed();
            for (UUID viewer : List.copyOf(hologram.viewerUsers.keySet())) {
                hologram.despawnFor(viewer, dispatcher);
            }
            unindex(key);
            return null;
        });
    }

    public void refreshVisibility(AetherHologram hologram) {
        if (hologram.isDestroyed()) return;
        String worldLower = hologram.worldName().toLowerCase(Locale.ROOT);
        UUID worldUuid = worldId(worldLower);
        if (hologram.visibilityMode() == VisibilityMode.CHUNK_ONLY) {
            PaperChunkVisibilityBridge bridge = this.visibilityBridge;
            if (bridge == null) return;
            long chunkKey = packChunkKey(hologram.x(), hologram.z());
            Set<UUID> viewers = bridge.viewers(worldLower, chunkKey);
            for (UUID viewer : viewers) {
                User user = resolveUser(viewer);
                if (user != null && hologram.canView(viewer)) {
                    hologram.spawnFor(viewer, user, dispatcher, ownerPlugin);
                } else {
                    hologram.despawnFor(viewer, dispatcher);
                }
            }
            for (UUID active : List.copyOf(hologram.viewerUsers.keySet())) {
                if (!viewers.contains(active) || !hologram.canView(active)) {
                    hologram.despawnFor(active, dispatcher);
                }
            }
            return;
        }
        double radius = Math.max(4.0, hologram.viewDistance() > 0 ? hologram.viewDistance() : defaultSearchRadius);
        List<WorldSpatialGrid.ViewerEntry> nearby = spatialGrid.queryNearbyUsers(
                worldUuid, hologram.x(), hologram.y(), hologram.z(), radius);
        Set<UUID> inRange = ConcurrentHashMap.newKeySet();
        for (WorldSpatialGrid.ViewerEntry entry : nearby) {
            if (hologram.canView(entry.uuid())) {
                inRange.add(entry.uuid());
                hologram.spawnFor(entry.uuid(), entry.user(), dispatcher, ownerPlugin);
            }
        }
        double leaveRadius = radius + hysteresis;
        for (UUID active : List.copyOf(hologram.viewerUsers.keySet())) {
            if (inRange.contains(active)) continue;
            if (!hologram.canView(active) || !isWithin(active, worldUuid, hologram, leaveRadius)) {
                hologram.despawnFor(active, dispatcher);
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

    public List<UUID> candidateViewers(String id) {
        AetherHologram holo = byId.get(id);
        if (holo == null) return List.of();
        if (holo.visibilityMode() == VisibilityMode.CHUNK_ONLY) {
            PaperChunkVisibilityBridge bridge = this.visibilityBridge;
            if (bridge == null) return List.of();
            return List.copyOf(bridge.viewers(holo.worldName().toLowerCase(Locale.ROOT), packChunkKey(holo.x(), holo.z())));
        }
        double radius = Math.max(4.0, holo.viewDistance() > 0 ? holo.viewDistance() : defaultSearchRadius);
        return spatialGrid.queryNearby(worldId(holo.worldName().toLowerCase(Locale.ROOT)),
                holo.x(), holo.y(), holo.z(), radius);
    }

    public void removePlayer(UUID id) {
        spatialGrid.removePlayer(id);
        for (AetherHologram holo : byId.values()) {
            holo.despawnFor(id, dispatcher);
        }
    }

    public void unregisterByPrefix(String prefix) {
        if (prefix != null && !prefix.isEmpty()) {
            for (String id : byId.keySet()) if (id.startsWith(prefix)) unregister(id);
        }
    }

    public void clear() {
        for (String id : List.copyOf(byId.keySet())) unregister(id);
        byChunk.clear();
        byWorld.clear();
        idToBucket.clear();
        spatialGrid.clear();
    }

    private void onChunkChange(UUID playerId, String worldLower, long chunkKey, boolean sent) {
        Set<String> ids = byChunk.get(new ChunkBucketKey(worldLower, chunkKey));
        if (ids == null || ids.isEmpty()) return;
        User user = sent ? resolveUser(playerId) : null;
        for (String id : ids) {
            AetherHologram holo = byId.get(id);
            if (holo == null || holo.isDestroyed()) continue;
            if (sent) {
                if (holo.visibilityMode() == VisibilityMode.CHUNK_ONLY && user != null && holo.canView(playerId)) {
                    holo.spawnFor(playerId, user, dispatcher, ownerPlugin);
                }
            } else {
                holo.despawnFor(playerId, dispatcher);
            }
        }
    }

    private void onPlayerPose(PlayerPose pose) {
        UUID playerId = pose.playerId();
        String worldLower = pose.worldKey().toLowerCase(Locale.ROOT);
        UUID worldUuid = worldId(worldLower);
        User user = resolveUser(playerId);
        spatialGrid.updatePlayer(playerId, user, worldUuid, pose.x(), pose.y(), pose.z());
        Set<String> worldIds = byWorld.get(worldLower);
        if (worldIds == null || worldIds.isEmpty()) return;
        for (String id : worldIds) {
            AetherHologram holo = byId.get(id);
            if (holo == null || holo.isDestroyed() || holo.visibilityMode() == VisibilityMode.CHUNK_ONLY) {
                continue;
            }
            double radius = Math.max(4.0, holo.viewDistance() > 0 ? holo.viewDistance() : defaultSearchRadius);
            double dx = pose.x() - holo.x();
            double dy = pose.y() - holo.y();
            double dz = pose.z() - holo.z();
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq <= radius * radius && user != null && holo.canView(playerId)) {
                holo.spawnFor(playerId, user, dispatcher, ownerPlugin);
            } else if (distSq > (radius + hysteresis) * (radius + hysteresis) || !holo.canView(playerId)) {
                holo.despawnFor(playerId, dispatcher);
            }
        }
    }

    private boolean isWithin(UUID playerId, UUID worldUuid, AetherHologram holo, double radius) {
        for (UUID near : spatialGrid.queryNearby(worldUuid, holo.x(), holo.y(), holo.z(), radius)) {
            if (near.equals(playerId)) return true;
        }
        return false;
    }

    private void index(AetherHologram hologram) {
        String worldLower = hologram.worldName().toLowerCase(Locale.ROOT);
        ChunkBucketKey bucket = new ChunkBucketKey(worldLower, packChunkKey(hologram.x(), hologram.z()));
        idToBucket.put(hologram.id(), bucket);
        byChunk.computeIfAbsent(bucket, _ -> ConcurrentHashMap.newKeySet()).add(hologram.id());
        byWorld.computeIfAbsent(worldLower, _ -> ConcurrentHashMap.newKeySet()).add(hologram.id());
    }

    private void unindex(String id) {
        ChunkBucketKey bucket = idToBucket.remove(id);
        if (bucket != null) {
            byChunk.computeIfPresent(bucket, (_, set) -> {
                set.remove(id);
                return set.isEmpty() ? null : set;
            });
            byWorld.computeIfPresent(bucket.worldLower(), (_, set) -> {
                set.remove(id);
                return set.isEmpty() ? null : set;
            });
        }
    }

    private @Nullable User resolveUser(UUID playerId) {
        User cached = spatialGrid.cachedUser(playerId);
        if (cached != null) return cached;
        if (Bukkit.getServer() == null) return null;
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) return null;
        try {
            return PacketEvents.getAPI().getPlayerManager().getUser(player);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long packChunkKey(double x, double z) {
        int cx = ((int) Math.floor(x)) >> 4;
        int cz = ((int) Math.floor(z)) >> 4;
        return (cx & 0xFFFFFFFFL) | (((long) cz) << 32);
    }

    private static UUID worldId(String worldLower) {
        return UUID.nameUUIDFromBytes(worldLower.getBytes(StandardCharsets.UTF_8));
    }
}
