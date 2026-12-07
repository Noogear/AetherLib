package com.aether.packet;

import com.aether.runtime.spatial.AsyncSpatialEngine;
import org.bukkit.plugin.Plugin;
import com.github.retrooper.packetevents.protocol.player.User;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Lock-free viewer registry backed by {@link WorldSpatialGrid} with cached PacketEvents
 * {@link User} handles so async event loops can diff nearby viewers without touching Bukkit threads.
 */
public final class SpatialViewerTracker {

    private final WorldSpatialGrid grid = new WorldSpatialGrid();

    public AsyncSpatialEngine.Handle attach(Plugin owner, AsyncSpatialEngine engine, double threshold, long intervalMillis) {
        this.engine = engine;
        return engine.subscribeAsync(owner, threshold, intervalMillis, null, pose ->
                grid.updatePlayer(pose.playerId(), AetherNettyIngress.user(pose.playerId()),
                        pose.worldId(), pose.x(), pose.y(), pose.z()));
    }

    private volatile AsyncSpatialEngine engine;

    public WorldSpatialGrid grid() {
        return grid;
    }

    public void untrackPlayer(UUID playerId) {
        var spatial = engine;
        if (spatial != null) spatial.execute(playerId, () -> grid.removePlayer(playerId));
    }

    public List<WorldSpatialGrid.ViewerEntry> queryNearbyViewers(UUID worldId, double x, double y, double z, double radius) {
        return grid.queryNearbyUsers(worldId, x, y, z, radius);
    }

    public AsyncViewerDiff computeViewerDiffAsync(UUID worldId, double x, double y, double z,
                                                   double viewDistance, double hysteresisBlocks,
                                                   Set<UUID> currentViewers) {
        if (worldId == null) {
            return new AsyncViewerDiff(List.of(), List.copyOf(currentViewers));
        }
        List<UUID> removed = null;
        double exitDistance = Math.max(0.0, viewDistance) + Math.max(0.0, hysteresisBlocks);
        for (UUID existing : currentViewers) {
            if (!grid.isWithinDistance(existing, worldId, x, y, z, exitDistance)) {
                if (removed == null) removed = new ArrayList<>();
                removed.add(existing);
            }
        }
        List<WorldSpatialGrid.ViewerEntry> added =
                grid.queryNewNearbyUsers(worldId, x, y, z, viewDistance, currentViewers);
        return added.isEmpty() && removed == null ? AsyncViewerDiff.EMPTY
                : new AsyncViewerDiff(added, removed == null ? List.of() : removed);
    }

    public void clear() {
        grid.clear();
    }

    public record AsyncViewerDiff(List<WorldSpatialGrid.ViewerEntry> added, List<UUID> removed) {
        private static final AsyncViewerDiff EMPTY = new AsyncViewerDiff(List.of(), List.of());
    }
}
