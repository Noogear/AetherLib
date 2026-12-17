package com.aether.plugin.component;

import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.plugin.AetherLibPlugin;
import com.aether.plugin.StudioDevBridge;
import com.aether.runtime.studio.StudioDevBridgeRegistry;

/**
 * Manages the optional localhost {@link StudioDevBridge} HTTP endpoint for AetherStudio
 * live hot-reload and draft UI preview.
 */
public final class StudioDevBridgeComponent implements ComponentLifecycle.Enableable {

    private final AetherLibPlugin plugin;

    public StudioDevBridgeComponent(AetherLibPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable(ComponentContext ctx) {
        StudioDevBridgeRegistry registry = StudioDevBridgeRegistry.sharedOrLocal(plugin);
        ctx.register(StudioDevBridgeRegistry.class, registry);

        int devPort = plugin.getConfig().getInt("dev-bridge.port", StudioDevBridge.DEFAULT_PORT);
        String devToken = plugin.getConfig().getString("dev-bridge.token", "");
        boolean devEnabled = plugin.getConfig().getBoolean("dev-bridge.enabled", false);

        StudioDevBridge bridge = ctx.track(new StudioDevBridge(plugin, registry, devPort, devToken));
        ctx.register(StudioDevBridge.class, bridge);

        if (devEnabled) {
            if (devToken == null || devToken.isBlank()) {
                plugin.getConfig().set("dev-bridge.token", bridge.token());
                plugin.saveConfig();
            }
            try {
                bridge.start();
                plugin.getSLF4JLogger().info("StudioDevBridge listening on http://127.0.0.1:{}", bridge.boundPort());
            } catch (Exception ex) {
                plugin.getSLF4JLogger().warn("Failed to start StudioDevBridge on 127.0.0.1:{}: {}", devPort, ex.getMessage());
            }
        }
    }
}
