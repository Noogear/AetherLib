package com.aether.hook.hud;

import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;

import java.util.ArrayList;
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

    public static List<String> detectedProviders() {
        if (Bukkit.getServer() == null) {
            return List.of();
        }
        PluginManager pm = Bukkit.getPluginManager();
        List<String> found = new ArrayList<>(2);
        for (String name : KNOWN_PROVIDERS) {
            if (pm.getPlugin(name) != null) {
                found.add(name);
            }
        }
        return List.copyOf(found);
    }
}
