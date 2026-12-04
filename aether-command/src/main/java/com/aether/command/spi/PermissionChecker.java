package com.aether.command.spi;

import org.bukkit.command.CommandSender;

/**
 * Pluggable permission checker allowing plugins with high-speed cached permission backends
 * (e.g. LuckPerms event caches) to avoid redundant Bukkit permission lookups during Brigadier
 * command-tree filtering and execution.
 */
@FunctionalInterface
public interface PermissionChecker {

    PermissionChecker BUKKIT = CommandSender::hasPermission;

    boolean hasPermission(CommandSender sender, String permission);
}
