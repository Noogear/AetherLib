package com.aether.hook.skin;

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
 * Zero-hard-dependency {@link MethodHandle} bridge for optional {@code SkinsRestorer} v15+ integration.
 */
public final class SkinsRestorerBridge implements AutoCloseable {

    public record RawProperty(String value, @Nullable String signature) {
    }

    private volatile boolean available;
    private @Nullable Object playerStorage;
    private @Nullable Object skinStorage;
    private @Nullable MethodHandle getSkinForPlayerHandle;
    private @Nullable MethodHandle findOrCreateSkinDataHandle;
    private @Nullable MethodHandle inputDataGetPropertyHandle;
    private @Nullable MethodHandle skinPropGetValueHandle;
    private @Nullable MethodHandle skinPropGetSignatureHandle;

    public boolean init(Plugin plugin, @Nullable Logger logger, @Nullable Consumer<UUID> onPlayerSkinChanged) {
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
            this.available = false;
            return false;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> providerClass = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
            Class<?> apiClass = Class.forName("net.skinsrestorer.api.SkinsRestorer");
            Object api = lookup.findStatic(providerClass, "get", MethodType.methodType(apiClass)).invoke();

            Class<?> playerStorageClass = Class.forName("net.skinsrestorer.api.storage.PlayerStorage");
            Class<?> skinStorageClass = Class.forName("net.skinsrestorer.api.storage.SkinStorage");
            Class<?> skinPropertyClass = Class.forName("net.skinsrestorer.api.property.SkinProperty");
            Class<?> inputDataClass = Class.forName("net.skinsrestorer.api.property.InputDataResult");

            Object pStorage = lookup.findVirtual(apiClass, "getPlayerStorage", MethodType.methodType(playerStorageClass)).invoke(api);
            Object sStorage = lookup.findVirtual(apiClass, "getSkinStorage", MethodType.methodType(skinStorageClass)).invoke(api);

            this.getSkinForPlayerHandle = lookup.findVirtual(
                    playerStorageClass, "getSkinForPlayer", MethodType.methodType(Optional.class, UUID.class, String.class));
            this.findOrCreateSkinDataHandle = lookup.findVirtual(
                    skinStorageClass, "findOrCreateSkinData", MethodType.methodType(Optional.class, String.class));
            this.inputDataGetPropertyHandle = lookup.findVirtual(
                    inputDataClass, "getProperty", MethodType.methodType(skinPropertyClass));
            this.skinPropGetValueHandle = lookup.findVirtual(
                    skinPropertyClass, "getValue", MethodType.methodType(String.class));
            this.skinPropGetSignatureHandle = lookup.findVirtual(
                    skinPropertyClass, "getSignature", MethodType.methodType(String.class));

            this.playerStorage = pStorage;
            this.skinStorage = sStorage;
            this.available = true;

            if (onPlayerSkinChanged != null) {
                subscribeSkinEvents(lookup, plugin, apiClass, api, onPlayerSkinChanged);
            }
            if (logger != null) {
                logger.info("Connected to SkinsRestorer skin cache bridge.");
            }
            return true;
        } catch (Throwable ignored) {
            this.available = false;
            return false;
        }
    }

    private void subscribeSkinEvents(
            MethodHandles.Lookup lookup,
            Plugin plugin,
            Class<?> apiClass,
            Object api,
            Consumer<UUID> onPlayerSkinChanged
    ) {
        try {
            Class<?> eventBusClass = Class.forName("net.skinsrestorer.api.event.SkinsRestorerEventBus");
            Class<?> eventClass = Class.forName("net.skinsrestorer.api.event.SkinApplyEvent");
            Object eventBus = lookup.findVirtual(apiClass, "getEventBus", MethodType.methodType(eventBusClass)).invoke(api);
            MethodHandle getPlayer = lookup.findVirtual(eventClass, "getPlayer", MethodType.methodType(Object.class, Class.class));
            MethodHandle subscribe = lookup.findVirtual(
                    eventBusClass, "subscribe", MethodType.methodType(void.class, Object.class, Class.class, Consumer.class));
            Consumer<Object> listener = event -> {
                try {
                    Object playerObj = getPlayer.invoke(event, Player.class);
                    if (playerObj instanceof Player player) {
                        onPlayerSkinChanged.accept(player.getUniqueId());
                    }
                } catch (Throwable ignored) {
                }
            };
            subscribe.invoke(eventBus, plugin, eventClass, listener);
        } catch (Throwable ignored) {
        }
    }

    public boolean isAvailable() {
        return available;
    }

    public Optional<RawProperty> getPlayerSkin(UUID uuid, String playerName) {
        if (!available || playerStorage == null || getSkinForPlayerHandle == null) {
            return Optional.empty();
        }
        try {
            Object optObj = getSkinForPlayerHandle.invoke(playerStorage, uuid, playerName);
            if (optObj instanceof Optional<?> opt && opt.isPresent()) {
                return extract(opt.get());
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }

    public Optional<RawProperty> findOrCreateSkin(String input) {
        if (!available || skinStorage == null || findOrCreateSkinDataHandle == null || inputDataGetPropertyHandle == null) {
            return Optional.empty();
        }
        try {
            Object optObj = findOrCreateSkinDataHandle.invoke(skinStorage, input);
            if (optObj instanceof Optional<?> opt && opt.isPresent()) {
                Object prop = inputDataGetPropertyHandle.invoke(opt.get());
                return extract(prop);
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }

    @Override
    public void close() {
        this.available = false;
        this.playerStorage = null;
        this.skinStorage = null;
    }

    private Optional<RawProperty> extract(@Nullable Object prop) {
        if (prop == null || skinPropGetValueHandle == null || skinPropGetSignatureHandle == null) {
            return Optional.empty();
        }
        try {
            String val = (String) skinPropGetValueHandle.invoke(prop);
            String sig = (String) skinPropGetSignatureHandle.invoke(prop);
            if (val != null && !val.isBlank()) {
                return Optional.of(new RawProperty(val, sig));
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }
}
