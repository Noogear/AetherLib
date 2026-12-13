package com.aether.runtime;

import java.util.Objects;

/**
 * Canonical type-safe attachment/context key shared across AetherLib modules
 * ({@code aether-runtime}, {@code aether-action}, {@code aether-text}, {@code aether-gui}).
 */
public record TypedKey<T>(String name, Class<T> type) {
    public TypedKey {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (name.isBlank()) {
            throw new IllegalArgumentException("TypedKey name must not be blank");
        }
    }

    public static <T> TypedKey<T> of(String name, Class<T> type) {
        return new TypedKey<>(name, type);
    }
}
