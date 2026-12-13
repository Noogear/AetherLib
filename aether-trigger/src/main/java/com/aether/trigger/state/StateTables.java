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
        SchemaMigrator.migrate(database, "trigger", List.of(SchemaMigration.of(1, session -> {
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{aether_state_kv}} (
                        scope_type VARCHAR(16) NOT NULL, scope_id VARCHAR(64) NOT NULL,
                        state_key VARCHAR(96) NOT NULL, value_type VARCHAR(12) NOT NULL,
                        num_val DOUBLE NOT NULL DEFAULT 0, str_val TEXT NULL,
                        expires_at BIGINT NOT NULL DEFAULT 0, updated_at BIGINT NOT NULL,
                        PRIMARY KEY (scope_type, scope_id, state_key)
                    )
                    """).execute();
            String table = session.table(TABLE);
            SchemaMigrator.ensureIndex(session.rawConnection(), session.dialect(), table,
                    table + "_expires", false, "expires_at");
        })));
    }
}
