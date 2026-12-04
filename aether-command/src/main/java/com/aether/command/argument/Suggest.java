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

    public static final class Item {
        private final String value;
        private final String lowerValue;
        private final @Nullable Component tooltip;
        private volatile @Nullable Message cachedMessage;

        public Item(String value, @Nullable Component tooltip) {
            this.value = Objects.requireNonNull(value, "value");
            this.lowerValue = value.toLowerCase(Locale.ROOT);
            this.tooltip = tooltip;
        }

        public String value() { return value; }
        public @Nullable Component tooltip() { return tooltip; }

        private @Nullable Message message() {
            if (tooltip == null || tooltip.equals(Component.empty())) {
                return null;
            }
            Message message = cachedMessage;
            if (message == null) {
                message = toBrigadierMessage(tooltip);
                cachedMessage = message;
            }
            return message;
        }
    }

    public static void prefix(SuggestionsBuilder builder, String value) {
        String remaining = builder.getRemainingLowerCase();
        if (value.regionMatches(true, 0, remaining, 0, remaining.length())) {
            builder.suggest(value);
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
            if (item == null) {
                continue;
            }
            String lower = item.lowerValue;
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
        for (Player player : Bukkit.getOnlinePlayers()) {
            prefix(builder, player.getName());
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
        Message message = item.message();
        if (message != null) {
            builder.suggest(item.value(), message);
        } else {
            builder.suggest(item.value());
        }
    }
}
