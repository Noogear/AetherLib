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
    private static final MinecraftVersion MC_VERSION = detectMinecraftVersion();

    private PaperRuntime() {
    }

    private static boolean detectFolia() {
        try {
            return ServerBuildInfo.buildInfo().isBrandCompatible(Key.key("papermc", "folia"));
        } catch (Throwable ignored) {
            // Unit-test environment without Paper's ServerBuildInfo service provider.
            return false;
        }
    }

    private static MinecraftVersion detectMinecraftVersion() {
        try {
            return MinecraftVersion.parse(ServerBuildInfo.buildInfo().minecraftVersionId());
        } catch (Throwable ignored) {
            return MinecraftVersion.UNKNOWN;
        }
    }

    public static MinecraftVersion minecraftVersion() {
        return MC_VERSION;
    }

    public static boolean isAtLeast(int major, int minor, int patch) {
        return MC_VERSION.isAtLeast(major, minor, patch);
    }

    /**
     * Semantic Minecraft version supporting both {@code 1.21.x} and {@code 26.x} versioning schemes.
     */
    public record MinecraftVersion(int major, int minor, int patch) implements Comparable<MinecraftVersion> {
        public static final MinecraftVersion UNKNOWN = new MinecraftVersion(0, 0, 0);

        public static MinecraftVersion parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return UNKNOWN;
            }
            String cleaned = raw.trim();
            int dash = cleaned.indexOf('-');
            if (dash >= 0) {
                cleaned = cleaned.substring(0, dash);
            }
            String[] parts = cleaned.split("\\.");
            try {
                int maj = parts.length >= 1 ? Integer.parseInt(parts[0]) : 0;
                int min = parts.length >= 2 ? Integer.parseInt(parts[1]) : 0;
                int pat = parts.length >= 3 ? Integer.parseInt(parts[2]) : 0;
                return new MinecraftVersion(maj, min, pat);
            } catch (NumberFormatException ignored) {
                return UNKNOWN;
            }
        }

        public boolean isAtLeast(int reqMajor, int reqMinor, int reqPatch) {
            return compareTo(new MinecraftVersion(reqMajor, reqMinor, reqPatch)) >= 0;
        }

        @Override
        public int compareTo(MinecraftVersion other) {
            int c = Integer.compare(this.major, other.major);
            if (c != 0) return c;
            c = Integer.compare(this.minor, other.minor);
            if (c != 0) return c;
            return Integer.compare(this.patch, other.patch);
        }
    }

    public static boolean isFolia() {
        return FOLIA;
    }

    public static boolean isServerAvailable() {
        return Bukkit.getServer() != null;
    }

    private static final class TickThreads {
        private static final Class<?> TYPE = bind();

        private static Class<?> bind() {
            try {
                return Class.forName("ca.spottedleaf.moonrise.common.util.TickThread", false,
                        Bukkit.getServer().getClass().getClassLoader());
            } catch (ClassNotFoundException ex) {
                throw new IllegalStateException("Paper 26.3 TickThread is unavailable", ex);
            }
        }
    }

    public static boolean isTickThread() {
        return Bukkit.getServer() != null && (Bukkit.isGlobalTickThread() || Bukkit.isPrimaryThread()
                || isFolia() && TickThreads.TYPE.isInstance(Thread.currentThread()));
    }

    public static boolean isCurrentThreadAsync() {
        return Bukkit.getServer() != null && !isTickThread();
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
        if (isCurrentThreadAsync()) {
            Event event = eventSupplier.get();
            if (event != null) {
                Bukkit.getPluginManager().callEvent(event);
            }
            return;
        }
        if (plugin != null && plugin.isEnabled()) {
            Bukkit.getAsyncScheduler().runNow(plugin, _ -> {
                Event event = eventSupplier.get();
                if (event != null) {
                    Bukkit.getPluginManager().callEvent(event);
                }
            });
            return;
        }
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            Event event = eventSupplier.get();
            if (event != null) {
                Bukkit.getPluginManager().callEvent(event);
            }
        });
    }
}
