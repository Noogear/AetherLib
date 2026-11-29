package com.aether.runtime;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Paper/Folia runtime detection and safe event dispatch utilities.
 */
public final class PaperRuntime {

    private static final boolean FOLIA = detectFolia();

    private PaperRuntime() {
    }

    private static boolean detectFolia() {
        try {
            if (ServerBuildInfo.buildInfo().isBrandCompatible(Key.key("papermc", "folia"))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    public static boolean isFolia() {
        return FOLIA;
    }

    public static boolean isServerAvailable() {
        return Bukkit.getServer() != null;
    }

    public static boolean isCurrentThreadAsync() {
        return Bukkit.getServer() != null && !Bukkit.isPrimaryThread();
    }

    public static void callEvent(Event event) {
        if (Bukkit.getServer() != null && event != null) {
            Bukkit.getPluginManager().callEvent(event);
        }
    }

    /**
     * Dispatches an asynchronous Paper event safely whether the caller is on the main thread,
     * a Folia region thread, or an async worker. No-op in unit tests without a running server.
     */
    public static void callEventAsync(@Nullable Plugin plugin, Supplier<? extends Event> eventSupplier) {
        Objects.requireNonNull(eventSupplier, "eventSupplier");
        if (Bukkit.getServer() == null) {
            return;
        }
        if (isCurrentThreadAsync() || plugin == null) {
            Event event = eventSupplier.get();
            if (event != null) {
                Bukkit.getPluginManager().callEvent(event);
            }
            return;
        }
        Bukkit.getAsyncScheduler().runNow(plugin, ignored -> {
            Event event = eventSupplier.get();
            if (event != null) {
                Bukkit.getPluginManager().callEvent(event);
            }
        });
    }
}
