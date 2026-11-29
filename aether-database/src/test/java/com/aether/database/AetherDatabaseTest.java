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
}
