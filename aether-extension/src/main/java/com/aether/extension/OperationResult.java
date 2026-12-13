package com.aether.extension;

import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Structured outcome for domain mutations carrying either a success value or a typed {@link ErrorCode},
 * optional rejecting source identifier (e.g. an addon ID for decision tracing), typed placeholder
 * parameters (supporting {@link Component}, {@link String}, and {@link Number}), and an optional
 * custom localized reason component.
 *
 * @param <T> result payload type
 */
public sealed interface OperationResult<T> permits OperationResult.Ok, OperationResult.Fail {

    boolean success();
    @Nullable T value();
    @Nullable ErrorCode errorCode();
    @Nullable String deniedBySource();
    Map<String, Object> params();
    @Nullable Component customReason();

    record Ok<T>(@Nullable T value) implements OperationResult<T> {
        @Override public boolean success() { return true; }
        @Override public @Nullable ErrorCode errorCode() { return null; }
        @Override public @Nullable String deniedBySource() { return null; }
        @Override public Map<String, Object> params() { return Map.of(); }
        @Override public @Nullable Component customReason() { return null; }
    }

    record Fail<T>(
            ErrorCode errorCode,
            @Nullable String deniedBySource,
            Map<String, Object> params,
            @Nullable Component customReason
    ) implements OperationResult<T> {
        public Fail {
            Objects.requireNonNull(errorCode, "errorCode");
            if (params == null || params.isEmpty()) {
                params = Map.of();
            } else {
                Map<String, Object> copy = new LinkedHashMap<>(params.size());
                for (Map.Entry<String, ?> entry : params.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        copy.put(entry.getKey(), entry.getValue());
                    }
                }
                params = copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
            }
            if (deniedBySource != null && deniedBySource.isBlank()) {
                deniedBySource = null;
            }
        }

        @Override public boolean success() { return false; }
        @Override public @Nullable T value() { return null; }
    }

    static OperationResult<Void> ok() {
        return new Ok<>(null);
    }

    static <T> OperationResult<T> ok(@Nullable T value) {
        return new Ok<>(value);
    }

    static <T> OperationResult<T> fail(ErrorCode code) {
        return fail(code, null, Map.of(), null);
    }

    static <T> OperationResult<T> fail(ErrorCode code, Map<String, ?> params) {
        return fail(code, null, params, null);
    }

    static <T> OperationResult<T> fail(ErrorCode code, Object... keyValuePairs) {
        return fail(code, null, toParamMap(keyValuePairs), null);
    }

    @SuppressWarnings("unchecked")
    static <T> OperationResult<T> fail(
            ErrorCode code,
            @Nullable String deniedBySource,
            Map<String, ?> params,
            @Nullable Component customReason
    ) {
        Objects.requireNonNull(code, "code");
        return new Fail<>(code, deniedBySource, (Map<String, Object>) params, customReason);
    }

    static <T> OperationResult<T> cancelled(
            @Nullable String deniedBySource,
            ErrorCode code,
            @Nullable Component reason
    ) {
        return fail(code, deniedBySource, Map.of(), reason);
    }

    default boolean isFailure() {
        return !success();
    }

    /**
     * Derives a conventional message bundle key for {@link #errorCode()} (e.g.
     * {@code aethersky:island_full -> "error.island-full"}).
     */
    default @Nullable String errorMessageKey() {
        ErrorCode code = errorCode();
        if (code == null) {
            return null;
        }
        String keyPart = code.key().getKey().toLowerCase(Locale.ROOT).replace('_', '-');
        return "error." + keyPart;
    }

    default @Nullable String paramString(String key) {
        Object val = params().get(key);
        return val != null ? String.valueOf(val) : null;
    }

    default <R> OperationResult<R> map(Function<T, R> mapper) {
        Objects.requireNonNull(mapper, "mapper");
        return switch (this) {
            case Ok<T> ok -> new Ok<>(mapper.apply(ok.value()));
            case Fail<T> f -> new Fail<>(f.errorCode(), f.deniedBySource(), f.params(), f.customReason());
        };
    }

    private static Map<String, Object> toParamMap(Object... kv) {
        if (kv == null || kv.length == 0) {
            return Map.of();
        }
        if ((kv.length & 1) != 0) {
            throw new IllegalArgumentException("Expected even number of key/value pairs, got " + kv.length);
        }
        Map<String, Object> map = new LinkedHashMap<>(kv.length / 2);
        for (int i = 0; i < kv.length; i += 2) {
            String k = Objects.requireNonNull(kv[i], "param key").toString();
            Object v = kv[i + 1];
            if (v != null) {
                map.put(k, v);
            }
        }
        return map;
    }
}
