package com.aether.economy.ledger;

import java.util.Objects;

public record CurrencyId(int ordinal, String key) {
    public CurrencyId {
        Objects.requireNonNull(key, "key");
        if (ordinal < 0 || !key.matches("[a-z0-9][a-z0-9_-]*")) {
            throw new IllegalArgumentException("Invalid currency: " + key);
        }
    }
}
