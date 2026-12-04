package com.aether.command.argument;

import com.aether.command.CommandContext;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Synchronous or asynchronous tab-completion provider producing rich {@link Suggest.Item}s.
 */
@FunctionalInterface
public interface SuggestionSource {

    CompletableFuture<List<Suggest.Item>> suggest(CommandContext ctx, String remaining);

    static SuggestionSource sync(Function<CommandContext, List<Suggest.Item>> supplier) {
        return (ctx, rem) -> CompletableFuture.completedFuture(supplier.apply(ctx));
    }

    static SuggestionSource strings(Function<CommandContext, Iterable<String>> supplier) {
        return (ctx, rem) -> {
            java.util.ArrayList<Suggest.Item> out = new java.util.ArrayList<>();
            for (String s : supplier.apply(ctx)) {
                if (s != null) {
                    out.add(Suggest.item(s));
                }
            }
            return CompletableFuture.completedFuture(out);
        };
    }

    static SuggestionSource staticStrings(String... values) {
        List<Suggest.Item> items = java.util.Arrays.stream(values).map(Suggest::item).toList();
        return (ctx, rem) -> CompletableFuture.completedFuture(items);
    }
}
