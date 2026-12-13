package com.aether.advancement.storage;

import com.aether.database.AetherDatabase;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;

import java.sql.SQLException;
import java.util.List;

final class AdvancementTables {
    private AdvancementTables() {}

    static void migrate(AetherDatabase database) throws SQLException {
        SchemaMigrator.migrate(database, "advancement", List.of(SchemaMigration.of(1, session ->
                session.ensureTables(
                        AchProgressRowTable.INSTANCE,
                        AchClaimRowTable.INSTANCE,
                        AchPlayerProfileRowTable.INSTANCE,
                        AchFirstClearRowTable.INSTANCE,
                        AchContributionRowTable.INSTANCE
                )
        )));
    }
}
