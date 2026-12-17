package com.aether.runtime;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerHideEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShowEntityEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight three-layer player visibility &amp; vanish tracker on {@link AetherServiceHub}:
 * <ul>
 *   <li><b>L1</b>: Standard Bukkit {@code "vanished"} metadata ({@link #isVanished(Player)}).</li>
 *   <li><b>L2</b>: Per-viewer Bukkit hide/show cache + Folia-safe {@link Player#canSee(Player)}.</li>
 *   <li><b>L3</b>: Optional TabList {@code PLAYER_INFO_REMOVE}/{@code ADD_PLAYER} denylist fed by
 *       {@code aether-packet}'s {@code AetherNettyIngress}.</li>
 * </ul>
 */
public final class PlayerVisibility implements Listener, AutoCloseable {

    private static volatile @Nullable PlayerVisibility fallbackInstance;

    private final ConcurrentHashMap<UUID, Set<UUID>> bukkitHidden = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<UUID>> tabHidden = new ConcurrentHashMap<>();
    private volatile boolean listening;
    private volatile boolean closed;

    public static PlayerVisibility sharedOrLocal(Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        var instance = AetherServiceHub.forPlugin(owner).engine(PlayerVisibility.class, host -> {
            var vis = new PlayerVisibility();
            vis.listening = true;
            host.getServer().getPluginManager().registerEvents(vis, host);
            return vis;
        });
        if (AetherServiceHub.shared() == null) fallbackInstance = instance;
        return instance;
    }

    public static @Nullable PlayerVisibility active() {
        var hub = AetherServiceHub.shared();
        if (hub != null) {
            var shared = hub.findEngine(PlayerVisibility.class);
            if (shared != null && !shared.closed) return shared;
        }
        var local = fallbackInstance;
        return (local != null && !local.closed) ? local : null;
    }

    @SuppressWarnings("deprecation") // SuperVanish/PremiumVanish/EssentialsX/CMI standard Bukkit metadata interop
    public static boolean isVanished(@Nullable Player target) {
        if (target == null || !target.hasMetadata("vanished")) return false;
        for (var mv : target.getMetadata("vanished")) {
            if (mv.asBoolean()) return true;
        }
        return false;
    }

    public static boolean isPubliclyVisible(@Nullable Player target) {
        return target != null && target.getGameMode() != GameMode.SPECTATOR && !isVanished(target);
    }

    public static boolean canSee(@Nullable CommandSender viewer, @Nullable Player target) {
        if (target == null) return false;
        if (!(viewer instanceof Player vp)) return true;
        UUID vid = vp.getUniqueId(), tid = target.getUniqueId();
        if (vid.equals(tid)) return true;
        var engine = active();
        if (engine != null && engine.isHiddenCached(vid, tid)) return false;
        return !canQueryBukkitCanSee(vp) || vp.canSee(target);
    }

    /** Lock-free UUID-only L2+L3 check safe on async workers, ShardedEventLoop, and Netty threads. */
    public static boolean canSeeAsync(@Nullable UUID viewerId, @Nullable UUID targetId) {
        if (targetId == null) return false;
        if (viewerId == null || viewerId.equals(targetId)) return true;
        var engine = active();
        return engine == null || !engine.isHiddenCached(viewerId, targetId);
    }

    public boolean isHiddenCached(UUID viewerId, UUID targetId) {
        Set<UUID> hidden = bukkitHidden.get(viewerId);
        if (hidden != null && hidden.contains(targetId)) return true;
        Set<UUID> tab = tabHidden.get(viewerId);
        return tab != null && tab.contains(targetId);
    }

    public void setTabHidden(UUID viewerId, UUID targetId, boolean hidden) {
        if (closed || viewerId == null || targetId == null || viewerId.equals(targetId)) return;
        if (hidden) {
            tabHidden.computeIfAbsent(viewerId, _ -> ConcurrentHashMap.newKeySet()).add(targetId);
        } else {
            Set<UUID> set = tabHidden.get(viewerId);
            if (set != null) set.remove(targetId);
        }
    }

    public void forgetViewer(@Nullable UUID viewerId) {
        if (viewerId != null) tabHidden.remove(viewerId);
    }

    public void forgetPlayer(@Nullable UUID playerId) {
        if (playerId == null) return;
        bukkitHidden.remove(playerId);
        tabHidden.remove(playerId);
        for (Set<UUID> set : bukkitHidden.values()) set.remove(playerId);
        for (Set<UUID> set : tabHidden.values()) set.remove(playerId);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHideEntity(PlayerHideEntityEvent event) {
        if (event.getEntity() instanceof Player hidden) {
            UUID vid = event.getPlayer().getUniqueId(), tid = hidden.getUniqueId();
            if (!vid.equals(tid)) bukkitHidden.computeIfAbsent(vid, _ -> ConcurrentHashMap.newKeySet()).add(tid);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onShowEntity(PlayerShowEntityEvent event) {
        if (event.getEntity() instanceof Player shown) {
            Set<UUID> set = bukkitHidden.get(event.getPlayer().getUniqueId());
            if (set != null) set.remove(shown.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        forgetPlayer(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() {
        closed = true;
        if (listening) {
            HandlerList.unregisterAll(this);
            listening = false;
        }
        if (fallbackInstance == this) fallbackInstance = null;
        bukkitHidden.clear();
        tabHidden.clear();
    }

    private static boolean canQueryBukkitCanSee(Player viewer) {
        if (Bukkit.getServer() == null) return true;
        try {
            return Bukkit.isOwnedByCurrentRegion(viewer);
        } catch (Throwable ignored) {
            return Bukkit.isPrimaryThread();
        }
    }
}
