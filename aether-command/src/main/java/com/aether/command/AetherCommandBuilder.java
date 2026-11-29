package com.aether.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Ergonomic fluent wrapper over Paper Brigadier {@link LiteralArgumentBuilder} for concise
 * subcommand trees, permission guards, and player-only execution handlers.
 */
public final class AetherCommandBuilder {

    private final LiteralArgumentBuilder<CommandSourceStack> root;
    private @Nullable Consumer<CommandSender> nonPlayerHandler;

    private AetherCommandBuilder(String literal) {
        this.root = Commands.literal(Objects.requireNonNull(literal, "literal"));
    }

    public static AetherCommandBuilder literal(String literal) {
        return new AetherCommandBuilder(literal);
    }

    public AetherCommandBuilder onNonPlayer(Consumer<CommandSender> handler) {
        this.nonPlayerHandler = handler;
        return this;
    }

    public AetherCommandBuilder requires(Predicate<CommandSourceStack> predicate) {
        root.requires(predicate);
        return this;
    }

    public AetherCommandBuilder requiresPermission(String permission) {
        root.requires(CommandHelpers.permission(permission));
        return this;
    }

    public AetherCommandBuilder requiresPermission(BiPredicate<CommandSender, String> checker, String permission) {
        root.requires(CommandHelpers.permission(checker, permission));
        return this;
    }

    public AetherCommandBuilder executesSender(BiConsumer<CommandSender, CommandContext<CommandSourceStack>> action) {
        root.executes(ctx -> {
            action.accept(ctx.getSource().getSender(), ctx);
            return Command.SINGLE_SUCCESS;
        });
        return this;
    }

    public AetherCommandBuilder executesPlayer(BiConsumer<Player, CommandContext<CommandSourceStack>> action) {
        root.executes(ctx -> {
            Player player = CommandHelpers.requirePlayer(ctx, nonPlayerHandler);
            if (player != null) {
                action.accept(player, ctx);
            }
            return Command.SINGLE_SUCCESS;
        });
        return this;
    }

    public AetherCommandBuilder then(AetherCommandBuilder subcommand) {
        root.then(subcommand.raw());
        return this;
    }

    public AetherCommandBuilder then(ArgumentBuilder<CommandSourceStack, ?> argument) {
        root.then(argument);
        return this;
    }

    public LiteralArgumentBuilder<CommandSourceStack> raw() {
        return root;
    }

    public LiteralCommandNode<CommandSourceStack> build() {
        return root.build();
    }
}
