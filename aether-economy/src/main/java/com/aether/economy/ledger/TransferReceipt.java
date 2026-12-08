package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

public record TransferReceipt(UUID txId, boolean success, @Nullable EconomyError error, long[] postBalancesMinor) {
    private static final long[] EMPTY = new long[0];

    public TransferReceipt {
        Objects.requireNonNull(txId, "txId");
        postBalancesMinor = postBalancesMinor == null || postBalancesMinor.length == 0
                ? EMPTY : postBalancesMinor.clone();
    }

    public static TransferReceipt ok(UUID txId, long[] postBalancesMinor) {
        return new TransferReceipt(txId, true, null, postBalancesMinor);
    }

    public static TransferReceipt rejected(UUID txId, EconomyError error) {
        return new TransferReceipt(txId, false, Objects.requireNonNull(error, "error"), EMPTY);
    }

    @Override
    public long[] postBalancesMinor() {
        return postBalancesMinor.length == 0 ? EMPTY : postBalancesMinor.clone();
    }
}
