package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NamespacedMigrationAndMetaStoreTest {

    @Test
    void multiNamespaceMigrationsEvolveIndependently(@TempDir Path dir) throws Exception {
        DatabaseConfig cfg = new DatabaseConfig(
                "SQLITE", "test.db", "localhost", 3306, "db", "u", "p", "aether_",
                false, true, 4, 1200L
        );
        try (AetherDatabase db = new AetherDatabase(dir, cfg, "TestPool")) {
            db.initialize();

            int coreV1 = SchemaMigrator.migrate(db, "core", List.of(
                    new SchemaMigration() {
                        @Override public int version() { return 1; }
                        @Override public void apply(java.sql.Connection conn, SqlDialect dialect, String p) throws java.sql.SQLException {
                            try (Statement st = conn.createStatement()) {
                                st.execute("CREATE TABLE " + p + "core_items (id INT PRIMARY KEY)");
                            }
                        }
                    }
            ));
            int warpsV2 = SchemaMigrator.migrate(db, "as_warps", List.of(
                    new SchemaMigration() {
                        @Override public int version() { return 1; }
                        @Override public void apply(java.sql.Connection conn, SqlDialect dialect, String p) throws java.sql.SQLException {
                            try (Statement st = conn.createStatement()) {
                                st.execute("CREATE TABLE " + p + "warps (id INT PRIMARY KEY)");
                            }
                        }
                    },
                    new SchemaMigration() {
                        @Override public int version() { return 2; }
                        @Override public void apply(java.sql.Connection conn, SqlDialect dialect, String p) throws java.sql.SQLException {
                            try (Statement st = conn.createStatement()) {
                                st.execute("ALTER TABLE " + p + "warps ADD COLUMN name VARCHAR(64)");
                            }
                        }
                    }
            ));

            assertEquals(1, coreV1);
            assertEquals(2, warpsV2);
            // Re-running is idempotent
            assertEquals(2, SchemaMigrator.migrate(db, "as_warps", List.of(
                    new SchemaMigration() {
                        @Override public int version() { return 1; }
                        @Override public void apply(java.sql.Connection conn, SqlDialect dialect, String p) {
                            fail("Already applied v1 should not run again");
                        }
                    }
            )));

            NamespacedMetaStore meta = new NamespacedMetaStore(db, "player_meta");
            meta.ensureTable();
            meta.queuePut("p1", "as_perks:fly", "true");
            meta.queuePut("p1", "as_ui:mode", "DIALOG");
            meta.queuePut("p2", "as_perks:fly", "false");
            assertEquals(3, meta.flushSync());

            assertEquals(Map.of("as_perks:fly", "true", "as_ui:mode", "DIALOG"), meta.loadForOwner("p1"));
            meta.queueRemove("p1", "as_ui:mode");
            meta.queuePut("p1", "as_perks:fly", "false");
            meta.flushSync();
            assertEquals(Map.of("as_perks:fly", "false"), meta.loadForOwner("p1"));
            assertEquals(2, meta.loadAll().size());
        }
    }
}
