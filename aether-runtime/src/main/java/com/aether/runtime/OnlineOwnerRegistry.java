package com.aether.runtime;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe O(1) registry tracking online players so async worker shards never invoke
 * {@link Bukkit#getPlayer(UUID)} off the server thread.
 */
public final class OnlineOwnerRegistry {

    private final Set<UUID> onlineOwners = ConcurrentHashMap.newKeySet();

    public void seedOnlinePlayers() {
        if (Bukkit.getServer() == null) {
            return;
        }
        onlineOwners.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlineOwners.add(player.getUniqueId());
        }
    }

    public void markOnline(@Nullable UUID playerId) {
        if (playerId != null) {
            onlineOwners.add(playerId);
        }
    }

    public void markOffline(@Nullable UUID playerId) {
        if (playerId != null) {
            onlineOwners.remove(playerId);
        }
    }

    public boolean isOnline(@Nullable UUID playerId) {
        return playerId != null && onlineOwners.contains(playerId);
    }

    public int onlineCount() {
        return onlineOwners.size();
    }

    public void clear() {
        onlineOwners.clear();
    }
}
