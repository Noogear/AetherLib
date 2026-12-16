package com.aether.hook.placeholder;

import com.aether.hook.DeferredPluginHook;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.text.AetherText;
import com.aether.text.placeholder.registry.AetherPlaceholderHub;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderPolicy;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

public final class AetherPlaceholders implements AutoCloseable, Listener {
    private final Plugin host;
    private final AetherPlaceholderHub hub = AetherPlaceholderHub.createLocal();
    private final AutoCloseable papiHook;
    private final LockFreePapiEngine inbound = LockFreePapiEngine.instance();
    private final java.util.concurrent.atomic.AtomicBoolean exportSyncQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private Runnable syncExports = () -> {};
    private java.util.function.Predicate<String> exported = ignored -> false;
    private Runnable closeExports = () -> {};

    private AetherPlaceholders(Plugin host) {
        this.host = host;
        if (Bukkit.getServer() == null) {
            papiHook = () -> {};
            return;
        }
        AetherText.setExternalPlaceholderBackend(hub);
        host.getServer().getPluginManager().registerEvents(this, host);
        hub.setFallback(inbound);
        hub.onChange(this::requestExportSync);
        papiHook = DeferredPluginHook.whenEnabled(host, "PlaceholderAPI",
                () -> {
                    inbound.bindMirror(host);
                    PapiAutoExporter.install(this);
                },
                () -> {
                    removeExports();
                    inbound.unbindMirror();
                });
    }

    public static AetherPlaceholders runtime(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(AetherPlaceholders.class, AetherPlaceholders::new);
    }

    public static CompiledExpansion register(Plugin owner, String identifier, boolean exportToPapi) {
        var runtime = runtime(owner);
        var meta = owner.getPluginMeta();
        var expansion = runtime.hub.register(owner, identifier, owner.getName(), meta.getVersion(), exportToPapi);
        AetherServiceHub.forPlugin(owner).track(owner, () -> runtime.hub.unregisterOwner(owner));
        return expansion;
    }

    public static void setPolicy(Plugin owner, PlaceholderPolicy policy) {
        runtime(owner).hub.setPolicy(owner, policy);
    }

    public AetherPlaceholderHub hub() {
        return hub;
    }

    Plugin host() { return host; }

    synchronized void exports(Runnable sync, java.util.function.Predicate<String> status, Runnable close) {
        syncExports = sync;
        exported = status;
        closeExports = close;
        syncExports();
    }

    void requestExportSync() {
        if (Bukkit.isGlobalTickThread() || Bukkit.isPrimaryThread()) {
            syncExports();
        } else if (host.isEnabled() && exportSyncQueued.compareAndSet(false, true)) {
            try {
                host.getServer().getGlobalRegionScheduler().execute(host, () -> {
                    exportSyncQueued.set(false);
                    syncExports();
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
                exportSyncQueued.set(false);
            }
        }
    }

    private synchronized void syncExports() {
        try {
            syncExports.run();
        } catch (RuntimeException error) {
            host.getSLF4JLogger().warn("Could not synchronize Aether PlaceholderAPI exports", error);
        }
    }

    private synchronized void removeExports() {
        closeExports.run();
        syncExports = () -> {};
        exported = ignored -> false;
        closeExports = () -> {};
    }

    public synchronized boolean isExported(String identifier) {
        return exported.test(identifier);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        hub.invalidatePlayer(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        hub.invalidatePlayer(event.getPlayer().getUniqueId());
    }

    @Override
    public void close() throws Exception {
        HandlerList.unregisterAll(this);
        try {
            papiHook.close();
            removeExports();
        } finally {
            try {
                inbound.unbindMirror();
            } finally {
                hub.close();
            }
        }
    }
}
