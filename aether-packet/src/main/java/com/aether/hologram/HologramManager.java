package com.aether.hologram;

import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PaperChunkVisibilityBridge;
import com.aether.packet.SpatialVisibilityTracker;
import com.aether.packet.VisibilityMode;
import com.aether.packet.WorldSpatialGrid;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class HologramManager {

    private final EntityIdAllocator entityIdAllocator;
    private final PacketDispatcher dispatcher;
    private final SpatialVisibilityTracker<String, AetherHologram> tracker;
    private volatile @Nullable Plugin ownerPlugin;

    public HologramManager() {
        this(new EntityIdAllocator(), new PacketDispatcher());
    }

    public HologramManager(EntityIdAllocator entityIdAllocator, PacketDispatcher dispatcher) {
        this.entityIdAllocator = Objects.requireNonNull(entityIdAllocator);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.tracker = new SpatialVisibilityTracker<>(
                new SpatialVisibilityTracker.Adapter<>() {
                    @Override public String worldName(AetherHologram h) { return h.worldName(); }
                    @Override public double x(AetherHologram h) { return h.x(); }
                    @Override public double y(AetherHologram h) { return h.y(); }
                    @Override public double z(AetherHologram h) { return h.z(); }
                    @Override public VisibilityMode visibilityMode(AetherHologram h) { return h.visibilityMode(); }
                    @Override public double viewDistance(AetherHologram h) { return h.viewDistance(); }
                    @Override public boolean canView(AetherHologram h, UUID playerId) { return !h.isDestroyed() && h.canView(playerId); }
                },
                new SpatialVisibilityTracker.Listener<>() {
                    @Override
                    public void onEnter(String id, AetherHologram h, UUID playerId, User user) {
                        if (!h.isDestroyed()) {
                            h.spawnFor(playerId, user, dispatcher, ownerPlugin);
                        }
                    }

                    @Override
                    public void onLeave(String id, AetherHologram h, UUID playerId, User user, boolean playerQuit) {
                        h.despawnFor(playerId, dispatcher);
                    }
                }
        );
    }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner, PaperChunkVisibilityBridge bridge) {
        this.ownerPlugin = owner;
        PacketDispatcher.eventLoops(owner, 0);
        return tracker.attach(owner, bridge);
    }

    public WorldSpatialGrid spatialGrid() { return tracker.spatialGrid(); }
    public EntityIdAllocator entityIdAllocator() { return entityIdAllocator; }
    public PacketDispatcher dispatcher() { return dispatcher; }
    public int allocateEntityId() { return entityIdAllocator.nextEntityId(); }
    public @Nullable AetherHologram get(String id) { return tracker.get(id); }
    public Collection<AetherHologram> all() { return tracker.all(); }
    public int size() { return tracker.size(); }

    public void configureVisibility(double searchRadius, double moveThreshold, double hysteresis) {
        tracker.configureVisibility(searchRadius, moveThreshold, hysteresis);
    }

    public void register(AetherHologram hologram) {
        AetherHologram previous = tracker.register(hologram.id(), hologram);
        if (previous != null && previous != hologram) {
            previous.markDestroyed();
            for (UUID viewer : List.copyOf(previous.viewerUsers.keySet())) {
                previous.despawnFor(viewer, dispatcher);
            }
        }
    }

    public void unregister(String id) {
        AetherHologram removed = tracker.unregister(id);
        if (removed != null) {
            removed.markDestroyed();
            for (UUID viewer : List.copyOf(removed.viewerUsers.keySet())) {
                removed.despawnFor(viewer, dispatcher);
            }
        }
    }

    public void refreshVisibility(AetherHologram hologram) {
        if (hologram.isDestroyed()) return;
        tracker.refresh(hologram.id(), hologram);
    }

    public Collection<User> nearbyUsers(String world, double x, double y, double z, double distance) {
        return tracker.nearbyUsers(world, x, y, z, distance);
    }

    public List<UUID> candidateViewers(String id) {
        return tracker.candidateViewers(id);
    }

    public void removePlayer(UUID id) {
        tracker.removePlayer(id);
        for (AetherHologram holo : tracker.all()) {
            holo.despawnFor(id, dispatcher);
        }
    }

    public void unregisterByPrefix(String prefix) {
        if (prefix != null && !prefix.isEmpty()) {
            for (String id : tracker.keys()) {
                if (id.startsWith(prefix)) unregister(id);
            }
        }
    }

    public void clear() {
        for (String id : tracker.keys()) {
            unregister(id);
        }
        tracker.clear();
    }
}
