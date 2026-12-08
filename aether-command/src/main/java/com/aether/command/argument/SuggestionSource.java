package com.aether.command.argument;

import com.aether.command.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Synchronous or asynchronous tab-completion provider producing rich {@link Suggest.Item}s.
 */
@FunctionalInterface
public interface SuggestionSource {

    CompletableFuture<List<Suggest.Item>> suggest(CommandContext ctx, String remaining);

    default CompletableFuture<Suggestions> complete(CommandContext ctx, SuggestionsBuilder builder) {
        return suggest(ctx, builder.getRemainingLowerCase())
                .thenCompose(items -> Suggest.match(items != null ? items : List.of(), builder));
    }

    static SuggestionSource direct(BiConsumer<CommandContext, SuggestionsBuilder> writer) {
        return new SuggestionSource() {
            @Override
            public CompletableFuture<List<Suggest.Item>> suggest(CommandContext ctx, String remaining) {
                var builder = new SuggestionsBuilder(remaining, 0);
                writer.accept(ctx, builder);
                return CompletableFuture.completedFuture(builder.build().getList().stream()
                        .map(suggestion -> Suggest.item(suggestion.getText())).toList());
            }

            @Override
            public CompletableFuture<Suggestions> complete(CommandContext ctx, SuggestionsBuilder builder) {
                writer.accept(ctx, builder);
                return builder.buildFuture();
            }
        };
    }

    static SuggestionSource sync(Function<CommandContext, List<Suggest.Item>> supplier) {
        return (ctx, rem) -> CompletableFuture.completedFuture(supplier.apply(ctx));
    }

    static SuggestionSource strings(Function<CommandContext, Iterable<String>> supplier) {
        return new SuggestionSource() {
            @Override
            public CompletableFuture<List<Suggest.Item>> suggest(CommandContext ctx, String remaining) {
                java.util.ArrayList<Suggest.Item> out = new java.util.ArrayList<>();
                for (String s : supplier.apply(ctx)) {
                    if (s != null) out.add(Suggest.item(s));
                }
                return CompletableFuture.completedFuture(out);
            }

            @Override
            public CompletableFuture<Suggestions> complete(CommandContext ctx, SuggestionsBuilder builder) {
                Iterable<String> raw = supplier.apply(ctx);
                return raw != null ? Suggest.matchStrings(raw, builder) : builder.buildFuture();
            }
        };
    }

    static SuggestionSource staticStrings(String... values) {
        List<Suggest.Item> items = java.util.Arrays.stream(values).map(Suggest::item).toList();
        return fixed(items);
    }
    static SuggestionSource fixed(List<Suggest.Item> items) {
        var result = CompletableFuture.completedFuture(List.copyOf(items));
        return (ctx, rem) -> result;
    }
}
