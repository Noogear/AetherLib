package com.aether.economy.ledger;

import java.util.Objects;

public record CurrencySpec(CurrencyId id, String displayName, String symbol, int scale,
                           long defaultBalanceMinor, long maxBalanceMinor, boolean vaultPrimary,
                           boolean payable, int payTaxPpm, boolean islandBankAllowed, String expireCron) {
    public CurrencySpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(symbol, "symbol");
        if ((scale != 0 && scale != 2 && scale != 4) || maxBalanceMinor <= 0
                || defaultBalanceMinor < 0 || defaultBalanceMinor > maxBalanceMinor
                || payTaxPpm < 0 || payTaxPpm > 1_000_000) {
            throw new IllegalArgumentException("Invalid currency settings: " + id.key());
        }
    }
}
