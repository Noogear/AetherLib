package com.aether.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Paper 1.21.4+ native Brigadier command registrar collecting command trees from plugin core
 * and optional addons, then binding them to {@link LifecycleEvents#COMMANDS}.
 */
public final class AetherCommandRegistrar {

    public record RegisteredCommand(
            LiteralCommandNode<CommandSourceStack> node,
            @Nullable String description,
            List<String> aliases
    ) {
        public RegisteredCommand {
            Objects.requireNonNull(node, "node");
            aliases = aliases != null ? List.copyOf(aliases) : List.of();
        }
    }

    private final List<RegisteredCommand> commands = new CopyOnWriteArrayList<>();

    public AetherCommandRegistrar register(LiteralArgumentBuilder<CommandSourceStack> command) {
        return register(command.build(), null, List.of());
    }

    public AetherCommandRegistrar register(
            LiteralArgumentBuilder<CommandSourceStack> command,
            @Nullable String description,
            String... aliases
    ) {
        return register(command.build(), description, aliases != null ? List.of(aliases) : List.of());
    }

    public AetherCommandRegistrar register(
            LiteralArgumentBuilder<CommandSourceStack> command,
            @Nullable String description,
            Collection<String> aliases
    ) {
        return register(command.build(), description, aliases);
    }

    public AetherCommandRegistrar register(
            LiteralCommandNode<CommandSourceStack> command,
            @Nullable String description,
            Collection<String> aliases
    ) {
        commands.add(new RegisteredCommand(command, description, aliases != null ? List.copyOf(aliases) : List.of()));
        return this;
    }

    public void attachToLifecycle(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            var registrar = event.registrar();
            for (RegisteredCommand cmd : commands) {
                registrar.register(cmd.node(), cmd.description(), cmd.aliases());
            }
        });
    }

    public List<RegisteredCommand> registered() {
        return List.copyOf(commands);
    }
}
