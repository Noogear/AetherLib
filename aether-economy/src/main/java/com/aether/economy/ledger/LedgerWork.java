package com.aether.economy.ledger;

import java.sql.Connection;
import java.sql.SQLException;

/** Work on plugin-owned tables in the same SQLite transaction as ledger transfers. */
@FunctionalInterface
public interface LedgerWork<T> {
    /** Runs on the single writer. Only SQL on plugin-owned tables and the supplied transfer are allowed. */
    T execute(Connection database, Transfer transfer) throws SQLException;

    @FunctionalInterface
    interface Transfer {
        TransferReceipt execute(MultiLegTransfer transfer) throws SQLException;
    }
}
