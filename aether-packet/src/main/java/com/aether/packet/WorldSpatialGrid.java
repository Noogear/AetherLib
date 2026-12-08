package com.aether.packet;

import com.github.retrooper.packetevents.protocol.player.User;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free zero-boxing chunk-bucketed spatial index caching PacketEvents {@link User} handles for
 * O(k) nearby viewer queries from async {@code ShardedEventLoop} threads without touching Bukkit world APIs.
 *
 * <p>Per-world chunk snapshots use copy-on-write primitive {@link Long2ObjectOpenHashMap} of {@code UUID[]}
 * updated only on player join/quit/chunk-cross; intra-chunk movement updates volatile coordinates in place
 * with zero allocations, and all spatial queries execute 100% lock-free with zero {@code Long} boxing or
 * iterator allocation.
 */
public final class WorldSpatialGrid {

    private static final UUID[] EMPTY_UUIDS = new UUID[0];

    public record ViewerEntry(UUID uuid, User user) {
    }

    public record Point3d(double x, double y, double z) {
    }

    private final ConcurrentHashMap<UUID, WorldChunks> worldBuckets = new ConcurrentHashMap<>();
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
            WorldChunks prevWorld = worldBuckets.get(previous.worldId);
            if (prevWorld != null) {
                prevWorld.remove(previous.chunkKey, playerId);
            }
        }

        User resolvedUser = user != null ? user : (previous != null ? previous.user : null);
        PlayerEntry entry = new PlayerEntry(worldId, chunkKey, resolvedUser, x, y, z);
        playerPositions.put(playerId, entry);
        worldBuckets.computeIfAbsent(worldId, ignored -> new WorldChunks()).add(chunkKey, playerId);
        topologyVersion.incrementAndGet();
    }

    public @Nullable User cachedUser(UUID playerId) {
        PlayerEntry entry = playerPositions.get(playerId);
        return entry != null ? entry.user : null;
    }

    public void removePlayer(UUID playerId) {
        PlayerEntry removed = playerPositions.remove(playerId);
        if (removed != null) {
            WorldChunks chunks = worldBuckets.get(removed.worldId);
            if (chunks != null) {
                chunks.remove(removed.chunkKey, playerId);
            }
            topologyVersion.incrementAndGet();
        }
    }

    public long topologyVersion() {
        return topologyVersion.get();
    }

    public List<UUID> queryNearby(UUID worldId, double x, double y, double z, double radius) {
        WorldChunks chunks = worldBuckets.get(worldId);
        if (chunks == null) {
            return List.of();
        }
        if (chunks.isEmpty()) {
            return List.of();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double radiusSq = radius * radius;

        List<UUID> result = null;
        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                UUID[] bucket = chunks.get(packChunkKey(cx, cz));
                if (bucket == null) {
                    continue;
                }
                for (int i = 0, len = bucket.length; i < len; i++) {
                    UUID playerId = bucket[i];
                    PlayerEntry pos = playerPositions.get(playerId);
                    if (pos == null || !pos.worldId.equals(worldId)) {
                        continue;
                    }
                    double dx = pos.x - x;
                    double dy = pos.y - y;
                    double dz = pos.z - z;
                    if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                        if (result == null) {
                            result = new ArrayList<>();
                        }
                        result.add(playerId);
                    }
                }
            }
        }
        return result == null ? List.of() : result;
    }

    public List<ViewerEntry> queryNearbyUsers(UUID worldId, double x, double y, double z, double radius) {
        return queryNewNearbyUsers(worldId, x, y, z, radius, Set.of());
    }

    boolean isWithinDistance(UUID id, UUID worldId, double x, double y, double z, double radius) {
        PlayerEntry pos = playerPositions.get(id);
        if (pos == null || pos.user == null || !pos.worldId.equals(worldId)) return false;
        double dx = pos.x - x, dy = pos.y - y, dz = pos.z - z;
        return dx * dx + dy * dy + dz * dz <= radius * radius;
    }

    List<ViewerEntry> queryNewNearbyUsers(UUID worldId, double x, double y, double z,
                                          double radius, Set<UUID> excluded) {
        WorldChunks chunks = worldBuckets.get(worldId);
        if (chunks == null) {
            return List.of();
        }
        if (chunks.isEmpty()) {
            return List.of();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double radiusSq = radius * radius;

        List<ViewerEntry> result = null;
        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                UUID[] bucket = chunks.get(packChunkKey(cx, cz));
                if (bucket == null) {
                    continue;
                }
                for (int i = 0, len = bucket.length; i < len; i++) {
                    UUID playerId = bucket[i];
                    if (excluded.contains(playerId)) {
                        continue;
                    }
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
                        if (result == null) {
                            result = new ArrayList<>();
                        }
                        result.add(new ViewerEntry(playerId, user));
                    }
                }
            }
        }
        return result == null ? List.of() : result;
    }

    public Optional<Point3d> findNearestPlayerPos(
            UUID worldId,
            @Nullable UUID excludeUuid,
            double x,
            double y,
            double z,
            double radius
    ) {
        WorldChunks chunks = worldBuckets.get(worldId);
        if (chunks == null) {
            return Optional.empty();
        }
        if (chunks.isEmpty()) {
            return Optional.empty();
        }

        int centerChunkX = floorDiv16(x);
        int centerChunkZ = floorDiv16(z);
        int chunkRadius = Math.max(1, (int) Math.ceil(radius / 16.0));
        double bestDistSq = radius * radius;
        Point3d bestPos = null;

        for (int cx = centerChunkX - chunkRadius; cx <= centerChunkX + chunkRadius; cx++) {
            for (int cz = centerChunkZ - chunkRadius; cz <= centerChunkZ + chunkRadius; cz++) {
                UUID[] bucket = chunks.get(packChunkKey(cx, cz));
                if (bucket == null) {
                    continue;
                }
                for (int i = 0, len = bucket.length; i < len; i++) {
                    UUID playerId = bucket[i];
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

    private static int floorDiv16(double coord) {
        return ((int) Math.floor(coord)) >> 4;
    }

    private static long packChunkKey(int chunkX, int chunkZ) {
        return (chunkX & 0xFFFFFFFFL) | (((long) chunkZ) << 32);
    }

    /** 64-way striped primitive chunk buckets: lock-free zero-boxing reads, tiny stripe-local updates (no full-world clone). */
    private static final class WorldChunks {
        private static final int STRIPE_COUNT = 64;
        private static final int STRIPE_MASK = STRIPE_COUNT - 1;
        private final Stripe[] stripes = new Stripe[STRIPE_COUNT];
        private final java.util.concurrent.atomic.AtomicInteger nonEmptyChunks = new java.util.concurrent.atomic.AtomicInteger();

        WorldChunks() {
            for (int i = 0; i < STRIPE_COUNT; i++) stripes[i] = new Stripe();
        }

        boolean isEmpty() {
            return nonEmptyChunks.get() == 0;
        }

        @Nullable UUID[] get(long chunkKey) {
            return stripes[stripeIndex(chunkKey)].snapshot.get(chunkKey);
        }

        void add(long chunkKey, UUID playerId) {
            if (stripes[stripeIndex(chunkKey)].add(chunkKey, playerId)) {
                nonEmptyChunks.incrementAndGet();
            }
        }

        void remove(long chunkKey, UUID playerId) {
            if (stripes[stripeIndex(chunkKey)].remove(chunkKey, playerId)) {
                nonEmptyChunks.decrementAndGet();
            }
        }

        private static int stripeIndex(long key) {
            long mixed = key ^ (key >>> 33);
            mixed *= 0xff51afd7ed558ccdL;
            return ((int) (mixed >>> 33)) & STRIPE_MASK;
        }

        private static final class Stripe {
            private final Long2ObjectOpenHashMap<ObjectOpenHashSet<UUID>> mutable = new Long2ObjectOpenHashMap<>(2);
            private volatile Long2ObjectOpenHashMap<UUID[]> snapshot = new Long2ObjectOpenHashMap<>(0);

            synchronized boolean add(long chunkKey, UUID playerId) {
                ObjectOpenHashSet<UUID> set = mutable.get(chunkKey);
                boolean newChunk = false;
                if (set == null) {
                    set = new ObjectOpenHashSet<>(4);
                    mutable.put(chunkKey, set);
                    newChunk = true;
                }
                if (set.add(playerId)) {
                    Long2ObjectOpenHashMap<UUID[]> next = snapshot.clone();
                    next.put(chunkKey, set.toArray(EMPTY_UUIDS));
                    snapshot = next;
                }
                return newChunk;
            }

            synchronized boolean remove(long chunkKey, UUID playerId) {
                ObjectOpenHashSet<UUID> set = mutable.get(chunkKey);
                if (set == null || !set.remove(playerId)) {
                    return false;
                }
                Long2ObjectOpenHashMap<UUID[]> next = snapshot.clone();
                boolean emptied = set.isEmpty();
                if (emptied) {
                    mutable.remove(chunkKey);
                    next.remove(chunkKey);
                } else {
                    next.put(chunkKey, set.toArray(EMPTY_UUIDS));
                }
                snapshot = next;
                return emptied;
            }
        }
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
