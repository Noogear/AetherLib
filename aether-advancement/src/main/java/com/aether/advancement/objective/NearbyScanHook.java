package com.aether.advancement.objective;

import org.bukkit.entity.Player;

import java.util.Map;

@FunctionalInterface
public interface NearbyScanHook {
    boolean scan(Player player, Map<String, Object> params);
}
