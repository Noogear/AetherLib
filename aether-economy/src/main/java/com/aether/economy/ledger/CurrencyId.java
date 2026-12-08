package com.aether.economy.ledger;

import java.util.Objects;

public record CurrencyId(int ordinal, String key) {
    public CurrencyId {
        Objects.requireNonNull(key, "key");
        if (ordinal < 0 || !isValidKey(key)) {
            throw new IllegalArgumentException("Invalid currency: " + key);
        }
    }

    private static boolean isValidKey(String key) {
        int len = key.length();
        if (len == 0) return false;
        char first = key.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= '0' && first <= '9'))) return false;
        for (int i = 1; i < len; i++) {
            char c = key.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-')) return false;
        }
        return true;
    }
}
