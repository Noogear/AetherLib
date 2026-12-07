package com.aether.plugin;

import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.packet.PacketSpatialBootstrap;
import com.aether.packet.ChunkSpatialVisibilityIndex;
import com.aether.packet.VisibilityMode;
import com.aether.packet.AetherNettyIngress;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.text.AetherText;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class AetherLibPlugin extends JavaPlugin implements Listener {
    private AetherServiceHub runtime;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        runtime = AetherServiceHub.install(this);
        AetherText.setPlugin(this);
        var placeholders = AetherPlaceholders.runtime(this);
        LoadedChunkRegistry.sharedOrLocal(this);
        CustomContentReloadBridge.attach(this);
        var skins = SkinService.sharedOrLocal(this);
        PacketSpatialBootstrap.install(this);
        var spatial = AsyncSpatialEngine.sharedOrLocal(this);
        getServer().getPluginManager().registerEvents(this, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> event.registrar().register(
                Commands.literal("aetherlib")
                        .requires(source -> source.getSender().hasPermission("aetherlib.admin"))
                        .then(Commands.literal("status")
                                .executes(context -> {
                                    var sender = context.getSource().getSender();
                                    sender.sendMessage("AetherLib ABI " + runtime.abiVersion());
                                    sender.sendMessage("插件 " + runtime.activePlugins());
                                    sender.sendMessage("引擎 " + runtime.activeEngines());
                                    sender.sendMessage("pump=" + spatial.pumpMode() + " playerEntityTasks=" + spatial.playerTaskCount()
                                            + " highFreqChannels=" + spatial.highFreqCount() + " subscriptions=" + spatial.subscriptionCount());
                                    if (getServer().getPluginManager().isPluginEnabled("packetevents")) {
                                        sender.sendMessage("CHUNK_ONLY=" + ChunkSpatialVisibilityIndex.nodeCount(VisibilityMode.CHUNK_ONLY)
                                                + " NEAR_RADIUS=" + ChunkSpatialVisibilityIndex.nodeCount(VisibilityMode.NEAR_RADIUS));
                                        var router = runtime.findEngine(AetherNettyIngress.class);
                                        sender.sendMessage("PacketEvents 交互路由监听 " + (router == null ? 0 : router.listenerCount())
                                                + "，虚拟实体 " + (router == null ? 0 : router.routeCount()) + " skipRate=" + (router == null ? 0 : router.skipRate()));
                                    }
                                    return 1;
                                }))
                        .then(Commands.literal("world").executes(context -> {
                            var diagnostics = new com.aether.world.backend.PaperReflectiveBridge(true).diagnostics();
                            var sender = context.getSource().getSender();
                            sender.sendMessage("世界引擎 " + diagnostics.backendId());
                            diagnostics.capabilities().forEach((feature, status) -> sender.sendMessage(feature + " " + status));
                            return 1;
                        }))
                        .then(Commands.literal("engines").executes(context -> {
                            var sender = context.getSource().getSender();
                            sender.sendMessage("引擎 " + runtime.activeEngines());
                            var loops = runtime.findEngine(ShardedEventLoopGroup.class);
                            if (loops != null) {
                                loops.shardStats().forEach(shard -> sender.sendMessage(shard.toString()));
                            }
                            return 1;
                        }))
                        .then(Commands.literal("plugins").executes(context -> {
                            context.getSource().getSender().sendMessage("插件 " + runtime.activePlugins());
                            return 1;
                        }))
                        .then(Commands.literal("placeholders").executes(context -> {
                            var sender = context.getSource().getSender();
                            var expansions = placeholders.hub().expansions();
                            sender.sendMessage("占位符扩展 " + expansions.size());
                            for (var expansion : expansions) {
                                var stats = expansion.stats();
                                long requests = stats.hits() + stats.misses();
                                long hitPercent = requests == 0 ? 0 : Math.round(100.0 * stats.hits() / requests);
                                sender.sendMessage(stats.identifier() + " exact=" + stats.exact() + " patterns=" + stats.patterns()
                                        + " papi=" + placeholders.isExported(stats.identifier())
                                        + " hit=" + hitPercent + "% epochs=" + stats.epochBuckets());
                            }
                            return 1;
                        }))
                        .then(Commands.literal("gc-caches").executes(context -> {
                            skins.clearCache();
                            CompiledPlaceholderTemplate.clearTemplateCache();
                            placeholders.hub().clearCaches();
                            com.aether.protection.ProtectionService.clearSharedCache(runtime);
                            context.getSource().getSender().sendMessage("已清理皮肤、保护判定和占位符缓存");
                            return 1;
                        })).build()));
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != this) {
            AetherServiceHub.closePluginScope(event.getPlugin());
        }
    }

    @Override
    public void onDisable() {
        AetherText.setPlugin(null);
        if (runtime != null) {
            runtime.close();
            runtime = null;
        }
        AetherText.setExternalPlaceholderBackend(null);
        getServer().getServicesManager().unregisterAll(this);
    }
}
