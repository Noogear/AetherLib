package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AetherDatabaseTest {

    @Test
    void sqliteInitMigrateUpsertAndQuery(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("test.db", "aether_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "TestPool")) {
            db.initialize();
            assertTrue(db.isInitialized());
            assertEquals(SqlDialect.SQLITE, db.dialect());

            List<SchemaMigration> migrations = List.of(
                    new SchemaMigration() {
                        @Override
                        public int version() {
                            return 1;
                        }

                        @Override
                        public void apply(java.sql.Connection conn, SqlDialect dialect, String prefix) throws java.sql.SQLException {
                            try (Statement st = conn.createStatement()) {
                                st.execute("CREATE TABLE " + prefix + "kv (k VARCHAR(64) PRIMARY KEY, v " + dialect.textType() + ")");
                            }
                        }
                    },
                    new SchemaMigration() {
                        @Override
                        public int version() {
                            return 2;
                        }

                        @Override
                        public void apply(java.sql.Connection conn, SqlDialect dialect, String prefix) throws java.sql.SQLException {
                            if (!SchemaMigrator.columnExists(conn, prefix + "kv", "updated_at")) {
                                try (Statement st = conn.createStatement()) {
                                    st.execute("ALTER TABLE " + prefix + "kv ADD COLUMN updated_at " + dialect.bigIntType() + " DEFAULT 0");
                                }
                            }
                        }
                    }
            );

            assertEquals(2, SchemaMigrator.migrate(db, migrations));
            // Idempotent re-run
            assertEquals(2, SchemaMigrator.migrate(db, migrations));

            String upsert = db.dialect().upsertSql(
                    db.table("kv"),
                    List.of("k", "v", "updated_at"),
                    List.of("k"),
                    List.of("v", "updated_at")
            );
            db.executeTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(upsert)) {
                    ps.setString(1, "hello");
                    ps.setString(2, "v1");
                    ps.setLong(3, 100L);
                    ps.executeUpdate();

                    ps.setString(1, "hello");
                    ps.setString(2, "v2");
                    ps.setLong(3, 200L);
                    ps.executeUpdate();
                }
            });

            String val = db.withConnection(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("SELECT v FROM " + db.table("kv") + " WHERE k = ?")) {
                    ps.setString(1, "hello");
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            });
            assertEquals("v2", val);
        }
    }

    @Test
    void writeBehindBatcherCoalescesUpdates() {
        WriteBehindBatcher<String, Integer> batcher = new WriteBehindBatcher<>();
        batcher.markDirty("a", 1);
        batcher.markDirty("a", 2);
        batcher.markDirty("b", 10);
        assertEquals(2, batcher.pendingCount());

        AtomicReference<Map<String, Integer>> captured = new AtomicReference<>();
        int flushed = batcher.flushAll(captured::set);
        assertEquals(2, flushed);
        assertEquals(2, captured.get().get("a"));
        assertEquals(10, captured.get().get("b"));
        assertFalse(batcher.isDirty());
    }

    @Test
    void sqlDialectGeneratesValidUpserts() {
        String mysql = SqlDialect.MYSQL.upsertSql("t", List.of("id", "val"), List.of("id"), List.of("val"));
        assertTrue(mysql.contains("ON DUPLICATE KEY UPDATE val = VALUES(val)"));

        String pg = SqlDialect.POSTGRESQL.upsertSql("t", List.of("id", "val"), List.of("id"), List.of("val"));
        assertTrue(pg.contains("ON CONFLICT(id) DO UPDATE SET val = excluded.val"));
    }

    @Test
    void databaseConfigBindsFromYamlAndSanitizesPrefix(@TempDir Path tempDir) throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("db.yml"), """
                type: SQLITE
                file: data/demo.db
                table-prefix: demo_
                max-pool-size: 6
                """);
        com.aether.config.core.ConfigManager cm = com.aether.config.core.ConfigManager.builder()
                .format(com.aether.config.yaml.YamlFormat.create())
                .build();
        var handle = cm.load(DatabaseConfig.class, tempDir.resolve("db.yml"));
        DatabaseConfig cfg = handle.get();
        assertTrue(cfg.isSqlite());
        assertEquals(DatabaseType.SQLITE, cfg.databaseType());
        assertEquals("demo_", cfg.sanitizedTablePrefix());
        assertEquals(1, cfg.effectivePoolSize());

        DatabaseConfig blankPrefix = new DatabaseConfig("MYSQL", null, "db.local", 0, "prod", "u", "p", "", true, false, 12, 600L);
        assertEquals("fallback_", blankPrefix.withDefaultPrefix("fallback_").sanitizedTablePrefix());
        assertEquals(3306, blankPrefix.effectivePort());
        assertEquals(12, blankPrefix.effectivePoolSize());
        assertTrue(blankPrefix.jdbcExtraParams().contains("useSSL=true"));

        DatabaseConfig pgSsl = new DatabaseConfig(
                "POSTGRESQL", "unused", "pg.local", 5432, "prod", "u", "p", "p_",
                true, true, 8, 600L, 5000L, 900_000L, 300_000L, 60_000L, 2, 15_000L,
                "DELETE", 2500, Map.of("socketTimeout", "10"), "VERIFY_FULL"
        );
        assertTrue(pgSsl.jdbcExtraParams().contains("sslmode=verify_full"));
    }

    @Test
    void sqliteAppliesCustomJournalModeAndBusyTimeout(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = new DatabaseConfig(
                "SQLITE", "custom.db", "127.0.0.1", 3306, "sqlite", "root", "", "a_",
                false, true, 1, 1200L, 5000L, 600_000L, 300_000L, 0L, -1, 0L,
                "DELETE", 2500, Map.of(), ""
        );
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "SqliteCustom")) {
            db.initialize();
            String journal = db.withConnection(conn -> {
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                    return rs.next() ? rs.getString(1) : "";
                }
            });
            int busy = db.withConnection(conn -> {
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("PRAGMA busy_timeout")) {
                    return rs.next() ? rs.getInt(1) : -1;
                }
            });
            assertEquals("delete", journal.toLowerCase(java.util.Locale.ROOT));
            assertEquals(2500, busy);
        }
    }

    @Test
    void sqliteIndexesAreIdempotentAndUnique() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:");
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE entries (id INTEGER, name TEXT)");
            assertTrue(SchemaMigrator.ensureIndex(connection, SqlDialect.SQLITE, "entries", "entries_name", true, "name"));
            assertTrue(SchemaMigrator.indexExists(connection, "ENTRIES", "ENTRIES_NAME"));
            assertFalse(SchemaMigrator.ensureIndex(connection, SqlDialect.SQLITE, "entries", "entries_name", true, "name"));
            statement.execute("INSERT INTO entries VALUES (1, 'same')");
            assertThrows(java.sql.SQLException.class, () -> statement.execute("INSERT INTO entries VALUES (2, 'same')"));
        }
    }

    @Test
    void concurrentDirtyMasksSurviveBoundedDrain() throws Exception {
        DirtyMaskBatcher<Integer> batcher = new DirtyMaskBatcher<>();
        Map<Integer, Integer> seen = new java.util.HashMap<>();
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                for (int i = 0; i < 200; i++) batcher.markDirty(i, 1);
            });
            var second = workers.submit(() -> {
                for (int i = 0; i < 200; i++) batcher.markDirty(i, 2);
            });
            while (!first.isDone() || !second.isDone()) {
                var batch = batcher.drain(11);
                assertTrue(batch.size() <= 11);
                batch.forEach((id, mask) -> seen.merge(id, mask, (a, b) -> a | b));
            }
            first.get();
            second.get();
            while (batcher.isDirty()) {
                var batch = batcher.drain(11);
                assertTrue(batch.size() <= 11);
                batch.forEach((id, mask) -> seen.merge(id, mask, (a, b) -> a | b));
            }
        }
        assertEquals(200, seen.size());
        assertTrue(seen.values().stream().allMatch(mask -> mask == 3));
    }
}
