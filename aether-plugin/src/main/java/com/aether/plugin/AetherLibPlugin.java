package com.aether.plugin;

import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.kernel.AetherPlugin;
import com.aether.kernel.ModuleGraph;
import com.aether.packet.AetherNettyIngress;
import com.aether.packet.advancement.LKeyProjectionHub;
import com.aether.packet.hud.HudArbitrator;
import com.aether.runtime.PlayerIdentityCache;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.text.AetherText;
import com.aether.trigger.TriggerService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;

import java.util.Map;

/**
 * Shared AetherLib 2.0 host plugin, itself dogfooding {@link AetherPlugin} and {@link ModuleGraph}.
 */
public final class AetherLibPlugin extends AetherPlugin {
    private AetherServiceHub runtime;

    @Override
    protected void onBeforeKernelStart() {
        getServer().getPluginManager().registerEvents(new AetherServices(), this);
        runtime = AetherServiceHub.install(this);
    }

    @Override
    protected void installModules(ModuleGraph graph) {
        final AetherLibState state = new AetherLibState();
        graph.addModule("runtime-core", ctx -> {
            saveDefaultConfig();
            var configManager = ConfigManager.builder().format(YamlFormat.create()).build();
            state.messages = MessageBundle.loadDefault(configManager, getDataPath(), this::getResource,
                    getConfig().getString("locale", "zh_CN"), "lang/zh_CN.yml", "lang/en_US.yml");
            state.diagnostics = DiagnosticsRegistry.sharedOrLocal(this);
            PlayerIdentityCache.sharedOrLocal(this);
            HudArbitrator.sharedOrLocal(this);
            AetherText.setPlugin(this);
            state.placeholders = AetherPlaceholders.runtime(this);
            LoadedChunkRegistry.sharedOrLocal(this);
            CustomContentReloadBridge.attach(this);
            state.skins = SkinService.sharedOrLocal(this);
            AetherNettyIngress.installBootstrap(this);
            state.spatial = AsyncSpatialEngine.sharedOrLocal(this);
            state.triggers = TriggerService.sharedOrLocal(this);
            LKeyProjectionHub.sharedOrLocal(this);

            ctx.registerListener(new Listener() {
                @EventHandler
                public void onPlayerQuit(PlayerQuitEvent event) {
                    if (state.triggers != null) {
                        state.triggers.bus().debugger().unwatch(event.getPlayer().getUniqueId());
                    }
                }

                @EventHandler
                public void onPluginDisable(PluginDisableEvent event) {
                    if (event.getPlugin() != AetherLibPlugin.this) {
                        AetherServiceHub.closePluginScope(event.getPlugin());
                    }
                }
            });

            ctx.registerDiagnostics("runtime", () -> Map.of(
                    "abi", runtime.abiVersion(),
                    "activePlugins", runtime.activePlugins(),
                    "activeEngines", runtime.activeEngines(),
                    "spatialPump", state.spatial.pumpMode(),
                    "spatialSubs", state.spatial.subscriptionCount()
            ));

            ctx.scope().onClose(() -> {
                AetherText.setPlugin(null);
                state.triggers = null;
                if (runtime != null) {
                    runtime.close();
                    runtime = null;
                }
                AetherText.setExternalPlaceholderBackend(null);
                getServer().getServicesManager().unregisterAll(this);
            });
        });

        graph.addModule("admin-commands", ctx -> {
            var commands = AetherLibAdminCommands.register(
                    this, runtime, state.messages, state.diagnostics,
                    state.placeholders, state.skins, state.spatial, state.triggers
            );
            ctx.scope().onClose(() -> commands.unregisterOwner("aetherlib"));
        }, "runtime-core");
    }

    private static final class AetherLibState {
        MessageBundle messages;
        DiagnosticsRegistry diagnostics;
        AetherPlaceholders placeholders;
        SkinService skins;
        AsyncSpatialEngine spatial;
        TriggerService triggers;
    }
}
