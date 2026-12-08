package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record MultiLegTransfer(UUID txId, TxChannel channel, String sourcePlugin, @Nullable UUID actorUuid,
                               List<LedgerLeg> legs, boolean coalesceAuditLog, @Nullable String note) {
    public MultiLegTransfer {
        Objects.requireNonNull(txId, "txId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(sourcePlugin, "sourcePlugin");
        Objects.requireNonNull(legs, "legs");
        if (sourcePlugin.isBlank()) throw new IllegalArgumentException("Empty source plugin");
        legs = List.copyOf(legs);
        if (legs.size() < 2) throw new IllegalArgumentException("A transfer requires at least two legs");
    }
}
