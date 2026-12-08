package com.aether.economy.ledger;

import java.util.Objects;

public record LedgerLeg(AccountId account, CurrencyId currency, long deltaMinor,
                        boolean checkBalance, long maxCapMinor) {
    public LedgerLeg {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(currency, "currency");
        if (deltaMinor == 0 || maxCapMinor < 0) throw new IllegalArgumentException("Invalid ledger leg");
    }
}
