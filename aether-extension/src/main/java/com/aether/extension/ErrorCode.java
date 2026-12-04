package com.aether.extension;

import org.bukkit.NamespacedKey;

import java.util.Locale;
import java.util.Objects;

/**
 * Open, typed error code backed by {@link NamespacedKey} so core platforms and addons can share
 * structured failure diagnostics without magic string parsing.
 */
public record ErrorCode(NamespacedKey key) {

    public ErrorCode {
        Objects.requireNonNull(key, "key");
    }

    public static ErrorCode of(NamespacedKey key) {
        return new ErrorCode(key);
    }

    public static ErrorCode of(String namespace, String key) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(key, "key");
        return new ErrorCode(new NamespacedKey(
                namespace.trim().toLowerCase(Locale.ROOT),
                key.trim().toLowerCase(Locale.ROOT)
        ));
    }

    public String asString() {
        return key.asString();
    }

    @Override
    public String toString() {
        return key.asString();
    }
}
