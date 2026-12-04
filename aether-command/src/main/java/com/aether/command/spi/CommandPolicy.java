package com.aether.command.spi;

import com.aether.command.CommandContext;
import com.aether.command.help.CommandMeta;
import org.jetbrains.annotations.Nullable;

/**
 * Server-owner governance policy SPI enabling live subcommand disabling, cooldown overrides,
 * and command execution auditing without restarting the server.
 */
public interface CommandPolicy {

    CommandPolicy ALLOW_ALL = new CommandPolicy() {};

    default boolean isSubcommandDisabled(String rootSlotOrName, String subPath) {
        return false;
    }

    default long overrideCooldownMillis(String commandKey, long defaultMillis) {
        return defaultMillis;
    }

    default void onAudit(CommandContext ctx, CommandMeta meta, boolean success, @Nullable Throwable error) {
    }
}
