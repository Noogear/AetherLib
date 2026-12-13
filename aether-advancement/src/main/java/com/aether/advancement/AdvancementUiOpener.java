package com.aether.advancement;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

public interface AdvancementUiOpener {
    static @Nullable AdvancementUiOpener find(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).findEngine(AdvancementUiOpener.class);
    }

    void open(Player player);
    void openForOwner(Player player, String ownerId);
}
