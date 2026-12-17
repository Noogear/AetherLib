package com.aether.plugin;

import com.aether.kernel.AetherPlugin;
import com.aether.plugin.component.AdminCommandsComponent;
import com.aether.plugin.component.CoreTextAndConfigComponent;
import com.aether.plugin.component.ProtectionAndSandboxComponent;
import com.aether.plugin.component.SpatialAndPacketComponent;
import com.aether.plugin.component.StudioDevBridgeComponent;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.hub.AetherServices;

import java.util.List;

/**
 * Shared AetherLib host plugin, dogfooding {@link AetherPlugin#components()} and
 * {@link com.aether.kernel.ComponentContainer} with zero mutable state bags.
 */
public final class AetherLibPlugin extends AetherPlugin {

    @Override
    protected void onBeforeContainerStart() {
        getServer().getPluginManager().registerEvents(new AetherServices(), this);
        AetherServiceHub hub = AetherServiceHub.install(this, container());
        container().register(AetherServiceHub.class, hub);
    }

    @Override
    protected List<Object> components() {
        return List.of(
                new CoreTextAndConfigComponent(this),
                new SpatialAndPacketComponent(this),
                new ProtectionAndSandboxComponent(this),
                new StudioDevBridgeComponent(this),
                new AdminCommandsComponent(this)
        );
    }
}
