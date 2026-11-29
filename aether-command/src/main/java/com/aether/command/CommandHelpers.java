package com.aether.command;

import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.PaperDiagnostics;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Reusable Paper Brigadier command helpers (player checks, prefix tab-completion, selector
 * resolution, permission predicates, and {@code aether-config} reload diagnostic reporting).
 */
public final class CommandHelpers {

    private CommandHelpers() {
    }

    public static Predicate<CommandSourceStack> permission(String permission) {
        return src -> src.getSender().hasPermission(permission);
    }

    public static Predicate<CommandSourceStack> permission(
            BiPredicate<CommandSender, String> checker,
            String permission
    ) {
        return src -> checker.test(src.getSender(), permission);
    }

    public static @Nullable Player requirePlayer(
            CommandContext<CommandSourceStack> ctx,
            @Nullable Consumer<CommandSender> onNonPlayer
    ) {
        CommandSender sender = ctx.getSource().getSender();
        if (sender instanceof Player player) {
            return player;
        }
        if (onNonPlayer != null) {
            onNonPlayer.accept(sender);
        }
        return null;
    }

    public static @Nullable Player resolveSinglePlayer(
            CommandContext<CommandSourceStack> ctx,
            String argumentName
    ) throws CommandSyntaxException {
        PlayerSelectorArgumentResolver resolver = ctx.getArgument(argumentName, PlayerSelectorArgumentResolver.class);
        List<Player> resolved = resolver.resolve(ctx.getSource());
        return resolved.isEmpty() ? null : resolved.getFirst();
    }

    public static List<Player> resolvePlayers(
            CommandContext<CommandSourceStack> ctx,
            String argumentName
    ) throws CommandSyntaxException {
        PlayerSelectorArgumentResolver resolver = ctx.getArgument(argumentName, PlayerSelectorArgumentResolver.class);
        return resolver.resolve(ctx.getSource());
    }

    public static CompletableFuture<Suggestions> suggestMatching(
            Iterable<String> candidates,
            SuggestionsBuilder builder
    ) {
        String remaining = builder.getRemainingLowerCase();
        for (String candidate : candidates) {
            if (candidate != null && candidate.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(candidate);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> suggestOnlinePlayers(SuggestionsBuilder builder) {
        if (Bukkit.getServer() == null) {
            return builder.buildFuture();
        }
        String remaining = builder.getRemainingLowerCase();
        for (Player player : Bukkit.getOnlinePlayers()) {
            String name = player.getName();
            if (name.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> suggestEnum(
            Enum<?>[] values,
            SuggestionsBuilder builder
    ) {
        String remaining = builder.getRemainingLowerCase();
        for (Enum<?> value : values) {
            String lower = value.name().toLowerCase(Locale.ROOT);
            if (lower.startsWith(remaining)) {
                builder.suggest(lower);
            }
        }
        return builder.buildFuture();
    }

    public static void reportDiagnostics(
            CommandSender sender,
            @Nullable ConfigDiagnostics diagnostics,
            Collection<String> extraContext
    ) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return;
        }
        PaperDiagnostics.send(diagnostics, sender);
    }
}
