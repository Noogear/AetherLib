package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/** Receipt for a routed income/expense transfer including island vs personal split breakdown. */
public record RoutedTransferReceipt(
        TransferReceipt receipt,
        @Nullable UUID islandId,
        long treasuryDeltaMinor,
        long walletDeltaMinor,
        long rentDeltaMinor,
        @Nullable UUID rentIslandId
) {
    public RoutedTransferReceipt {
        Objects.requireNonNull(receipt, "receipt");
    }

    public boolean success() { return receipt.success(); }
    public @Nullable EconomyError error() { return receipt.error(); }
    public UUID txId() { return receipt.txId(); }

    public static RoutedTransferReceipt rejected(UUID txId, EconomyError error, @Nullable UUID islandId) {
        return new RoutedTransferReceipt(TransferReceipt.rejected(txId, error), islandId, 0L, 0L, 0L, null);
    }
}
