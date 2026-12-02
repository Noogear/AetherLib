package com.aether.hologram;

import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.runtime.spatial.ChunkKey;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Chunk-indexed spatial hologram registry eliminating O(N) full-server scans.
 *
 * <p>Holograms are bucketed by {@link ChunkKey}; {@link #syncPlayer(Player, Location, int)} only
 * inspects chunks within the configured chunk radius and updates the player's visible set
 * incrementally via {@link PacketDispatcher}.
 */
public final class HologramManager {

    private final EntityIdAllocator entityIdAllocator;
    private final PacketDispatcher dispatcher;

    private final Map<String, AetherHologram> byId = new ConcurrentHashMap<>();
    private final Map<ChunkKey, CopyOnWriteArrayList<AetherHologram>> byChunk = new ConcurrentHashMap<>();
    private final Map<UUID, Set<AetherHologram>> visibleToPlayer = new ConcurrentHashMap<>();

    public HologramManager() {
        this(new EntityIdAllocator(), new PacketDispatcher());
    }

    public HologramManager(EntityIdAllocator entityIdAllocator, PacketDispatcher dispatcher) {
        this.entityIdAllocator = Objects.requireNonNull(entityIdAllocator, "entityIdAllocator");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    public EntityIdAllocator entityIdAllocator() {
        return entityIdAllocator;
    }

    public PacketDispatcher dispatcher() {
        return dispatcher;
    }

    public int allocateEntityId() {
        return entityIdAllocator.nextEntityId();
    }

    public void register(AetherHologram hologram) {
        Objects.requireNonNull(hologram, "hologram");
        AetherHologram prev = byId.put(hologram.id(), hologram);
        if (prev != null && prev != hologram) {
            unregister(prev.id());
        }
        byChunk.computeIfAbsent(hologram.chunkKey(), ignored -> new CopyOnWriteArrayList<>()).add(hologram);
    }

    public @Nullable AetherHologram get(String id) {
        return byId.get(id);
    }

    public Collection<AetherHologram> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    public int size() {
        return byId.size();
    }

    public void unregister(String id) {
        AetherHologram removed = byId.remove(id);
        if (removed == null) {
            return;
        }
        CopyOnWriteArrayList<AetherHologram> bucket = byChunk.get(removed.chunkKey());
        if (bucket != null) {
            bucket.remove(removed);
            if (bucket.isEmpty()) {
                byChunk.remove(removed.chunkKey(), bucket);
            }
        }
        for (UUID viewerId : removed.viewers()) {
            Set<AetherHologram> playerSet = visibleToPlayer.get(viewerId);
            if (playerSet != null) {
                playerSet.remove(removed);
            }
        }
        removed.destroy(dispatcher);
    }

    public void syncPlayer(Player player, Location location, int chunkRadius) {
        if (player == null || !player.isOnline() || location == null || location.getWorld() == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        String worldName = location.getWorld().getName();
        int centerChunkX = location.getBlockX() >> 4;
        int centerChunkZ = location.getBlockZ() >> 4;
        int radius = Math.max(1, chunkRadius);

        Set<AetherHologram> desired = new HashSet<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                CopyOnWriteArrayList<AetherHologram> bucket = byChunk.get(new ChunkKey(worldName, centerChunkX + dx, centerChunkZ + dz));
                if (bucket == null || bucket.isEmpty()) {
                    continue;
                }
                for (AetherHologram holo : bucket) {
                    if (holo.shouldView(player, location)) {
                        desired.add(holo);
                    }
                }
            }
        }

        Set<AetherHologram> current = visibleToPlayer.computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet());
        for (AetherHologram old : current) {
            if (!desired.contains(old)) {
                old.despawnFor(player, dispatcher);
                current.remove(old);
            }
        }
        for (AetherHologram holo : desired) {
            if (current.add(holo)) {
                holo.spawnFor(player, dispatcher);
            }
        }
    }

    public void syncOnlinePlayersFor(AetherHologram hologram) {
        if (Bukkit.getServer() == null || hologram.isDestroyed()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location loc = player.getLocation();
            UUID playerId = player.getUniqueId();
            Set<AetherHologram> current = visibleToPlayer.computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet());
            if (hologram.shouldView(player, loc)) {
                if (current.add(hologram)) {
                    hologram.spawnFor(player, dispatcher);
                }
            } else if (current.remove(hologram)) {
                hologram.despawnFor(player, dispatcher);
            }
        }
    }

    public void removePlayer(UUID playerId) {
        Set<AetherHologram> current = visibleToPlayer.remove(playerId);
        if (current == null || current.isEmpty()) {
            return;
        }
        for (AetherHologram holo : current) {
            holo.despawnFor(playerId, dispatcher);
        }
    }

    public int refreshAllDynamic() {
        int updated = 0;
        for (AetherHologram holo : byId.values()) {
            if (holo instanceof TextHologram text && text.isPerViewerDynamic()) {
                updated += text.refreshDynamic(dispatcher);
            }
        }
        return updated;
    }

    public void move(AetherHologram hologram, String newWorld, double x, double y, double z) {
        ChunkKey oldKey = hologram.chunkKey();
        hologram.teleport(newWorld, x, y, z, dispatcher);
        ChunkKey newKey = hologram.chunkKey();
        if (!oldKey.equals(newKey)) {
            CopyOnWriteArrayList<AetherHologram> oldBucket = byChunk.get(oldKey);
            if (oldBucket != null) {
                oldBucket.remove(hologram);
                if (oldBucket.isEmpty()) {
                    byChunk.remove(oldKey, oldBucket);
                }
            }
            byChunk.computeIfAbsent(newKey, ignored -> new CopyOnWriteArrayList<>()).add(hologram);
        }
    }

    public void unregisterByPrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return;
        }
        for (String id : new java.util.ArrayList<>(byId.keySet())) {
            if (id.startsWith(prefix)) {
                unregister(id);
            }
        }
    }

    public void clear() {
        for (AetherHologram holo : byId.values()) {
            holo.destroy(dispatcher);
        }
        byId.clear();
        byChunk.clear();
        visibleToPlayer.clear();
    }
}
