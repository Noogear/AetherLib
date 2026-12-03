package com.aether.packet;

import com.github.retrooper.packetevents.protocol.player.User;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free chunk-bucketed spatial index caching PacketEvents {@link User} handles for O(k) nearby
 * viewer queries from async {@code ShardedEventLoop} threads without touching Bukkit world APIs.
 */
public final class WorldSpatialGrid {

    public record ViewerEntry(UUID uuid, User user) {
    }

    public record Point3d(double x, double y, double z) {
    }

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<Long, Set<UUID>>> worldBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PlayerEntry> playerPositions = new ConcurrentHashMap<>();
    private final AtomicLong topologyVersion = new AtomicLong(0L);

    public void updatePlayer(UUID playerId, UUID worldId, double x, double y, double z) {
        updatePlayer(playerId, null, worldId, x, y, z);
    }

    public void updatePlayer(UUID playerId, @Nullable User user, UUID worldId, double x, double y, double z) {
        int chunkX = floorDiv16(x);
        int chunkZ = floorDiv16(z);
        long chunkKey = packChunkKey(chunkX, chunkZ);

        PlayerEntry previous = playerPositions.get(playerId);
        if (previous != null) {
            if (user != null) {
                previous.user = user;
            }
            if (previous.worldId.equals(worldId) && previous.chunkKey == chunkKey) {
                previous.x = x;
                previous.y = y;
                previous.z = z;
                return;
            }
            removeFromBucket(previous.worldId, previous.chunkKey, playerId);
        }

        User resolvedUser = user != null ? user : (previous != null ? previous.user : null);
        PlayerEntry entry = new PlayerEntry(worldId, chunkKey, resolvedUser, x, y, z);
        playerPositions.put(playerId, entry);
        worldBuckets
                .computeIfAbsent(worldId, ignored -> new ConcurrentHashMap<>())
                .computeIfAbsent(chunkKey, ignored -> ConcurrentHashMap.newKeySet())
                .add(playerId);
        topologyVersion.incrementAndGet();
    }

    public @Nullable User cachedUser(UUID playerId) {
        PlayerEntry entry = playerPositions.get(playerId);
        return entry != null ? entry.user : null;
    }

    public void removePlayer(UUID playerId) {
        PlayerEntry removed = playerPositions.remove(playerId);
        if (removed != null) {
            removeFromBucket(removed.worldId, removed.chunkKey, playerId);
            topologyVersion.incrementAndGet();
        }
    }

    public long topologyVersion() {
        return topologyVersion.get();
    }

    public List<UUID> queryNearby(UUID worldId, double x, double y, double z, double radius) {
        ConcurrentHashMap<Long, Set<UUID>> buckets = worldBuckets.get(worldId);
        if (buckets == null || buckets.isEmpty()) {
            return List.of();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double radiusSq = radius * radius;

        List<UUID> result = new ArrayList<>();
        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                Set<UUID> bucket = buckets.get(packChunkKey(cx, cz));
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }
                for (UUID playerId : bucket) {
                    PlayerEntry pos = playerPositions.get(playerId);
                    if (pos == null || !pos.worldId.equals(worldId)) {
                        continue;
                    }
                    double dx = pos.x - x;
                    double dy = pos.y - y;
                    double dz = pos.z - z;
                    if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                        result.add(playerId);
                    }
                }
            }
        }
        return result;
    }

    public List<ViewerEntry> queryNearbyUsers(UUID worldId, double x, double y, double z, double radius) {
        ConcurrentHashMap<Long, Set<UUID>> buckets = worldBuckets.get(worldId);
        if (buckets == null || buckets.isEmpty()) {
            return List.of();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double radiusSq = radius * radius;

        List<ViewerEntry> result = new ArrayList<>();
        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                Set<UUID> bucket = buckets.get(packChunkKey(cx, cz));
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }
                for (UUID playerId : bucket) {
                    PlayerEntry pos = playerPositions.get(playerId);
                    if (pos == null || !pos.worldId.equals(worldId)) {
                        continue;
                    }
                    User user = pos.user;
                    if (user == null) {
                        continue;
                    }
                    double dx = pos.x - x;
                    double dy = pos.y - y;
                    double dz = pos.z - z;
                    if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                        result.add(new ViewerEntry(playerId, user));
                    }
                }
            }
        }
        return result;
    }

    public Optional<Point3d> findNearestPlayerPos(
            UUID worldId,
            @Nullable UUID excludeUuid,
            double x,
            double y,
            double z,
            double radius
    ) {
        ConcurrentHashMap<Long, Set<UUID>> buckets = worldBuckets.get(worldId);
        if (buckets == null || buckets.isEmpty()) {
            return Optional.empty();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double bestDistSq = radius * radius;
        Point3d bestPos = null;

        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                Set<UUID> bucket = buckets.get(packChunkKey(cx, cz));
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }
                for (UUID playerId : bucket) {
                    if (playerId.equals(excludeUuid)) {
                        continue;
                    }
                    PlayerEntry pos = playerPositions.get(playerId);
                    if (pos == null || !pos.worldId.equals(worldId)) {
                        continue;
                    }
                    double dx = pos.x - x;
                    double dy = pos.y - y;
                    double dz = pos.z - z;
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        bestPos = new Point3d(pos.x, pos.y + 1.62, pos.z);
                    }
                }
            }
        }
        return Optional.ofNullable(bestPos);
    }

    public int trackedPlayerCount() {
        return playerPositions.size();
    }

    public void clear() {
        worldBuckets.clear();
        playerPositions.clear();
        topologyVersion.incrementAndGet();
    }

    private void removeFromBucket(UUID worldId, long chunkKey, UUID playerId) {
        ConcurrentHashMap<Long, Set<UUID>> buckets = worldBuckets.get(worldId);
        if (buckets == null) {
            return;
        }
        Set<UUID> bucket = buckets.get(chunkKey);
        if (bucket != null) {
            bucket.remove(playerId);
            if (bucket.isEmpty()) {
                buckets.remove(chunkKey, bucket);
            }
        }
    }

    private static int floorDiv16(double coord) {
        return Math.floorDiv((int) Math.floor(coord), 16);
    }

    private static long packChunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private static final class PlayerEntry {
        final UUID worldId;
        final long chunkKey;
        volatile @Nullable User user;
        volatile double x;
        volatile double y;
        volatile double z;

        PlayerEntry(UUID worldId, long chunkKey, @Nullable User user, double x, double y, double z) {
            this.worldId = worldId;
            this.chunkKey = chunkKey;
            this.user = user;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }
}
