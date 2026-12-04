package com.aether.command.pipeline;

import com.aether.command.CommandContext;
import org.jetbrains.annotations.Nullable;

/**
 * Resolves an implicit domain object (such as {@code GameModeAddon}, {@code Island}, or a service
 * session) directly into command method parameters without occupying a user argument token.
 */
@FunctionalInterface
public interface ContextResolver<T> {
    @Nullable T resolve(CommandContext ctx);
}
