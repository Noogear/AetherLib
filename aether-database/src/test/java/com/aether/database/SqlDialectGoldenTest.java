package com.aether.database;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlDialectGoldenTest {

    @Test
    void createTableAndIndexGoldenSnapshotsAcrossAllFourDialects() {
        // 1. SQLite BINARY_16
        String sqliteWarp = SampleWarpRowTable.INSTANCE.renderCreateTable(SqlDialect.SQLITE, "as_", UuidStorageMode.BINARY_16);
        assertEquals(
                "CREATE TABLE IF NOT EXISTS as_sample_warps ("
                        + "warp_id BLOB NOT NULL, island_id BLOB NOT NULL, warp_name TEXT NOT NULL, norm_name TEXT NOT NULL, "
                        + "category TEXT NOT NULL DEFAULT 'general', description TEXT, world_name TEXT NOT NULL, "
                        + "x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, yaw REAL NOT NULL, pitch REAL NOT NULL, "
                        + "is_public INTEGER NOT NULL DEFAULT 0, visits INTEGER NOT NULL DEFAULT 0, "
                        + "sponsored_until INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, "
                        + "PRIMARY KEY (warp_id), UNIQUE (island_id, norm_name))",
                sqliteWarp
        );

        String sqliteFav = SampleFavoriteRowTable.INSTANCE.renderCreateTable(SqlDialect.SQLITE, "as_", UuidStorageMode.BINARY_16);
        assertTrue(sqliteFav.endsWith(" WITHOUT ROWID"));
        assertTrue(sqliteFav.contains("FOREIGN KEY (warp_id) REFERENCES as_sample_warps (warp_id) ON DELETE CASCADE ON UPDATE NO ACTION"));

        // 2. MySQL 8+ BINARY_16 & CHAR_36
        String mysqlWarp = SampleWarpRowTable.INSTANCE.renderCreateTable(SqlDialect.MYSQL, "as_", UuidStorageMode.BINARY_16);
        assertTrue(mysqlWarp.contains("warp_id BINARY(16) NOT NULL"));
        assertTrue(mysqlWarp.contains("warp_name VARCHAR(64) NOT NULL"));
        assertTrue(mysqlWarp.contains("is_public TINYINT(1) NOT NULL DEFAULT 0"));
        assertTrue(mysqlWarp.contains("x DOUBLE NOT NULL"));
        assertTrue(mysqlWarp.contains("yaw FLOAT NOT NULL"));
        assertTrue(mysqlWarp.endsWith(" DEFAULT CHARACTER SET utf8mb4"));

        String mysqlChar36 = SampleWarpRowTable.INSTANCE.renderCreateTable(SqlDialect.MYSQL, "as_", UuidStorageMode.CHAR_36);
        assertTrue(mysqlChar36.contains("warp_id CHAR(36) NOT NULL"));

        // 3. MariaDB auto-increment + LONGBLOB
        String mariadbLog = SampleLogRowTable.INSTANCE.renderCreateTable(SqlDialect.MARIADB, "as_", UuidStorageMode.BINARY_16);
        assertTrue(mariadbLog.contains("seq_id BIGINT AUTO_INCREMENT PRIMARY KEY"));
        assertTrue(mariadbLog.contains("detail MEDIUMTEXT"));
        assertFalse(mariadbLog.contains("PRIMARY KEY (seq_id)"));

        // 4. PostgreSQL native UUID, BOOLEAN DEFAULT FALSE, DOUBLE PRECISION, BIGSERIAL
        String pgWarp = SampleWarpRowTable.INSTANCE.renderCreateTable(SqlDialect.POSTGRESQL, "as_", UuidStorageMode.BINARY_16);
        assertTrue(pgWarp.contains("warp_id UUID NOT NULL"));
        assertTrue(pgWarp.contains("is_public BOOLEAN NOT NULL DEFAULT FALSE"));
        assertTrue(pgWarp.contains("x DOUBLE PRECISION NOT NULL"));
        assertTrue(pgWarp.contains("yaw REAL NOT NULL"));
        assertFalse(pgWarp.contains("WITHOUT ROWID"));
        assertFalse(pgWarp.contains("DEFAULT CHARACTER SET"));

        String pgLog = SampleLogRowTable.INSTANCE.renderCreateTable(SqlDialect.POSTGRESQL, "as_", UuidStorageMode.CHAR_36);
        assertTrue(pgLog.contains("seq_id BIGSERIAL PRIMARY KEY"));
        assertTrue(pgLog.contains("owner_id UUID NOT NULL"));

        // Indexes across dialects
        List<String> mysqlIdx = SampleWarpRowTable.INSTANCE.renderCreateIndexes(SqlDialect.MYSQL, "as_");
        assertEquals(
                List.of(
                        "CREATE INDEX idx_as_sample_warps_public_cat ON as_sample_warps (is_public, category)",
                        "CREATE INDEX idx_as_sample_warps_island_id ON as_sample_warps (island_id)",
                        "CREATE INDEX idx_as_sample_warps_sponsored_until ON as_sample_warps (sponsored_until)"
                ),
                mysqlIdx
        );
        List<String> pgIdx = SampleLogRowTable.INSTANCE.renderCreateIndexes(SqlDialect.POSTGRESQL, "as_");
        assertEquals(
                List.of("CREATE INDEX IF NOT EXISTS idx_as_sample_logs_owner_time ON as_sample_logs (owner_id, created_at DESC)"),
                pgIdx
        );
    }

    @Test
    void upsertAndInsertIgnoreAcrossAllFourDialectsAndMysqlVersions() {
        var all = List.of("id", "name", "visits");
        var keys = List.of("id");
        var upd = List.of("name", "visits");

        assertEquals(
                "INSERT INTO t (id, name, visits) VALUES (?, ?, ?) ON CONFLICT(id) DO UPDATE SET name = excluded.name, visits = excluded.visits",
                SqlDialect.SQLITE.upsertSql("t", all, keys, upd));
        assertEquals(
                "INSERT INTO t (id, name, visits) VALUES (?, ?, ?) ON CONFLICT(id) DO NOTHING",
                SqlDialect.POSTGRESQL.upsertSql("t", all, keys, List.of()));
        assertEquals(
                "INSERT INTO t (id, name, visits) VALUES (?, ?, ?) AS _v ON DUPLICATE KEY UPDATE name = _v.name, visits = _v.visits",
                SqlDialect.MYSQL.upsertSql("t", all, keys, upd, true));
        assertEquals(
                "INSERT INTO t (id, name, visits) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE name = VALUES(name), visits = VALUES(visits)",
                SqlDialect.MYSQL.upsertSql("t", all, keys, upd, false));
        assertEquals(
                "INSERT INTO t (id, name, visits) VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE name = VALUES(name), visits = VALUES(visits)",
                SqlDialect.MARIADB.upsertSql("t", all, keys, upd));
        assertEquals(
                "INSERT IGNORE INTO t (id, name, visits) VALUES (?, ?, ?)",
                SqlDialect.MYSQL.upsertSql("t", all, keys, List.of()));

        assertTrue(SqlDialect.supportsMysqlRowAlias(8, 0, "8.0.19"));
        assertTrue(SqlDialect.supportsMysqlRowAlias(8, 0, "8.0.36-0ubuntu0.22.04.1"));
        assertTrue(SqlDialect.supportsMysqlRowAlias(9, 1, "9.1.0"));
        assertFalse(SqlDialect.supportsMysqlRowAlias(8, 0, "8.0.18"));
        assertFalse(SqlDialect.supportsMysqlRowAlias(5, 7, "5.7.44"));

        assertTrue(SqlDialect.SQLITE.supportsReturningOnInsert());
        assertTrue(SqlDialect.POSTGRESQL.supportsReturningOnInsert());
        assertTrue(SqlDialect.MARIADB.supportsReturningOnInsert());
        assertFalse(SqlDialect.MYSQL.supportsReturningOnInsert());
    }

    @Test
    void pgUnnestPlanGeneratesColumnarSqlForBuiltInTypes() {
        var plan = PgBulkSupport.tryBuildUnnestPlan(
                "as_sample_warps",
                SampleWarpRowTable.INSTANCE.columns(),
                List.of("warp_id"),
                List.of("warp_name", "visits"),
                2
        );
        assertNotNull(plan);
        assertTrue(plan.sql.startsWith("INSERT INTO as_sample_warps ("));
        assertTrue(plan.sql.contains("SELECT * FROM UNNEST(?::uuid[], ?::uuid[], ?::text[],"));
        assertTrue(plan.sql.endsWith("ON CONFLICT(warp_id) DO UPDATE SET warp_name = excluded.warp_name, visits = excluded.visits"));

        var ignorePlan = PgBulkSupport.tryBuildUnnestPlan(
                "as_sample_warps",
                SampleWarpRowTable.INSTANCE.columns(),
                List.of("warp_id"),
                List.of(),
                1
        );
        assertNotNull(ignorePlan);
        assertTrue(ignorePlan.sql.endsWith("ON CONFLICT(warp_id) DO NOTHING"));
        assertNull(PgBulkSupport.tryBuildUnnestPlan(
                "r_rich",
                SampleRichRowTable.INSTANCE.columns(),
                List.of("id"),
                List.of("bio"),
                2
        ));
    }
}
