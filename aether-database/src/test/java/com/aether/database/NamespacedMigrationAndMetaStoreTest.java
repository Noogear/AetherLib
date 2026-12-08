package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NamespacedMigrationAndMetaStoreTest {

    @Test
    void multiNamespaceMigrationsAndMetaStoreV2(@TempDir Path dir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("test.db", "aether_");
        try (AetherDatabase db = new AetherDatabase(dir, cfg, "TestPool")) {
            db.initialize();

            int coreV1 = SchemaMigrator.migrate(db, "core", List.of(
                    SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))
            ));
            int warpsV2 = SchemaMigrator.migrate(db, "as_warps", List.of(
                    SchemaMigration.of(1, tx -> tx.ensureTables(SampleFavoriteRowTable.INSTANCE)),
                    SchemaMigration.of(2, tx -> tx.ensureColumn(SampleFavoriteRowTable.INSTANCE, SampleFavoriteRowTable.CREATED_AT))
            ));

            assertEquals(1, coreV1);
            assertEquals(2, warpsV2);
            assertEquals(1, SchemaMigrator.currentVersion(db, "core"));
            assertEquals(2, SchemaMigrator.currentVersion(db, "as_warps"));
            assertEquals(2, SchemaMigrator.migrate(db, "as_warps", List.of(
                    SchemaMigration.of(1, tx -> fail("Already applied v1 should not run again"))
            )));

            NamespacedMetaStore meta = new NamespacedMetaStore(db, "player_meta");
            meta.ensureTable();

            // Verify WITHOUT ROWID on SQLite
            String ddl = db.read(s -> s.sql("SELECT sql FROM sqlite_master WHERE type='table' AND name='aether_player_meta'")
                    .first(rs -> rs.getString(1)).orElse(""));
            assertTrue(ddl.toUpperCase().contains("WITHOUT ROWID"), "Expected WITHOUT ROWID on SQLite meta store: " + ddl);

            meta.queuePut("p1", "as_perks:fly", "true");
            meta.queuePut("p1", "as_ui:mode", "DIALOG");
            meta.queuePut("p2", "as_perks:fly", "false");
            assertEquals(3, meta.flushSync());

            assertEquals(Map.of("as_perks:fly", "true", "as_ui:mode", "DIALOG"), meta.loadForOwner("p1"));
            meta.queueRemove("p1", "as_ui:mode");
            meta.queuePut("p1", "as_perks:fly", "false");
            assertEquals(2, meta.flushAsync().join());
            assertEquals(Map.of("as_perks:fly", "false"), meta.loadForOwner("p1"));
            assertEquals(2, meta.loadAll().size());

            // Verify failure rollback keeps pending writes intact
            NamespacedMetaStore broken = new NamespacedMetaStore(db, "nonexistent_meta");
            broken.queuePut("p9", "k", "v");
            assertThrows(SQLException.class, broken::flushSync);
            assertTrue(broken.hasPendingWrites(), "Failed flush must restore pending entries");
        }
    }
}
