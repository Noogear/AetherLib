package com.aether.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Lock-free viewer registry backed by {@link WorldSpatialGrid} with cached PacketEvents
 * {@link User} handles so async event loops can diff nearby viewers without touching Bukkit threads.
 */
public final class SpatialViewerTracker {

    private final WorldSpatialGrid grid = new WorldSpatialGrid();

    public WorldSpatialGrid grid() {
        return grid;
    }

    public void seedOnlinePlayers() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshPlayerUser(player, player.getLocation());
        }
    }

    public void refreshPlayerUser(Player player, Location loc) {
        if (player == null || loc == null || loc.getWorld() == null) {
            return;
        }
        User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
        grid.updatePlayer(player.getUniqueId(), user, loc.getWorld().getUID(), loc.getX(), loc.getY(), loc.getZ());
    }

    public void trackPlayer(Player player, Location loc) {
        if (player == null || loc == null || loc.getWorld() == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        User cached = grid.cachedUser(playerId);
        if (cached == null) {
            cached = PacketEvents.getAPI().getPlayerManager().getUser(player);
        }
        grid.updatePlayer(playerId, cached, loc.getWorld().getUID(), loc.getX(), loc.getY(), loc.getZ());
    }

    public void untrackPlayer(UUID playerId) {
        grid.removePlayer(playerId);
    }

    public List<WorldSpatialGrid.ViewerEntry> queryNearbyViewers(UUID worldId, double x, double y, double z, double radius) {
        return grid.queryNearbyUsers(worldId, x, y, z, radius);
    }

    public AsyncViewerDiff computeViewerDiffAsync(
            UUID worldId,
            double x,
            double y,
            double z,
            double viewDistance,
            Set<UUID> currentViewers
    ) {
        if (worldId == null) {
            return new AsyncViewerDiff(List.of(), List.copyOf(currentViewers));
        }
        List<WorldSpatialGrid.ViewerEntry> nearby = grid.queryNearbyUsers(worldId, x, y, z, viewDistance);
        Set<UUID> desired = new HashSet<>(nearby.size());
        List<WorldSpatialGrid.ViewerEntry> added = new ArrayList<>();

        for (int i = 0, size = nearby.size(); i < size; i++) {
            WorldSpatialGrid.ViewerEntry entry = nearby.get(i);
            desired.add(entry.uuid());
            if (!currentViewers.contains(entry.uuid())) {
                added.add(entry);
            }
        }

        List<UUID> removed = new ArrayList<>();
        for (UUID existing : currentViewers) {
            if (!desired.contains(existing)) {
                removed.add(existing);
            }
        }
        return new AsyncViewerDiff(added, removed);
    }

    public void clear() {
        grid.clear();
    }

    public record AsyncViewerDiff(List<WorldSpatialGrid.ViewerEntry> added, List<UUID> removed) {
    }
}
