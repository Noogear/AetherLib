package com.aether.runtime;

import org.jetbrains.annotations.Nullable;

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

    /** Safely casts {@code value} to {@link #type()} or returns {@code null} if absent/incompatible. */
    public @Nullable T cast(@Nullable Object value) {
        return type.isInstance(value) ? type.cast(value) : null;
    }
}
