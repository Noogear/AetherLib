package com.aether.plugin.component;

import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.packet.AetherNettyIngress;
import com.aether.packet.advancement.LKeyProjectionHub;
import com.aether.packet.fx.FxBudget;
import com.aether.packet.hud.HudArbitrator;
import com.aether.packet.visual.PrivateVisualService;
import com.aether.plugin.AetherLibPlugin;
import com.aether.runtime.PlayerVisibility;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.sandbox.BlockHighlightBridge;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.trigger.TriggerService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.ServicePriority;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Manages shared spatial indexing, Netty packet ingress, FX budgets, HUD arbitration,
 * L-key advancement projections, private visual highlights, shared {@link TriggerService},
 * and plugin-disable scope teardown.
 */
public final class SpatialAndPacketComponent implements ComponentLifecycle.Enableable, Listener {

    private final AetherLibPlugin plugin;
    private PrivateVisualService privateVisuals;
    private TriggerService triggers;

    public SpatialAndPacketComponent(AetherLibPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable(ComponentContext ctx) {
        HudArbitrator.sharedOrLocal(plugin);
        FxBudget fxBudget = FxBudget.sharedOrLocal(plugin);
        ctx.scheduler().runAsyncTimer(_ -> fxBudget.refreshFromServerTps(), 5L, 5L, TimeUnit.SECONDS);

        LoadedChunkRegistry.sharedOrLocal(plugin);
        PlayerVisibility.sharedOrLocal(plugin);
        AetherNettyIngress.installBootstrap(plugin);
        AsyncSpatialEngine spatial = AsyncSpatialEngine.sharedOrLocal(plugin);
        ctx.register(AsyncSpatialEngine.class, spatial);

        AetherScheduler scheduler = ctx.register(AetherScheduler.class, new AetherScheduler(plugin));
        privateVisuals = ctx.track(new PrivateVisualService(plugin, scheduler, 64));
        ctx.register(PrivateVisualService.class, privateVisuals);
        ctx.exportToBukkit(BlockHighlightBridge.class, privateVisuals, ServicePriority.Normal);
        LKeyProjectionHub.sharedOrLocal(plugin);
        triggers = TriggerService.sharedOrLocal(plugin);
        ctx.register(TriggerService.class, triggers);

        AetherServiceHub runtime = ctx.get(AetherServiceHub.class);
        ctx.registerDiagnostics("runtime", () -> Map.of(
                "abi", runtime.abiVersion(),
                "activePlugins", runtime.activePlugins(),
                "activeEngines", runtime.activeEngines(),
                "spatialPump", spatial.pumpMode(),
                "spatialSubs", spatial.subscriptionCount()
        ));
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (privateVisuals != null) {
            privateVisuals.forgetPlayer(event.getPlayer().getUniqueId());
        }
        if (triggers != null) {
            triggers.bus().debugger().unwatch(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != plugin) {
            AetherServiceHub.closePluginScope(event.getPlugin());
        }
    }
}
