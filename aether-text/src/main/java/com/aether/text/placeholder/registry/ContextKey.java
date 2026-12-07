package com.aether.text.placeholder.registry;

import java.util.function.Function;

public record ContextKey<T>(Function<PlaceholderContext, T> resolver) {
}
