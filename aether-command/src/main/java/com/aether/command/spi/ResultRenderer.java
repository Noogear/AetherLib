package com.aether.command.spi;

import com.aether.command.CommandContext;
import org.jetbrains.annotations.Nullable;

/**
 * Extensible handler for custom command return types (e.g. {@code OperationResult<?>}).
 */
@FunctionalInterface
public interface ResultRenderer {
    /**
     * @return {@code Integer} Brigadier result code if handled, or {@code null} to fall through
     */
    @Nullable Integer render(CommandContext ctx, Object returnValue);
}
