package com.aether.hook.hud;

import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;

import java.util.List;

/**
 * Unified detector for third-party HUD / ActionBar overlay managers
 * (e.g. CustomNameplates, BetterHud) so Aether HUD arbitrators coordinate cleanly.
 */
public final class ExternalHudDetector {

    private static final List<String> KNOWN_PROVIDERS = List.of("CustomNameplates", "BetterHud");

    private ExternalHudDetector() {
    }

    public static boolean isExternalHudPresent() {
        if (Bukkit.getServer() == null) {
            return false;
        }
        PluginManager pm = Bukkit.getPluginManager();
        for (String name : KNOWN_PROVIDERS) {
            if (pm.getPlugin(name) != null) {
                return true;
            }
        }
        return false;
    }
}
