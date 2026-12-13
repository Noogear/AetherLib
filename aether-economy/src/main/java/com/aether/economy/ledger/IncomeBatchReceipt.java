package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/** Currency breakdowns share the whole sale's receipt and are empty on rejection. */
public record IncomeBatchReceipt(TransferReceipt receipt, @Nullable UUID rejectedIslandId,
                                 Map<CurrencyId, RoutedTransferReceipt> payouts) {
    public IncomeBatchReceipt {
        payouts = Map.copyOf(payouts);
    }

    static IncomeBatchReceipt rejected(TransferReceipt receipt, @Nullable UUID island) {
        return new IncomeBatchReceipt(receipt, island, Map.of());
    }
}
