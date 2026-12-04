package com.aether.command;

import com.aether.command.pipeline.ContextResolver;
import com.aether.command.spi.CommandAbortException;
import com.aether.command.spi.CommandMessages;
import com.aether.text.AetherText;
import com.aether.text.TagArgs;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Lightweight per-invocation command execution context exposing the sender, resolved typed
 * arguments, implicit context objects (e.g. {@code GameModeAddon}, {@code Island}), and concise
 * localized reply helpers.
 */
public final class CommandContext {

    private final CommandSourceStack rawSource;
    private final com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigadierContext;
    private final String slotId;
    private final String rootLabel;
    private final CommandMessages messages;
    private final AetherCommands commands;
    private final String ownerId;
    private final Object[] argSlots;
    private final Map<String, Integer> nameToIndex;
    private final Map<Class<?>, Object> attachedValues;
    private final Map<Class<?>, ContextResolver<?>> contextResolvers;

    public CommandContext(
            CommandSourceStack rawSource,
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigadierContext,
            String slotId,
            String rootLabel,
            CommandMessages messages,
            AetherCommands commands,
            String ownerId,
            Object[] argSlots,
            Map<String, Integer> nameToIndex,
            Map<Class<?>, Object> attachedValues,
            Map<Class<?>, ContextResolver<?>> contextResolvers
    ) {
        this.rawSource = Objects.requireNonNull(rawSource, "rawSource");
        this.brigadierContext = Objects.requireNonNull(brigadierContext, "brigadierContext");
        this.slotId = slotId != null ? slotId : rootLabel;
        this.rootLabel = rootLabel != null ? rootLabel : "";
        this.messages = Objects.requireNonNull(messages, "messages");
        this.commands = commands;
        this.ownerId = ownerId;
        this.argSlots = argSlots;
        this.nameToIndex = nameToIndex;
        this.attachedValues = attachedValues != null ? attachedValues : Map.of();
        this.contextResolvers = contextResolvers != null ? contextResolvers : Map.of();
    }

    public CommandSourceStack rawSource() {
        return rawSource;
    }

    public com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigadier() {
        return brigadierContext;
    }

    public CommandSender sender() {
        return rawSource.getSender();
    }

    public @Nullable Player player() {
        return rawSource.getSender() instanceof Player p ? p : null;
    }

    public Player requirePlayer() {
        Player p = player();
        if (p == null) {
            throw CommandAbortException.key(CommandMessages.KEY_PLAYER_ONLY);
        }
        return p;
    }

    public Locale locale() {
        return messages.resolveLocale(sender());
    }

    public String slotId() {
        return slotId;
    }

    public String rootLabel() {
        return rootLabel;
    }

    public String fullInput() {
        String raw = brigadierContext.getInput();
        return raw != null ? raw : rootLabel;
    }

    public CommandMessages messages() {
        return messages;
    }

    public <T> @Nullable T arg(String name) {
        Integer slot = nameToIndex.get(name);
        return slot != null ? argAt(slot) : null;
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T argAt(int slot) {
        return slot < argSlots.length ? (T) argSlots[slot] : null;
    }

    public boolean confirm(int timeoutSeconds, String messageKey, boolean preferDialog, Runnable action) {
        if (commands.promptConfirmation(this, ownerId, timeoutSeconds, preferDialog, messageKey, action)) {
            return false;
        }
        action.run();
        return true;
    }

    public <T> T arg(String name, T defaultValue) {
        T val = arg(name);
        return val != null ? val : defaultValue;
    }

    public <T> Optional<T> optionalArg(String name) {
        return Optional.ofNullable(arg(name));
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T context(Class<T> type) {
        if (type == CommandContext.class) return (T) this;
        if (type == CommandSourceStack.class) return (T) rawSource;
        if (type == CommandSender.class) return (T) sender();
        if (type == Player.class) return (T) player();
        if (type == Locale.class) return (T) locale();

        Object attached = attachedValues.get(type);
        if (attached != null && type.isInstance(attached)) {
            return (T) attached;
        }
        for (Object val : attachedValues.values()) {
            if (val != null && type.isInstance(val)) {
                return (T) val;
            }
        }
        ContextResolver<?> resolver = contextResolvers.get(type);
        if (resolver != null) {
            return (T) resolver.resolve(this);
        }
        return null;
    }

    public <T> T requireContext(Class<T> type) {
        if (type == Player.class) {
            @SuppressWarnings("unchecked")
            T p = (T) requirePlayer();
            return p;
        }
        T val = context(type);
        if (val == null) {
            throw new IllegalStateException("Missing required command context of type " + type.getName());
        }
        return val;
    }

    public void send(ComponentLike component) {
        if (component != null) {
            Component c = component.asComponent();
            if (!c.equals(Component.empty())) {
                sender().sendMessage(c);
            }
        }
    }

    public void sendKey(String key, Object... keyValues) {
        messages.send(sender(), key, TagArgs.of(keyValues));
    }

    public void sendKey(String key, TagResolver resolver) {
        messages.send(sender(), key, resolver != null ? resolver : TagResolver.empty());
    }

    public void sendRaw(String miniMessage, Object... keyValues) {
        send(AetherText.render(locale(), miniMessage, TagArgs.of(keyValues)));
    }

    public void reply(@Nullable Reply reply) {
        if (reply == null || reply.kind() == Reply.Kind.SILENT) {
            return;
        }
        switch (reply.kind()) {
            case KEY -> {
                if (reply.payload() != null) {
                    messages.send(sender(), reply.payload(), reply.args());
                }
            }
            case RAW -> {
                if (reply.payload() != null) {
                    send(AetherText.render(locale(), reply.payload(), reply.args()));
                }
            }
            case COMPONENT -> send(reply.component());
            case SILENT -> {}
        }
    }
}
