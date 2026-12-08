package com.aether.economy.ledger;

import java.sql.SQLException;

public final class LedgerRejected extends SQLException {
    private final TransferReceipt receipt;

    public LedgerRejected(TransferReceipt receipt) {
        super(receipt != null && receipt.error() != null ? receipt.error().name() : "REJECTED");
        this.receipt = receipt;
    }

    public TransferReceipt receipt() { return receipt; }
}
