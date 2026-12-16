package com.aether.action.meta;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

public record ParamSpec(
        String key,
        ParamType type,
        boolean required,
        @Nullable Object defaultValue,
        @Nullable String refKind,
        List<String> options,
        @Nullable Double min,
        @Nullable Double max,
        @Nullable ParamType elementType
) {
    public ParamSpec {
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) throw new IllegalArgumentException("ParamSpec key must not be blank");
        Objects.requireNonNull(type, "type");
        options = options == null ? List.of() : List.copyOf(options);
    }

    public static ParamSpec of(String key, ParamType type, boolean required) {
        return new ParamSpec(key, type, required, null, null, List.of(), null, null, null);
    }

    public static ParamSpec of(String key, ParamType type, boolean required, @Nullable Object defaultValue) {
        return new ParamSpec(key, type, required, defaultValue, null, List.of(), null, null, null);
    }

    public static ParamSpec string(String key, boolean required) {
        return of(key, ParamType.STRING, required);
    }

    public static ParamSpec miniMessage(String key, boolean required) {
        return of(key, ParamType.MINIMESSAGE, required);
    }

    public static ParamSpec integer(String key, boolean required,
                                    @Nullable Integer defaultValue, @Nullable Double min, @Nullable Double max) {
        return new ParamSpec(key, ParamType.INT, required, defaultValue, null, List.of(), min, max, null);
    }

    public static ParamSpec decimal(String key, boolean required,
                                    @Nullable Double defaultValue, @Nullable Double min, @Nullable Double max) {
        return new ParamSpec(key, ParamType.DOUBLE, required, defaultValue, null, List.of(), min, max, null);
    }

    public static ParamSpec bool(String key, boolean defaultValue) {
        return new ParamSpec(key, ParamType.BOOLEAN, false, defaultValue, null, List.of(), null, null, null);
    }

    public static ParamSpec duration(String key, boolean required, @Nullable String defaultValue) {
        return of(key, ParamType.DURATION, required, defaultValue);
    }

    public static ParamSpec select(String key, boolean required, List<String> options, @Nullable String defaultValue) {
        return new ParamSpec(key, ParamType.SELECT, required, defaultValue, null, options, null, null, null);
    }

    public static ParamSpec ref(String key, boolean required, String refKind) {
        return new ParamSpec(key, ParamType.DYNAMIC_REF, required, null, refKind, List.of(), null, null, null);
    }

    public static ParamSpec list(String key, boolean required, ParamType elementType) {
        return new ParamSpec(key, ParamType.LIST, required, null, null, List.of(), null, null, elementType);
    }

    public static ParamSpec countMap(String key, boolean required, ParamType elementType) {
        return new ParamSpec(key, ParamType.COUNT_MAP, required, null, null, List.of(), null, null, elementType);
    }
}
