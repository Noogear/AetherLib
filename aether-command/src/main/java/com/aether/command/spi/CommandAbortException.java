package com.aether.command.spi;

import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Unchecked control-flow exception thrown from {@link com.aether.command.pipeline.ContextResolver}
 * or command handlers to abort execution cleanly and deliver a localized message to the sender.
 */
public final class CommandAbortException extends RuntimeException {

    private final @Nullable String messageKey;
    private final @Nullable Component component;
    private final TagResolver args;

    private CommandAbortException(@Nullable String messageKey, @Nullable Component component, TagResolver args) {
        super(messageKey != null ? messageKey : "command aborted", null, false, false);
        this.messageKey = messageKey;
        this.component = component;
        this.args = args != null ? args : TagResolver.empty();
    }

    public static CommandAbortException key(String messageKey, Object... keyValues) {
        return new CommandAbortException(Objects.requireNonNull(messageKey, "messageKey"), null, TagArgs.of(keyValues));
    }

    public static CommandAbortException key(String messageKey, TagResolver resolver) {
        return new CommandAbortException(Objects.requireNonNull(messageKey, "messageKey"), null, resolver);
    }

    public static CommandAbortException component(ComponentLike component) {
        return new CommandAbortException(null, Objects.requireNonNull(component, "component").asComponent(), TagResolver.empty());
    }

    public @Nullable String messageKey() {
        return messageKey;
    }

    public @Nullable Component component() {
        return component;
    }

    public TagResolver args() {
        return args;
    }
}
