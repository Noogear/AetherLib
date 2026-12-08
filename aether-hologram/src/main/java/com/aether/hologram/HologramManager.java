package com.aether.hologram;

import com.aether.packet.ChunkSpatialVisibilityIndex;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PaperChunkVisibilityBridge;
import com.aether.packet.VisibilityMode;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class HologramManager {
    private final EntityIdAllocator entityIdAllocator;
    private final PacketDispatcher dispatcher;
    private volatile @Nullable Plugin ownerPlugin;
    private final ConcurrentHashMap<String, AetherHologram> byId = new ConcurrentHashMap<>();
    private final ChunkSpatialVisibilityIndex<String, AetherHologram> index = new ChunkSpatialVisibilityIndex<>(
            new ChunkSpatialVisibilityIndex.Adapter<>() {
                @Override public String idOf(AetherHologram node) { return node.id(); }
                @Override public String worldOf(AetherHologram node) { return node.worldName(); }
                @Override public double xOf(AetherHologram node) { return node.x(); }
                @Override public double yOf(AetherHologram node) { return node.y(); }
                @Override public double zOf(AetherHologram node) { return node.z(); }
                @Override public VisibilityMode mode(AetherHologram node, VisibilityMode configured) {
                    return node.visibilityMode();
                }
                @Override public double primaryRadius(AetherHologram node, double configured) {
                    return Math.sqrt(node.viewDistanceSq());
                }
                @Override public boolean canViewPrimary(AetherHologram node, UUID id) {
                    return node.canView(id);
                }
                @Override public void onEnterPrimary(AetherHologram node, UUID id, @Nullable User user) {
                    if (user != null) node.spawnFor(id, user, dispatcher, ownerPlugin);
                }
                @Override public void onLeavePrimary(AetherHologram node, UUID id, @Nullable User user) {
                    node.despawnFor(id, dispatcher);
                }
            });

    public HologramManager() {
        this(new EntityIdAllocator(), new PacketDispatcher());
    }

    public HologramManager(EntityIdAllocator entityIdAllocator, PacketDispatcher dispatcher) {
        this.entityIdAllocator = Objects.requireNonNull(entityIdAllocator);
        this.dispatcher = Objects.requireNonNull(dispatcher);
    }

    public PaperChunkVisibilityBridge.Handle attach(Plugin owner, PaperChunkVisibilityBridge bridge) {
        this.ownerPlugin = owner;
        PacketDispatcher.eventLoops(owner, 0);
        return index.attach(owner, bridge, true);
    }

    public EntityIdAllocator entityIdAllocator() { return entityIdAllocator; }
    public PacketDispatcher dispatcher() { return dispatcher; }
    public int allocateEntityId() { return entityIdAllocator.nextEntityId(); }
    public @Nullable AetherHologram get(String id) { return byId.get(id); }
    public Collection<AetherHologram> all() { return List.copyOf(byId.values()); }
    public int size() { return byId.size(); }

    public void configureVisibility(double searchRadius, double moveThreshold, double hysteresis) {
        index.configure(VisibilityMode.NEAR_RADIUS, searchRadius, 0, moveThreshold, 0, hysteresis, 0);
    }

    public void register(AetherHologram hologram) {
        byId.compute(hologram.id(), (id, old) -> {
            if (old != hologram) {
                if (old != null) old.markDestroyed();
                index.register(hologram);
            }
            return hologram;
        });
    }

    public void unregister(String id) {
        byId.computeIfPresent(id, (key, hologram) -> {
            hologram.markDestroyed();
            index.unregister(key);
            return null;
        });
    }

    public void refreshVisibility(AetherHologram hologram) {
        index.refreshNodeForWorld(hologram.id());
    }

    public Collection<User> nearbyUsers(String world, double x, double y, double z, double distance) {
        return index.nearbyUsers(world, x, y, z, distance);
    }

    public List<UUID> candidateViewers(String id) { return index.candidateViewers(id); }

    public void removePlayer(UUID id) { index.removePlayer(id); }

    public void unregisterByPrefix(String prefix) {
        if (prefix != null && !prefix.isEmpty()) {
            for (String id : byId.keySet()) if (id.startsWith(prefix)) unregister(id);
        }
    }

    public void clear() {
        for (String id : List.copyOf(byId.keySet())) unregister(id);
        index.clear();
    }
}
