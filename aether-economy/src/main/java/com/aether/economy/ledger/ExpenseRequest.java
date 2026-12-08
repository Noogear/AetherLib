package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/** Expense request routed across player wallet and optional island treasury. */
public record ExpenseRequest(
        UUID txId,
        TxChannel channel,
        String sourcePlugin,
        CurrencyId currency,
        UUID ownerId,
        @Nullable UUID actorId,
        @Nullable UUID explicitIslandId,
        @Nullable AnchorLocation anchor,
        long amountMinor,
        FundingPolicy fundingPolicy,
        boolean enforceDailyBudget,
        AccountId destination,
        boolean coalesceAuditLog,
        @Nullable String note
) {
    public ExpenseRequest {
        Objects.requireNonNull(txId, "txId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(sourcePlugin, "sourcePlugin");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(fundingPolicy, "fundingPolicy");
        Objects.requireNonNull(destination, "destination");
        if (sourcePlugin.isBlank()) throw new IllegalArgumentException("Empty source plugin");
        if (amountMinor <= 0L) throw new IllegalArgumentException("Amount must be positive: " + amountMinor);
    }
}
