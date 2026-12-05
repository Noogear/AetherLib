package com.aether.command.argument;

import com.aether.text.AetherText;
import com.mojang.brigadier.Message;
import com.mojang.brigadier.suggestion.Suggestion;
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
 * {@link MessageComponentSerializer} and ranked word matching.
 */
public final class Suggest {

    public static final class Item {
        private final String value;
        private final String lowerValue;
        private final String[] segments;
        private final char[] separators;
        private final String acronym;
        private final @Nullable Component tooltip;
        private volatile @Nullable Message cachedMessage;

        public Item(String value, @Nullable Component tooltip) {
            this.value = Objects.requireNonNull(value, "value");
            this.lowerValue = value.toLowerCase(Locale.ROOT);
            this.tooltip = tooltip;

            List<String> segs = new ArrayList<>(4);
            StringBuilder sepBuf = new StringBuilder(3);
            StringBuilder acrBuf = new StringBuilder(4);
            int len = lowerValue.length();
            int start = 0;
            while (start <= len) {
                int end = segmentEnd(lowerValue, start);
                segs.add(lowerValue.substring(start, end));
                if (end > start) {
                    acrBuf.append(lowerValue.charAt(start));
                }
                if (end >= len) {
                    break;
                }
                sepBuf.append(lowerValue.charAt(end));
                start = end + 1;
            }
            this.segments = segs.toArray(String[]::new);
            this.separators = sepBuf.toString().toCharArray();
            this.acronym = acrBuf.toString();
        }

        public String value() { return value; }
        public String lowerValue() { return lowerValue; }
        public String[] segments() { return segments.clone(); }
        public String acronym() { return acronym; }
        public @Nullable Component tooltip() { return tooltip; }

        int score(String lowerInput) {
            if (lowerInput.isEmpty() || lowerValue.startsWith(lowerInput)) {
                return 400;
            }
            int inputEnd = segmentEnd(lowerInput, 0);
            if (inputEnd < lowerInput.length()) {
                int segIdx = 0;
                int inputStart = 0;
                while (segIdx < segments.length) {
                    String seg = segments[segIdx];
                    int partLen = inputEnd - inputStart;
                    if (partLen > seg.length() || !seg.regionMatches(0, lowerInput, inputStart, partLen)) {
                        break;
                    }
                    if (inputEnd == lowerInput.length()) {
                        return 300;
                    }
                    if (segIdx >= separators.length || lowerInput.charAt(inputEnd) != separators[segIdx]) {
                        break;
                    }
                    segIdx++;
                    inputStart = inputEnd + 1;
                    inputEnd = segmentEnd(lowerInput, inputStart);
                }
            } else if (acronym.startsWith(lowerInput)) {
                return 200;
            }
            return lowerValue.contains(lowerInput) ? 100 : 0;
        }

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

    /**
     * Immutable pre-segmented suggestion index for zero-allocation tab-completion hot paths.
     */
    public static final class SuggestionIndex {
        private final List<Item> items;

        private SuggestionIndex(List<Item> items) {
            this.items = items;
        }

        public static SuggestionIndex ofItems(Iterable<Item> items) {
            List<Item> list = new ArrayList<>();
            for (Item item : items) {
                if (item != null) list.add(item);
            }
            return new SuggestionIndex(List.copyOf(list));
        }

        public static SuggestionIndex ofStrings(Iterable<String> values) {
            List<Item> list = new ArrayList<>();
            for (String value : values) {
                if (value != null) list.add(new Item(value, null));
            }
            return new SuggestionIndex(List.copyOf(list));
        }

        public List<Item> items() {
            return items;
        }

        public CompletableFuture<Suggestions> match(SuggestionsBuilder builder) {
            return Suggest.match(items, builder);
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

    private record ScoredItem(Item item, int score) {}
    private record ScoredString(String value, int score) {}

    public static CompletableFuture<Suggestions> match(Iterable<Item> items, SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        if (remaining.isEmpty()) {
            for (Item item : items) {
                if (item != null) {
                    addSuggestion(builder, item);
                }
            }
            return builder.buildFuture();
        }
        List<ScoredItem> matched = new ArrayList<>();
        for (Item item : items) {
            if (item == null) continue;
            int sc = item.score(remaining);
            if (sc > 0) {
                matched.add(new ScoredItem(item, sc));
            }
        }
        if (matched.isEmpty()) {
            return builder.buildFuture();
        }
        matched.sort((a, b) -> {
            int cmp = Integer.compare(b.score(), a.score());
            return cmp != 0 ? cmp : a.item().lowerValue().compareTo(b.item().lowerValue());
        });
        com.mojang.brigadier.context.StringRange range =
                com.mojang.brigadier.context.StringRange.between(builder.getStart(), builder.getInput().length());
        List<Suggestion> suggestions = new ArrayList<>(matched.size());
        for (ScoredItem entry : matched) {
            Item item = entry.item();
            Message msg = item.message();
            suggestions.add(msg != null ? new Suggestion(range, item.value(), msg) : new Suggestion(range, item.value()));
        }
        return CompletableFuture.completedFuture(new Suggestions(range, suggestions));
    }

    public static CompletableFuture<Suggestions> matchStrings(Iterable<String> candidates, SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        if (remaining.isEmpty()) {
            for (String candidate : candidates) {
                if (candidate != null) {
                    builder.suggest(candidate);
                }
            }
            return builder.buildFuture();
        }
        List<ScoredString> matched = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate == null) continue;
            int sc = score(remaining, candidate.toLowerCase(Locale.ROOT));
            if (sc > 0) {
                matched.add(new ScoredString(candidate, sc));
            }
        }
        if (matched.isEmpty()) {
            return builder.buildFuture();
        }
        matched.sort((a, b) -> {
            int cmp = Integer.compare(b.score(), a.score());
            return cmp != 0 ? cmp : a.value().compareToIgnoreCase(b.value());
        });
        com.mojang.brigadier.context.StringRange range =
                com.mojang.brigadier.context.StringRange.between(builder.getStart(), builder.getInput().length());
        List<Suggestion> suggestions = new ArrayList<>(matched.size());
        for (ScoredString entry : matched) {
            suggestions.add(new Suggestion(range, entry.value()));
        }
        return CompletableFuture.completedFuture(new Suggestions(range, suggestions));
    }

    static int score(String input, String candidate) {
        if (candidate.startsWith(input)) return 400;
        int inputEnd = segmentEnd(input, 0);
        if (inputEnd < input.length()) {
            int inputStart = 0;
            int candidateStart = 0;
            while (true) {
                int candidateEnd = segmentEnd(candidate, candidateStart);
                int length = inputEnd - inputStart;
                if (length > candidateEnd - candidateStart
                        || !candidate.regionMatches(candidateStart, input, inputStart, length)) break;
                if (inputEnd == input.length()) return 300;
                if (candidateEnd == candidate.length() || input.charAt(inputEnd) != candidate.charAt(candidateEnd)) break;
                inputStart = inputEnd + 1;
                candidateStart = candidateEnd + 1;
                inputEnd = segmentEnd(input, inputStart);
            }
        } else {
            int matched = 0;
            for (int start = 0; start < candidate.length(); start = segmentEnd(candidate, start) + 1) {
                if (candidate.charAt(start) != input.charAt(matched)) break;
                if (++matched == input.length()) return 200;
            }
        }
        return candidate.contains(input) ? 100 : 0;
    }

    private static int segmentEnd(String value, int start) {
        int index = start;
        for (; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch == ':' || ch == '_' || ch == '-') break;
        }
        return index;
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
