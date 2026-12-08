package com.aether.dialog;

import java.util.Map;
import java.util.Objects;

public record DialogSubmission(Map<String, Object> values) {
    public static final DialogSubmission EMPTY = new DialogSubmission(Map.of());

    public DialogSubmission {
        values = Map.copyOf(values);
    }

    public <T> T get(String key, Class<T> type) {
        return type.cast(values.get(WireKeyNormalizer.normalize(key)));
    }

    public <T> T require(String key, Class<T> type) {
        return Objects.requireNonNull(get(key, type), key);
    }

    public <R extends Record> R decode(DialogRecordCodec<R> codec) {
        return codec.decode(this);
    }
}
