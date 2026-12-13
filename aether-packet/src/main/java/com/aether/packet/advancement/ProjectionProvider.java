package com.aether.packet.advancement;

import org.bukkit.entity.Player;

import java.util.List;

@FunctionalInterface
public interface ProjectionProvider {
    List<ProjectedTab> project(Player player);
}
