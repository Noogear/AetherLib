package com.aether.hook.permission;

import com.aether.runtime.hub.AetherServiceHub;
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

    private static final int MAX_PLAYERS_CACHED = 4_096;
    private static final int MAX_PERMS_PER_PLAYER = 512;

    private record TimedBool(boolean value, long expiresAtNanos) {
    }

    private final Plugin plugin;
    private final long fallbackTtlMs;
    private final long fallbackTtlNanos;
    private final boolean syncCommandsOnChange;
    private final PermissionLimitResolver limits;
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, TimedBool>> playerBoolCache = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<UUID>> recalculateListeners = new CopyOnWriteArrayList<>();

    private volatile boolean luckPermsHooked;
    private volatile @Nullable AutoCloseable luckPermsSubscription;

    public static UnifiedPermissionService shared(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(UnifiedPermissionService.class, UnifiedPermissionService::new);
    }

    public static boolean allowsFeature(
            @Nullable Player player,
            boolean enforce,
            @Nullable String bypassPermission,
            @Nullable String node
    ) {
        return player != null && (!enforce
                || (bypassPermission != null && !bypassPermission.isBlank() && player.hasPermission(bypassPermission))
                || node == null || node.isBlank() || player.hasPermission(node));
    }

    public UnifiedPermissionService(Plugin plugin) {
        this(plugin, PermissionLimitResolver.DEFAULT_TTL_MS, true);
    }

    public UnifiedPermissionService(Plugin plugin, long fallbackTtlMs, boolean syncCommandsOnChange) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.fallbackTtlMs = Math.max(250L, fallbackTtlMs);
        this.fallbackTtlNanos = this.fallbackTtlMs * 1_000_000L;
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
        UUID uuid = player.getUniqueId();
        if (uuid == null) {
            return player.hasPermission(permission);
        }
        boolean eventDriven = luckPermsHooked;
        long now = eventDriven ? 0L : System.nanoTime();
        ConcurrentHashMap<String, TimedBool> perPlayer = playerBoolCache.get(uuid);
        if (perPlayer != null) {
            TimedBool cached = perPlayer.get(permission);
            if (cached != null && (eventDriven || cached.expiresAtNanos == Long.MAX_VALUE || now - cached.expiresAtNanos < 0L)) {
                return cached.value;
            }
        }
        boolean allowed = player.hasPermission(permission);
        if (perPlayer == null) {
            if (playerBoolCache.size() >= MAX_PLAYERS_CACHED) {
                playerBoolCache.clear();
            }
            perPlayer = playerBoolCache.computeIfAbsent(uuid, _ -> new ConcurrentHashMap<>(16));
        }
        if (perPlayer.size() < MAX_PERMS_PER_PLAYER) {
            perPlayer.put(permission, new TimedBool(allowed, eventDriven ? Long.MAX_VALUE : now + fallbackTtlNanos));
        }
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

    public AutoCloseable onPermissionRecalculate(Plugin owner, Consumer<UUID> listener) {
        AutoCloseable handle = onPermissionRecalculate(listener);
        return AetherServiceHub.forPlugin(owner).track(owner, handle);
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
