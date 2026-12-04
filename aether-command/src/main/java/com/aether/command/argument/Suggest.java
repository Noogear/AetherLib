package com.aether.command.argument;

import com.aether.text.AetherText;
import com.mojang.brigadier.Message;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.MessageComponentSerializer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * High-speed suggestion utilities supporting Paper Brigadier colored tooltips via
 * {@link MessageComponentSerializer} and prefix-first / substring-second fuzzy matching.
 */
public final class Suggest {

    public record Item(String value, @Nullable Component tooltip) {
        public Item {
            Objects.requireNonNull(value, "value");
        }
    }

    private Suggest() {
    }

    public static Item item(String value) {
        return new Item(value, null);
    }

    public static Item item(String value, @Nullable ComponentLike tooltip) {
        return new Item(value, tooltip != null ? tooltip.asComponent() : null);
    }

    public static Item mm(String value, @Nullable String tooltipMiniMessage) {
        return new Item(value, (tooltipMiniMessage != null && !tooltipMiniMessage.isEmpty())
                ? AetherText.render(tooltipMiniMessage) : null);
    }

    public static CompletableFuture<Suggestions> match(Iterable<Item> items, SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        List<Item> secondary = null;
        for (Item item : items) {
            if (item == null || item.value() == null) {
                continue;
            }
            String lower = item.value().toLowerCase(Locale.ROOT);
            if (rem.isEmpty() || lower.startsWith(rem)) {
                addSuggestion(builder, item);
            } else if (lower.contains(rem)) {
                if (secondary == null) {
                    secondary = new ArrayList<>(8);
                }
                secondary.add(item);
            }
        }
        if (secondary != null) {
            for (Item item : secondary) {
                addSuggestion(builder, item);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> matchStrings(Iterable<String> candidates, SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        List<String> secondary = null;
        for (String c : candidates) {
            if (c == null) {
                continue;
            }
            String lower = c.toLowerCase(Locale.ROOT);
            if (rem.isEmpty() || lower.startsWith(rem)) {
                builder.suggest(c);
            } else if (lower.contains(rem)) {
                if (secondary == null) {
                    secondary = new ArrayList<>(8);
                }
                secondary.add(c);
            }
        }
        if (secondary != null) {
            for (String c : secondary) {
                builder.suggest(c);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> onlinePlayers(SuggestionsBuilder builder) {
        if (Bukkit.getServer() == null) {
            return builder.buildFuture();
        }
        String rem = builder.getRemainingLowerCase();
        for (Player player : Bukkit.getOnlinePlayers()) {
            String name = player.getName();
            if (rem.isEmpty() || name.toLowerCase(Locale.ROOT).startsWith(rem)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    public static CompletableFuture<Suggestions> enumValues(Enum<?>[] values, SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        for (Enum<?> value : values) {
            String lower = value.name().toLowerCase(Locale.ROOT);
            if (rem.isEmpty() || lower.startsWith(rem)) {
                builder.suggest(lower);
            }
        }
        return builder.buildFuture();
    }

    public static Message toBrigadierMessage(Component component) {
        try {
            return MessageComponentSerializer.message().serialize(component);
        } catch (Throwable ignored) {
            String plain = com.aether.text.SafeMiniMessage.plainText(component);
            return () -> plain;
        }
    }

    private static void addSuggestion(SuggestionsBuilder builder, Item item) {
        if (item.tooltip() != null && !item.tooltip().equals(Component.empty())) {
            builder.suggest(item.value(), toBrigadierMessage(item.tooltip()));
        } else {
            builder.suggest(item.value());
        }
    }
}
