package com.aether.trigger.state;

import com.aether.database.AetherDatabase;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;

import java.sql.SQLException;
import java.util.List;

final class StateTables {
    static final String TABLE = "aether_state_kv";

    private StateTables() {}

    static void migrate(AetherDatabase database) throws SQLException {
        SchemaMigrator.migrate(database, "trigger", List.of(
                SchemaMigration.of(1, tx -> tx.ensureTables(StateKvRowTable.INSTANCE))
        ));
    }
}
