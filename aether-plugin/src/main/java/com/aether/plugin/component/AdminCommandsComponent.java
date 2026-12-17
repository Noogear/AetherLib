package com.aether.plugin.component;

import com.aether.command.AetherCommands;
import com.aether.config.paper.MessageBundle;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.plugin.AetherLibAdminCommands;
import com.aether.plugin.AetherLibPlugin;
import com.aether.plugin.StudioDevBridge;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.studio.StudioDevBridgeRegistry;
import com.aether.trigger.TriggerService;

/**
 * Post-enable component wiring {@code /aetherlib} administrative commands directly from typed
 * container services.
 */
public final class AdminCommandsComponent implements ComponentLifecycle.PostEnableable {

    private final AetherLibPlugin plugin;

    public AdminCommandsComponent(AetherLibPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void postEnable(ComponentContext ctx) {
        AetherCommands commands = AetherLibAdminCommands.register(
                plugin,
                ctx.get(AetherServiceHub.class),
                ctx.get(MessageBundle.class),
                ctx.get(DiagnosticsRegistry.class),
                ctx.get(AetherPlaceholders.class),
                ctx.get(SkinService.class),
                ctx.get(AsyncSpatialEngine.class),
                ctx.get(TriggerService.class),
                ctx.get(StudioDevBridge.class),
                ctx.get(StudioDevBridgeRegistry.class)
        );
        ctx.onClose(() -> commands.unregisterOwner("aetherlib"));
    }
}
