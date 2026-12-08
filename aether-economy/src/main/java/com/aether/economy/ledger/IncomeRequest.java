package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/** Income request routed across optional island treasury, tenant rent, and player wallet. */
public record IncomeRequest(
        UUID txId,
        TxChannel channel,
        String sourcePlugin,
        CurrencyId currency,
        UUID ownerId,
        @Nullable UUID actorId,
        @Nullable UUID explicitIslandId,
        @Nullable AnchorLocation anchor,
        long amountMinor,
        AccountId source,
        boolean coalesceAuditLog,
        @Nullable String note
) {
    public IncomeRequest {
        Objects.requireNonNull(txId, "txId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(sourcePlugin, "sourcePlugin");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(source, "source");
        if (sourcePlugin.isBlank()) throw new IllegalArgumentException("Empty source plugin");
        if (amountMinor <= 0L) throw new IllegalArgumentException("Amount must be positive: " + amountMinor);
    }
}
