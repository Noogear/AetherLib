package com.aether.hook.skin;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Zero-hard-dependency reflection bridge for optional {@code SkinsRestorer} v15+ integration.
 */
public final class SkinsRestorerBridge {

    public record RawProperty(String value, @Nullable String signature) {
    }

    private volatile boolean available;
    private @Nullable Object playerStorage;
    private @Nullable Object skinStorage;
    private @Nullable Method getSkinForPlayerMethod;
    private @Nullable Method findOrCreateSkinDataMethod;
    private @Nullable Method inputDataGetPropertyMethod;
    private @Nullable Method skinPropGetValueMethod;
    private @Nullable Method skinPropGetSignatureMethod;
    private @Nullable Method applyEventGetPlayerMethod;

    public boolean init(Plugin plugin, @Nullable Logger logger, @Nullable Consumer<UUID> onPlayerSkinChanged) {
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("SkinsRestorer")) {
            this.available = false;
            return false;
        }
        try {
            Class<?> providerClass = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
            Object api = providerClass.getMethod("get").invoke(null);

            Object pStorage = api.getClass().getMethod("getPlayerStorage").invoke(api);
            Object sStorage = api.getClass().getMethod("getSkinStorage").invoke(api);

            this.getSkinForPlayerMethod = pStorage.getClass().getMethod("getSkinForPlayer", UUID.class, String.class);
            this.findOrCreateSkinDataMethod = sStorage.getClass().getMethod("findOrCreateSkinData", String.class);

            Class<?> skinPropertyClass = Class.forName("net.skinsrestorer.api.property.SkinProperty");
            this.skinPropGetValueMethod = skinPropertyClass.getMethod("getValue");
            this.skinPropGetSignatureMethod = skinPropertyClass.getMethod("getSignature");

            Class<?> inputDataClass = Class.forName("net.skinsrestorer.api.property.InputDataResult");
            this.inputDataGetPropertyMethod = inputDataClass.getMethod("getProperty");

            this.playerStorage = pStorage;
            this.skinStorage = sStorage;
            this.available = true;

            if (onPlayerSkinChanged != null) {
                subscribeSkinEvents(plugin, api, onPlayerSkinChanged);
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

    private void subscribeSkinEvents(Plugin plugin, Object api, Consumer<UUID> onPlayerSkinChanged) {
        try {
            Object eventBus = api.getClass().getMethod("getEventBus").invoke(api);
            Class<?> eventClass = Class.forName("net.skinsrestorer.api.event.SkinApplyEvent");
            this.applyEventGetPlayerMethod = eventClass.getMethod("getPlayer", Class.class);
            Method subscribeMethod = eventBus.getClass().getMethod("subscribe", Object.class, Class.class, Consumer.class);
            Consumer<Object> listener = event -> {
                try {
                    Object playerObj = applyEventGetPlayerMethod.invoke(event, Player.class);
                    if (playerObj instanceof Player player) {
                        onPlayerSkinChanged.accept(player.getUniqueId());
                    }
                } catch (Throwable ignored) {
                }
            };
            subscribeMethod.invoke(eventBus, plugin, eventClass, listener);
        } catch (Throwable ignored) {
        }
    }

    public boolean isAvailable() {
        return available;
    }

    public Optional<RawProperty> getPlayerSkin(UUID uuid, String playerName) {
        if (!available || playerStorage == null || getSkinForPlayerMethod == null) {
            return Optional.empty();
        }
        try {
            Object optObj = getSkinForPlayerMethod.invoke(playerStorage, uuid, playerName);
            if (optObj instanceof Optional<?> opt && opt.isPresent()) {
                return extract(opt.get());
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }

    public Optional<RawProperty> findOrCreateSkin(String input) {
        if (!available || skinStorage == null || findOrCreateSkinDataMethod == null) {
            return Optional.empty();
        }
        try {
            Object optObj = findOrCreateSkinDataMethod.invoke(skinStorage, input);
            if (optObj instanceof Optional<?> opt && opt.isPresent()) {
                Object prop = inputDataGetPropertyMethod.invoke(opt.get());
                return extract(prop);
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }

    private Optional<RawProperty> extract(@Nullable Object prop) {
        if (prop == null || skinPropGetValueMethod == null || skinPropGetSignatureMethod == null) {
            return Optional.empty();
        }
        try {
            Object valObj = skinPropGetValueMethod.invoke(prop);
            Object sigObj = skinPropGetSignatureMethod.invoke(prop);
            if (valObj instanceof String val && !val.isBlank()) {
                return Optional.of(new RawProperty(val, sigObj instanceof String s ? s : null));
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }
}
