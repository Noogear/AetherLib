package com.aether.dialog;

import com.aether.config.paper.MessageBundle;
import com.aether.runtime.hub.AetherServiceHub;
import java.nio.file.Path;
import org.bukkit.plugin.Plugin;

public final class DialogModule {
    public static DeclarativeDialogHost host(Plugin plugin, Path path, MessageBundle messages) {
        return AetherServiceHub.forPlugin(plugin).track(plugin, new DeclarativeDialogHost(plugin, path, messages));
    }

    public static DeclarativeDialogHost host(Plugin plugin, Path path, MessageBundle messages,
                                             DialogPresentationPolicy policy, String namespace) {
        return AetherServiceHub.forPlugin(plugin).track(plugin,
                new DeclarativeDialogHost(plugin, path, messages, policy, namespace));
    }

    public static ConfigPhaseDialogSupport configPhase(Plugin plugin) {
        return AetherServiceHub.forPlugin(plugin).track(plugin, new ConfigPhaseDialogSupport(plugin));
    }

    private DialogModule() {}
}
