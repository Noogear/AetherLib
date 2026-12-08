package com.aether.action;

import java.util.Objects;

/** Type-safe attachment key for passing domain objects through {@link EvalContext} without string serialization. */
public record TypedKey<T>(String name, Class<T> type) {
    public TypedKey {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        if (name.isBlank()) throw new IllegalArgumentException("TypedKey name must not be blank");
    }

    public static <T> TypedKey<T> of(String name, Class<T> type) {
        return new TypedKey<>(name, type);
    }
}
