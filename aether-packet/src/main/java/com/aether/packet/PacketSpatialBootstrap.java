package com.aether.packet;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

public final class PacketSpatialBootstrap implements Listener, AutoCloseable {
    private final Plugin host;
    private final AetherServiceHub hub;

    public static void install(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        hub.engine(PacketSpatialBootstrap.class, host -> new PacketSpatialBootstrap(hub, host));
    }

    private PacketSpatialBootstrap(AetherServiceHub hub, Plugin host) {
        this.hub = hub;
        this.host = host;
        host.getServer().getPluginManager().registerEvents(this, host);
        if (host.getServer().getPluginManager().isPluginEnabled("packetevents")) AetherNettyIngress.sharedOrLocal(host).attach();
    }

    @EventHandler
    public void onEnable(PluginEnableEvent event) {
        if ("packetevents".equalsIgnoreCase(event.getPlugin().getName())) AetherNettyIngress.sharedOrLocal(host).attach();
    }

    @EventHandler
    public void onDisable(PluginDisableEvent event) {
        if ("packetevents".equalsIgnoreCase(event.getPlugin().getName())) {
            var ingress = hub.findEngine(AetherNettyIngress.class);
            if (ingress != null) ingress.detach();
        }
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
    }
}
