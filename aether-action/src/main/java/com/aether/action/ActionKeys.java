package com.aether.action;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Objects;

public final class ActionKeys {
    public static final String CORE_NAMESPACE = "aether";

    private ActionKeys() {}

    public static NamespacedKey aether(String key) {
        return of(CORE_NAMESPACE, key);
    }

    public static NamespacedKey of(Plugin owner, String key) {
        Objects.requireNonNull(owner, "owner");
        return of(owner.getName(), key);
    }

    public static NamespacedKey of(String namespace, String key) {
        String ns = normalizeNamespace(namespace);
        String k = normalizeKey(key);
        return new NamespacedKey(ns, k);
    }

    public static NamespacedKey parse(String raw) {
        Objects.requireNonNull(raw, "raw");
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || colon >= trimmed.length() - 1) {
            throw new IllegalArgumentException("Expected namespace:key format: " + raw);
        }
        return of(trimmed.substring(0, colon), trimmed.substring(colon + 1));
    }

    public static String normalizeNamespace(String raw) {
        Objects.requireNonNull(raw, "namespace");
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) throw new IllegalArgumentException("Namespace must not be blank");
        var sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }

    public static String normalizeKey(String raw) {
        Objects.requireNonNull(raw, "key");
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) throw new IllegalArgumentException("Key must not be blank");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-' || c == '/')) {
                throw new IllegalArgumentException("Invalid key character in '" + raw + "'");
            }
        }
        return s;
    }
}
