package com.aether.kernel;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;

/**
 * Standard Paper 26.3+ bootstrap base class for Aether plugins that register native Dialogs,
 * datapack-visible Brigadier commands, or bootstrap-time registries.
 */
@SuppressWarnings("UnstableApiUsage")
public abstract class AetherBootstrap implements PluginBootstrap {

    @Override
    public final void bootstrap(BootstrapContext context) {
        onBootstrap(context);
    }

    protected abstract void onBootstrap(BootstrapContext context);
}
