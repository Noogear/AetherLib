package com.aether.plugin;

import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.dialog.canvas.CanvasModule;
import com.aether.hook.permission.UnifiedPermissionService;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.kernel.AetherPlugin;
import com.aether.kernel.ModuleGraph;
import com.aether.packet.AetherNettyIngress;
import com.aether.packet.advancement.LKeyProjectionHub;
import com.aether.packet.fx.FxBudget;
import com.aether.packet.hud.HudArbitrator;
import com.aether.packet.visual.PrivateVisualService;
import com.aether.protection.ProtectionService;
import com.aether.protection.RegionQuotaService;
import com.aether.protection.combat.CombatProtectionProbe;
import com.aether.protection.sandbox.TempBlockService;
import com.aether.runtime.PlayerIdentityCache;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.sandbox.BlockHighlightBridge;
import com.aether.runtime.sandbox.TempBlockBridge;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.studio.StudioDevBridgeRegistry;
import com.aether.text.AetherText;
import com.aether.trigger.TriggerService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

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
            FxBudget fxBudget = FxBudget.sharedOrLocal(this);
            ctx.scheduler().runAsyncTimer(_ -> fxBudget.refreshFromServerTps(), 5L, 5L, java.util.concurrent.TimeUnit.SECONDS);
            AetherText.setPlugin(this);
            state.placeholders = AetherPlaceholders.runtime(this);
            UnifiedPermissionService.shared(this);
            RegionQuotaService.shared(this);
            CanvasModule.shared(this);
            LoadedChunkRegistry.sharedOrLocal(this);
            CustomContentReloadBridge.attach(this);
            state.skins = SkinService.sharedOrLocal(this);
            AetherNettyIngress.installBootstrap(this);
            state.spatial = AsyncSpatialEngine.sharedOrLocal(this);
            state.scheduler = new AetherScheduler(this);
            var privateVisuals = new PrivateVisualService(this, state.scheduler, 64);
            state.privateVisuals = privateVisuals;
            state.highlightBridgeHandle = AetherServices.register(
                    this, BlockHighlightBridge.class, privateVisuals, ServicePriority.Normal);
            var protection = ProtectionService.sharedOrLocal(this, getSLF4JLogger(), "aetherlib.bypass.protection");
            var combatProtection = CombatProtectionProbe.sharedOrLocal(this, protection, "aetherlib.bypass.protection");
            var tempBlocks = new TempBlockService(state.scheduler, combatProtection,
                    getDataPath().resolve("data/temp-blocks-journal.json"));
            state.tempBlocks = tempBlocks;
            var tempListenerRegistered = new AtomicBoolean();
            Runnable ensureTempListener = () -> {
                if (tempListenerRegistered.compareAndSet(false, true)) {
                    getServer().getPluginManager().registerEvents(tempBlocks, this);
                }
            };
            tempBlocks.setOnActivate(ensureTempListener);
            if (tempBlocks.loadJournal() > 0) {
                ensureTempListener.run();
            }
            state.tempBlockBridgeHandle = AetherServices.register(
                    this, TempBlockBridge.class, tempBlocks, ServicePriority.Normal);
            state.triggers = TriggerService.sharedOrLocal(this);
            LKeyProjectionHub.sharedOrLocal(this);
            state.devBridgeRegistry = StudioDevBridgeRegistry.sharedOrLocal(this);
            int devPort = getConfig().getInt("dev-bridge.port", StudioDevBridge.DEFAULT_PORT);
            String devToken = getConfig().getString("dev-bridge.token", "");
            boolean devEnabled = getConfig().getBoolean("dev-bridge.enabled", false);
            state.devBridge = new StudioDevBridge(this, state.devBridgeRegistry, devPort, devToken);
            if (devEnabled) {
                if (devToken == null || devToken.isBlank()) {
                    getConfig().set("dev-bridge.token", state.devBridge.token());
                    saveConfig();
                }
                try {
                    state.devBridge.start();
                    getSLF4JLogger().info("StudioDevBridge listening on http://127.0.0.1:{}", state.devBridge.boundPort());
                } catch (Exception ex) {
                    getSLF4JLogger().warn("Failed to start StudioDevBridge on 127.0.0.1:{}: {}", devPort, ex.getMessage());
                }
            }

            ctx.registerListener(new Listener() {
                @EventHandler
                public void onPlayerQuit(PlayerQuitEvent event) {
                    var playerId = event.getPlayer().getUniqueId();
                    if (state.triggers != null) {
                        state.triggers.bus().debugger().unwatch(playerId);
                    }
                    if (state.privateVisuals != null) {
                        state.privateVisuals.forgetPlayer(playerId);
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
                closeQuietly(state.devBridge);
                state.devBridge = null;
                AetherText.setPlugin(null);
                state.triggers = null;
                closeQuietly(state.tempBlockBridgeHandle);
                closeQuietly(state.highlightBridgeHandle);
                if (state.tempBlocks != null) {
                    HandlerList.unregisterAll(state.tempBlocks);
                    state.tempBlocks.close();
                    state.tempBlocks = null;
                }
                if (state.privateVisuals != null) {
                    state.privateVisuals.close();
                    state.privateVisuals = null;
                }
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
                    state.placeholders, state.skins, state.spatial, state.triggers,
                    state.devBridge, state.devBridgeRegistry
            );
            ctx.scope().onClose(() -> commands.unregisterOwner("aetherlib"));
        }, "runtime-core");
    }

    private static void closeQuietly(@Nullable AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }

    private static final class AetherLibState {
        MessageBundle messages;
        DiagnosticsRegistry diagnostics;
        AetherPlaceholders placeholders;
        SkinService skins;
        AsyncSpatialEngine spatial;
        AetherScheduler scheduler;
        PrivateVisualService privateVisuals;
        AutoCloseable highlightBridgeHandle;
        TempBlockService tempBlocks;
        AutoCloseable tempBlockBridgeHandle;
        TriggerService triggers;
        StudioDevBridgeRegistry devBridgeRegistry;
        StudioDevBridge devBridge;
    }
}
