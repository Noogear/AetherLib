package com.aether.hook.permission;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Unified high-speed permission and numeric limit service combining:
 * <ul>
 *   <li>Per-player boolean permission cache invalidated instantly via LuckPerms
 *       {@code UserDataRecalculateEvent} (zero compile-time LuckPerms dependency via isolated reflection)
 *       or short-TTL fallback when LuckPerms is absent</li>
 *   <li>Delegated numeric limit resolution ({@link PermissionLimitResolver})</li>
 *   <li>Automatic Folia-safe {@link Player#updateCommands()} refresh whenever a player's permissions
 *       change so Paper Brigadier client tab-completion trees stay in sync live</li>
 * </ul>
 */
public final class UnifiedPermissionService implements Listener, AutoCloseable {

    private record CachedBool(boolean allowed, long expiresAtMs) {
    }

    private final Plugin plugin;
    private final long fallbackTtlMs;
    private final boolean syncCommandsOnChange;
    private final PermissionLimitResolver limits;
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, CachedBool>> playerBoolCache = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<UUID>> recalculateListeners = new CopyOnWriteArrayList<>();

    private volatile boolean luckPermsHooked;
    private volatile @Nullable AutoCloseable luckPermsSubscription;

    public UnifiedPermissionService(Plugin plugin) {
        this(plugin, PermissionLimitResolver.DEFAULT_TTL_MS, true);
    }

    public UnifiedPermissionService(Plugin plugin, long fallbackTtlMs, boolean syncCommandsOnChange) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.fallbackTtlMs = Math.max(250L, fallbackTtlMs);
        this.syncCommandsOnChange = syncCommandsOnChange;
        this.limits = new PermissionLimitResolver(this.fallbackTtlMs);
        if (Bukkit.getServer() != null) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
            tryHookLuckPerms();
        }
    }

    public boolean isLuckPermsHooked() {
        return luckPermsHooked;
    }

    public PermissionLimitResolver limits() {
        return limits;
    }

    public boolean hasPermission(@Nullable CommandSender sender, @Nullable String permission) {
        if (sender == null) {
            return false;
        }
        if (permission == null || permission.isBlank()) {
            return true;
        }
        if (!(sender instanceof Player player)) {
            return sender.hasPermission(permission);
        }
        UUID uid = player.getUniqueId();
        ConcurrentHashMap<String, CachedBool> map = playerBoolCache.computeIfAbsent(uid, k -> new ConcurrentHashMap<>());
        long now = System.currentTimeMillis();
        CachedBool cached = map.get(permission);
        if (cached != null && (luckPermsHooked || cached.expiresAtMs() > now)) {
            return cached.allowed();
        }
        boolean allowed = player.hasPermission(permission);
        long expiry = luckPermsHooked ? Long.MAX_VALUE : (now + fallbackTtlMs);
        map.put(permission, new CachedBool(allowed, expiry));
        return allowed;
    }

    public int resolveMaxLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            @Nullable Map<String, Integer> groupLimits,
            int defaultLimit
    ) {
        return limits.resolveMaxLimit(player, cacheNamespace, bypassPermission, numericPrefix, groupLimits, defaultLimit);
    }

    public double resolveMaxDoubleLimit(
            Player player,
            String cacheNamespace,
            @Nullable String bypassPermission,
            @Nullable String numericPrefix,
            @Nullable Map<String, Double> groupLimits,
            double defaultLimit
    ) {
        return limits.resolveMaxDoubleLimit(player, cacheNamespace, bypassPermission, numericPrefix, groupLimits, defaultLimit);
    }

    public AutoCloseable onPermissionRecalculate(Consumer<UUID> listener) {
        Objects.requireNonNull(listener, "listener");
        recalculateListeners.add(listener);
        return () -> recalculateListeners.remove(listener);
    }

    public void invalidatePlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        playerBoolCache.remove(playerId);
        limits.invalidatePlayer(playerId);
    }

    public void invalidateAll() {
        playerBoolCache.clear();
        limits.invalidateAll();
    }

    public String backendName() {
        return luckPermsHooked ? "LuckPerms (event-cached)" : "Bukkit (TTL=" + fallbackTtlMs + "ms)";
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        invalidatePlayer(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        AutoCloseable sub = this.luckPermsSubscription;
        this.luckPermsSubscription = null;
        this.luckPermsHooked = false;
        if (sub != null) {
            try {
                sub.close();
            } catch (Throwable ignored) {
            }
        }
        invalidateAll();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void tryHookLuckPerms() {
        try {
            Class<?> lpClass = Class.forName("net.luckperms.api.LuckPerms");
            var registration = Bukkit.getServicesManager().getRegistration(lpClass);
            if (registration == null) {
                return;
            }
            Object lpApi = registration.getProvider();
            Object eventBus = lpClass.getMethod("getEventBus").invoke(lpApi);
            Class<?> recalcEventClass = Class.forName("net.luckperms.api.event.user.UserDataRecalculateEvent");
            Method getUser = recalcEventClass.getMethod("getUser");
            Class<?> userClass = Class.forName("net.luckperms.api.model.user.User");
            Method getUniqueId = userClass.getMethod("getUniqueId");

            Consumer<Object> listener = event -> {
                try {
                    Object user = getUser.invoke(event);
                    if (user != null) {
                        UUID uid = (UUID) getUniqueId.invoke(user);
                        if (uid != null) {
                            onLuckPermsRecalculate(uid);
                        }
                    }
                } catch (Throwable ignored) {
                }
            };

            Method subscribe = eventBus.getClass().getMethod("subscribe", Object.class, Class.class, Consumer.class);
            Object subscription = subscribe.invoke(eventBus, plugin, recalcEventClass, listener);
            if (subscription instanceof AutoCloseable closeable) {
                this.luckPermsSubscription = closeable;
                this.luckPermsHooked = true;
            }
        } catch (Throwable ignored) {
            this.luckPermsHooked = false;
        }
    }

    private void onLuckPermsRecalculate(UUID playerId) {
        invalidatePlayer(playerId);
        for (Consumer<UUID> listener : recalculateListeners) {
            try {
                listener.accept(playerId);
            } catch (Throwable ignored) {
            }
        }
        if (!syncCommandsOnChange || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        Player online = Bukkit.getPlayer(playerId);
        if (online != null && online.isOnline()) {
            try {
                online.getScheduler().run(plugin, t -> {
                    if (online.isOnline()) {
                        online.updateCommands();
                    }
                }, null);
            } catch (Throwable ignored) {
            }
        }
    }
}
