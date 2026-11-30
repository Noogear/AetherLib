package com.aether.hook.permission;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Zero-hard-dependency {@link MethodHandle} bridge to LuckPerms {@code CachedPermissionData}
 * with live {@code UserDataRecalculateEvent} cache invalidation.
 */
public final class LuckPermsBridge implements AutoCloseable {

    private final boolean available;
    private final @Nullable Object api;
    private final @Nullable MethodHandle getUserManagerHandle;
    private final @Nullable MethodHandle getUserHandle;
    private final @Nullable MethodHandle getCachedDataHandle;
    private final @Nullable MethodHandle getPermissionDataHandle;
    private final @Nullable MethodHandle checkPermissionHandle;
    private final @Nullable MethodHandle tristateAsBooleanHandle;
    private final @Nullable MethodHandle closeSubHandle;
    private final @Nullable Object subscription;

    public LuckPermsBridge(@Nullable Plugin plugin, @Nullable Logger logger, @Nullable Consumer<UUID> onRecalculate) {
        Object resolvedApi = null;
        MethodHandle userMgrH = null;
        MethodHandle getUserH = null;
        MethodHandle getCachedH = null;
        MethodHandle getPermDataH = null;
        MethodHandle checkPermH = null;
        MethodHandle asBoolH = null;
        MethodHandle closeSubH = null;
        Object subObj = null;
        boolean ok = false;

        if (Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
            try {
                Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider");
                Class<?> lpClass = Class.forName("net.luckperms.api.LuckPerms");
                Class<?> userMgrClass = Class.forName("net.luckperms.api.model.user.UserManager");
                Class<?> userClass = Class.forName("net.luckperms.api.model.user.User");
                Class<?> cachedDataClass = Class.forName("net.luckperms.api.cacheddata.CachedDataManager");
                Class<?> permDataClass = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData");
                Class<?> tristateClass = Class.forName("net.luckperms.api.util.Tristate");

                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                MethodHandle getProvider = lookup.findStatic(providerClass, "get", MethodType.methodType(lpClass));
                resolvedApi = getProvider.invoke();

                userMgrH = lookup.findVirtual(lpClass, "getUserManager", MethodType.methodType(userMgrClass));
                getUserH = lookup.findVirtual(userMgrClass, "getUser", MethodType.methodType(userClass, UUID.class));
                getCachedH = lookup.findVirtual(userClass, "getCachedData", MethodType.methodType(cachedDataClass));
                getPermDataH = lookup.findVirtual(cachedDataClass, "getPermissionData", MethodType.methodType(permDataClass));
                checkPermH = lookup.findVirtual(permDataClass, "checkPermission", MethodType.methodType(tristateClass, String.class));
                asBoolH = lookup.findVirtual(tristateClass, "asBoolean", MethodType.methodType(boolean.class));
                ok = true;

                if (plugin != null && onRecalculate != null) {
                    try {
                        Class<?> eventBusClass = Class.forName("net.luckperms.api.event.EventBus");
                        Class<?> recalcClass = Class.forName("net.luckperms.api.event.user.UserDataRecalculateEvent");
                        Class<?> subClass = Class.forName("net.luckperms.api.event.EventSubscription");
                        MethodHandle getBus = lookup.findVirtual(lpClass, "getEventBus", MethodType.methodType(eventBusClass));
                        MethodHandle subscribe = lookup.findVirtual(
                                eventBusClass,
                                "subscribe",
                                MethodType.methodType(subClass, Object.class, Class.class, Consumer.class)
                        );
                        MethodHandle getEventUser = lookup.findVirtual(recalcClass, "getUser", MethodType.methodType(userClass));
                        MethodHandle getUniqueId = lookup.findVirtual(userClass, "getUniqueId", MethodType.methodType(UUID.class));
                        closeSubH = lookup.findVirtual(subClass, "close", MethodType.methodType(void.class));

                        Object bus = getBus.invoke(resolvedApi);
                        Consumer<Object> listener = event -> {
                            try {
                                Object u = getEventUser.invoke(event);
                                if (u != null) {
                                    UUID uuid = (UUID) getUniqueId.invoke(u);
                                    if (uuid != null) {
                                        onRecalculate.accept(uuid);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        };
                        subObj = subscribe.invoke(bus, plugin, recalcClass, listener);
                    } catch (Throwable ignored) {
                    }
                }
                if (logger != null) {
                    logger.info("Connected to LuckPerms CachedPermissionData bridge.");
                }
            } catch (Throwable ignored) {
                ok = false;
            }
        }

        this.available = ok;
        this.api = resolvedApi;
        this.getUserManagerHandle = userMgrH;
        this.getUserHandle = getUserH;
        this.getCachedDataHandle = getCachedH;
        this.getPermissionDataHandle = getPermDataH;
        this.checkPermissionHandle = checkPermH;
        this.tristateAsBooleanHandle = asBoolH;
        this.closeSubHandle = closeSubH;
        this.subscription = subObj;
    }

    public boolean isAvailable() {
        return available && api != null;
    }

    public Optional<Boolean> checkPermission(UUID uuid, String permission) {
        if (!isAvailable() || uuid == null || permission == null || permission.isBlank()) {
            return Optional.empty();
        }
        try {
            Object userMgr = getUserManagerHandle.invoke(api);
            Object user = getUserHandle.invoke(userMgr, uuid);
            if (user == null) {
                return Optional.empty();
            }
            Object cached = getCachedDataHandle.invoke(user);
            Object permData = getPermissionDataHandle.invoke(cached);
            Object tristate = checkPermissionHandle.invoke(permData, permission);
            return Optional.of((boolean) tristateAsBooleanHandle.invoke(tristate));
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    public boolean hasPermission(Player player, String permission) {
        if (player == null || permission == null || permission.isBlank()) {
            return true;
        }
        if (!isAvailable()) {
            return player.hasPermission(permission);
        }
        try {
            Object userMgr = getUserManagerHandle.invoke(api);
            Object user = getUserHandle.invoke(userMgr, player.getUniqueId());
            if (user == null) {
                return player.hasPermission(permission);
            }
            Object cached = getCachedDataHandle.invoke(user);
            Object permData = getPermissionDataHandle.invoke(cached);
            Object tristate = checkPermissionHandle.invoke(permData, permission);
            return (boolean) tristateAsBooleanHandle.invoke(tristate);
        } catch (Throwable ignored) {
            return player.hasPermission(permission);
        }
    }

    @Override
    public void close() {
        if (subscription != null && closeSubHandle != null) {
            try {
                closeSubHandle.invoke(subscription);
            } catch (Throwable ignored) {
            }
        }
    }
}
