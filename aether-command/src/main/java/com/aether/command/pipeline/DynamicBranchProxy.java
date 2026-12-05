package com.aether.command.pipeline;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.jetbrains.annotations.Nullable;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.function.Predicate;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Host-ClassLoader indirection proxy mounted inside Paper's Brigadier command tree.
 *
 * <p>On addon hot-unload ({@link #detach()}), clearing the {@link AtomicReference} immediately severs
 * all strong references to addon closures/services so addon classloaders can be garbage-collected
 * cleanly, while disabling tab visibility and execution immediately without restarting the server.
 * On hot-reload of a matching subcommand, {@link #swap(BranchTarget)} atomically replaces the target
 * in place with zero restart.
 */
public final class DynamicBranchProxy {

    public interface BranchTarget {
        String ownerId();
        boolean isAvailable(CommandSourceStack source);
        List<String> permissions();
        default boolean hideWithoutPerm() { return true; }
        boolean hasPermission(CommandSender sender, String permission);
        boolean hasSuggester(int argIndex);
        int execute(CommandContext<CommandSourceStack> ctx, int presentArgCount) throws CommandSyntaxException;
        CompletableFuture<Suggestions> suggest(
                int argIndex,
                CommandContext<CommandSourceStack> ctx,
                SuggestionsBuilder builder
        );
    }

    private final String slotId;
    private final String subPath;
    private final AtomicReference<@Nullable BranchTarget> targetRef;

    public DynamicBranchProxy(String slotId, String subPath, BranchTarget initialTarget) {
        this.slotId = slotId;
        this.subPath = subPath;
        this.targetRef = new AtomicReference<>(initialTarget);
    }

    public String slotId() {
        return slotId;
    }

    public String subPath() {
        return subPath;
    }

    public @Nullable BranchTarget target() {
        return targetRef.get();
    }

    public boolean isActive() {
        return targetRef.get() != null;
    }

    public void swap(BranchTarget newTarget) {
        targetRef.set(newTarget);
    }

    public boolean detach() {
        return targetRef.getAndSet(null) != null;
    }

    public boolean detachIfOwner(String ownerId) {
        while (true) {
            BranchTarget current = targetRef.get();
            if (current == null || !ownerId.equals(current.ownerId())) {
                return false;
            }
            if (targetRef.compareAndSet(current, null)) {
                return true;
            }
        }
    }

    public boolean testRequires(CommandSourceStack source) {
        BranchTarget target = targetRef.get();
        return target != null && target.isAvailable(source) && (!target.hideWithoutPerm() || allows(
                target.permissions(), permission -> target.hasPermission(source.getSender(), permission)));
    }

    public static boolean allows(List<String> permissions, Predicate<String> check) {
        if (permissions.isEmpty()) {
            return true;
        }
        for (String permission : permissions) {
            if (check.test(permission)) {
                return true;
            }
        }
        return false;
    }

    public int execute(CommandContext<CommandSourceStack> ctx, int presentArgCount) throws CommandSyntaxException {
        BranchTarget target = targetRef.get();
        return target != null ? target.execute(ctx, presentArgCount) : 0;
    }

    public @Nullable CompletableFuture<Suggestions> suggest(
            int argIndex,
            CommandContext<CommandSourceStack> ctx,
            SuggestionsBuilder builder
    ) {
        BranchTarget target = targetRef.get();
        if (target == null || !target.hasSuggester(argIndex) || !target.isAvailable(ctx.getSource())
                || !allows(target.permissions(), permission -> target.hasPermission(ctx.getSource().getSender(), permission))) {
            return null;
        }
        return target.suggest(argIndex, ctx, builder);
    }
}
