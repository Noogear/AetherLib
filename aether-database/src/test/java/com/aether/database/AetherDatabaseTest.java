package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AetherDatabaseTest {

    @Test
    void sqliteWalReaderPoolAndStatementCacheAndDdlInvalidation(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("wal_test.db", "aether_");
        try (AetherDatabase db = AetherDatabase.builder(tempDir, cfg).poolName("WalTest").build()) {
            db.initialize();
            assertTrue(db.isInitialized());
            assertEquals(SqlDialect.SQLITE, db.dialect());
            assertEquals(4, db.sqliteReaderCount());

            assertEquals(1, SchemaMigrator.migrate(db, List.of(
                    SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE, SampleFavoriteRowTable.INSTANCE))
            )));
            assertEquals(1, SchemaMigrator.migrate(db, List.of(
                    SchemaMigration.of(1, tx -> fail("Already migrated"))
            )));

            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            UUID warpId = UUID.randomUUID();
            UUID islandId = UUID.randomUUID();
            Instant t0 = Instant.ofEpochMilli(1_700_000_000_000L);
            var warp = new TestEntities.SampleWarpRow(
                    warpId, islandId, "Shop_100%", "shop_100%", "market", "desc",
                    new TestEntities.Point("sky", 10.5, 64.0, -20.25, 90.0f, -15.5f),
                    true, 5L, null, t0, t0);
            assertEquals(1, repo.insert(warp));
            assertEquals(0, repo.insertIgnore(warp));
            assertTrue(repo.existsById(warpId));
            assertEquals(1L, repo.count());

            // Repeated reads hit PreparedStatementCache and support reentrant nested identical SQL
            long hitsBefore = db.statementCacheHits();
            for (int i = 0; i < 10; i++) {
                var loaded = repo.findById(warpId).orElseThrow();
                assertEquals(warp, loaded);
            }
            assertTrue(db.statementCacheHits() > hitsBefore, "Expected PS cache hits on repeated lookups");

            // Nested reentrant query using the exact same SQL string on the same reader connection
            db.read(s -> {
                var outer = s.repo(SampleWarpRowTable.INSTANCE).findById(warpId).orElseThrow();
                var inner = s.repo(SampleWarpRowTable.INSTANCE).findById(warpId).orElseThrow();
                assertEquals(outer, inner);
                return null;
            });

            // Optimistic locking
            Instant t1 = t0.plusSeconds(10);
            var updated = new TestEntities.SampleWarpRow(
                    warpId, islandId, "Renamed", "renamed", "market", "new desc",
                    warp.point(), true, 5L, t1.plusSeconds(3600), t0, t1);
            assertTrue(repo.updateOptimistic(warp, updated));
            assertFalse(repo.updateOptimistic(warp, updated)); // stale version fails
            assertThrows(IllegalArgumentException.class, () -> repo.updateOptimistic(updated, updated));

            // Upsert skips updatable = false (createdAt stays t0!)
            var upsertAttempt = new TestEntities.SampleWarpRow(
                    warpId, islandId, "Upserted", "upserted", "shop", null,
                    warp.point(), false, 10L, null, t0.plusSeconds(999), t1);
            repo.upsert(upsertAttempt);
            var afterUpsert = repo.findById(warpId).orElseThrow();
            assertEquals("Upserted", afterUpsert.warpName());
            assertEquals(t0, afterUpsert.createdAt(), "updatable=false column must not be overwritten by upsert");
            assertFalse(afterUpsert.isPublic());

            // DSL: startsWith escaping %, _, ! + BoolCol + ProjectionSelect + BatchUpdateQuery + NamedSql with UUID
            var found = db.read(s -> s.select(SampleWarpRowTable.INSTANCE)
                    .where(SampleWarpRowTable.WARP_NAME.startsWith("Upsert")
                            .and(SampleWarpRowTable.IS_PUBLIC.isFalse())
                            .and(SampleWarpRowTable.WARP_ID.in(List.of(warpId))))
                    .list());
            assertEquals(1, found.size());
            long emptyInCount = db.read(s -> s.select(SampleWarpRowTable.INSTANCE)
                    .where(SampleWarpRowTable.WARP_ID.in(List.of())).count());
            long emptyNotInCount = db.read(s -> s.select(SampleWarpRowTable.INSTANCE)
                    .where(SampleWarpRowTable.WARP_ID.notIn(List.of())).count());
            assertEquals(0L, emptyInCount);
            assertEquals(1L, emptyNotInCount);

            // Batch parameterized update (visits += delta)
            db.transaction(tx -> {
                tx.update(SampleWarpRowTable.INSTANCE)
                        .batch(Map.of(warpId, 7L).entrySet())
                        .add(SampleWarpRowTable.VISITS, Map.Entry::getValue)
                        .where(SampleWarpRowTable.WARP_ID.eqOf(Map.Entry::getKey))
                        .execute();
                return null;
            });
            assertEquals(17L, repo.findById(warpId).orElseThrow().visits());

            // NamedSql binds UUID through BINARY_16 codec automatically
            long matched = db.read(s -> s.sql("SELECT COUNT(*) FROM {{sample_warps}} WHERE island_id = :isl")
                    .bind("isl", islandId).scalarLong(0));
            assertEquals(1L, matched);

            // Composite key WITHOUT ROWID + ForeignKey CASCADE + ProjectionSelect
            UUID playerId = UUID.randomUUID();
            var favRepo = db.repo(SampleFavoriteRowTable.INSTANCE);
            favRepo.insert(new TestEntities.SampleFavoriteRow(playerId, warpId, t0));
            assertTrue(favRepo.existsById(new SampleFavoriteRowTable.Key(playerId, warpId)));

            List<String> projected = new ArrayList<>();
            db.read(s -> {
                s.select(SampleFavoriteRowTable.PLAYER_ID, SampleFavoriteRowTable.WARP_ID)
                        .from(SampleFavoriteRowTable.INSTANCE)
                        .forEach((p, w) -> projected.add(p + ":" + w));
                return null;
            });
            assertEquals(List.of(playerId + ":" + warpId), projected);

            // Deleting parent warp cascades to favorites
            assertEquals(1, repo.deleteById(warpId));
            assertEquals(0L, favRepo.count());
        }
    }

    @Test
    void sqliteWalReadDoesNotBlockDuringActiveWriteTransaction(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("concurrent.db", "a_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "ConcPool")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(
                    SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))
            ));
            long id1 = db.repo(SampleLogRowTable.INSTANCE)
                    .insertReturningId(new TestEntities.SampleLogRow(0, UUID.randomUUID(), "SEED", "ok", 100L));
            assertEquals(1L, id1);

            CountDownLatch writerInTx = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            try (var exec = Executors.newSingleThreadExecutor()) {
                var writerFuture = exec.submit(() -> db.transaction(tx -> {
                    tx.repo(SampleLogRowTable.INSTANCE)
                            .insertReturningId(new TestEntities.SampleLogRow(0, UUID.randomUUID(), "HOLD", "tx", 200L));
                    writerInTx.countDown();
                    try {
                        assertTrue(releaseWriter.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new SQLException(ex);
                    }
                    return null;
                }));
                assertTrue(writerInTx.await(5, TimeUnit.SECONDS));

                // Reader on SQLite WAL read pool completes immediately while writer still holds uncommitted tx!
                long visibleCount = db.read(s -> s.repo(SampleLogRowTable.INSTANCE).count());
                assertEquals(1L, visibleCount);

                releaseWriter.countDown();
                writerFuture.get(5, TimeUnit.SECONDS);
            }
            assertEquals(2L, db.repo(SampleLogRowTable.INSTANCE).count());
        }
    }

    @Test
    void richTypesNullableEmbeddedOptionalCodecsAndChar36Uuid(@TempDir Path tempDir) throws Exception {
        for (UuidStorageMode mode : UuidStorageMode.values()) {
            DatabaseConfig cfg = new DatabaseConfig(
                    "SQLITE", "rich_" + mode.name().toLowerCase(Locale.ROOT) + ".db", "127.0.0.1", 3306, "sqlite",
                    "root", "", "r_", false, true, 1, 1200L, 5000L, 600_000L, 300_000L, 0L, -1, 0L,
                    "WAL", 5000, Map.of(), "", mode.name()
            );
            try (AetherDatabase db = AetherDatabase.builder(tempDir, cfg)
                    .poolName("Rich-" + mode)
                    .codec(TestEntities.TagValue.class, new TestEntities.TagValueCodec())
                    .build()) {
                db.initialize();
                SchemaMigrator.migrate(db, List.of(
                        SchemaMigration.of(1, tx -> tx.ensureTables(SampleRichRowTable.INSTANCE))
                ));

                var repo = db.repo(SampleRichRowTable.INSTANCE);
                UUID id1 = UUID.randomUUID();
                UUID id2 = UUID.randomUUID();
                var full = new TestEntities.SampleRichRow(
                        id1,
                        new TestEntities.BlockPos("world", 12, 64, -34),
                        Optional.of("hello"),
                        TestEntities.Status.ACTIVE,
                        TestEntities.Priority.HIGH,
                        new BigInteger("99999999999999999999999999"),
                        LocalDate.of(2026, 12, 7),
                        new byte[]{1, 2, 3, 4},
                        Map.of("helm", "diamond", "boots", "netherite"),
                        new TestEntities.TagValue("vip")
                );
                var sparse = new TestEntities.SampleRichRow(
                        id2, null, Optional.empty(), TestEntities.Status.ARCHIVED,
                        TestEntities.Priority.LOW, null, null, null, Map.of(), null
                );
                repo.upsertBatch(List.of(full, sparse));

                var loadedFull = repo.findById(id1).orElseThrow();
                assertEquals(full.linkedChest(), loadedFull.linkedChest());
                assertEquals(full.bio(), loadedFull.bio());
                assertEquals(full.status(), loadedFull.status());
                assertEquals(full.priority(), loadedFull.priority());
                assertEquals(full.balance(), loadedFull.balance());
                assertEquals(full.resetDay(), loadedFull.resetDay());
                assertArrayEquals(full.payload(), loadedFull.payload());
                assertEquals(full.attrs(), loadedFull.attrs());
                assertEquals(full.tag(), loadedFull.tag());

                var loadedSparse = repo.findById(id2).orElseThrow();
                assertNull(loadedSparse.linkedChest());
                assertEquals(Optional.empty(), loadedSparse.bio());
                assertEquals(TestEntities.Status.ARCHIVED, loadedSparse.status());
                assertEquals(TestEntities.Priority.LOW, loadedSparse.priority());
                assertNull(loadedSparse.balance());
                assertNull(loadedSparse.resetDay());
                assertNull(loadedSparse.payload());
                assertEquals(Map.of(), loadedSparse.attrs());
                assertNull(loadedSparse.tag());
            }
        }
    }

    @Test
    void transactionsSavepointsRollbackAndAutoIncrement(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite(":memory:", "mem_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "MemPool")) {
            db.initialize();
            assertEquals(0, db.sqliteReaderCount(), ":memory: must fall back to single writer connection");
            SchemaMigrator.migrate(db, List.of(
                    SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))
            ));
            var repo = db.repo(SampleLogRowTable.INSTANCE);
            UUID owner = UUID.randomUUID();

            // Rollback discards writes
            assertThrows(SQLException.class, () -> db.transaction(tx -> {
                tx.repo(SampleLogRowTable.INSTANCE).insertReturningId(
                        new TestEntities.SampleLogRow(0, owner, "ABORT", "x", 1L));
                throw new SQLException("boom");
            }));
            assertEquals(0L, repo.count());

            // Nested savepoint rollback preserves outer transaction
            db.transaction(tx -> {
                long first = tx.repo(SampleLogRowTable.INSTANCE).insertReturningId(
                        new TestEntities.SampleLogRow(0, owner, "KEEP", "outer", 10L));
                assertEquals(1L, first);
                assertThrows(RuntimeException.class, () -> db.transaction(inner -> {
                    inner.repo(SampleLogRowTable.INSTANCE).insertReturningId(
                            new TestEntities.SampleLogRow(0, owner, "DROP", "inner", 20L));
                    throw new RuntimeException("rollback savepoint");
                }));
                return null;
            });
            assertEquals(1L, repo.count());
            assertEquals("KEEP", repo.findAll().getFirst().action());

            // DeleteQuery.executeBatchBy
            UUID owner2 = UUID.randomUUID();
            repo.insertBatch(List.of(
                    new TestEntities.SampleLogRow(0, owner2, "A", null, 30L),
                    new TestEntities.SampleLogRow(0, owner2, "B", null, 40L)
            ));
            assertEquals(3L, repo.count());
            db.transaction(tx -> {
                tx.delete(SampleLogRowTable.INSTANCE).executeBatchBy(SampleLogRowTable.OWNER_ID, List.of(owner, owner2));
                return null;
            });
            assertEquals(0L, repo.count());
        }
    }

    @Test
    void uuidFastCodecRoundTripAndValidation() throws Exception {
        UUID endianCheck = new UUID(0x0123456789abcdefL, 0xfedcba9876543210L);
        byte[] endianBytes = UuidFastCodec.toBytes(endianCheck);
        assertArrayEquals(new byte[]{
                0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xab, (byte) 0xcd, (byte) 0xef,
                (byte) 0xfe, (byte) 0xdc, (byte) 0xba, (byte) 0x98, 0x76, 0x54, 0x32, 0x10
        }, endianBytes);
        assertEquals(endianCheck, UuidFastCodec.fromBytes(endianBytes));

        for (UUID edge : List.of(new UUID(0L, 0L), new UUID(-1L, -1L), endianCheck)) {
            assertEquals(edge, UuidFastCodec.fromBytes(UuidFastCodec.toBytes(edge)));
            assertEquals(edge, UuidFastCodec.parse(UuidFastCodec.format(edge)));
        }

        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            byte[] bin = UuidFastCodec.toBytes(id);
            assertEquals(16, bin.length);
            assertEquals(id, UuidFastCodec.fromBytes(bin));

            String formatted = UuidFastCodec.format(id);
            assertEquals(id.toString(), formatted);
            assertEquals(id, UuidFastCodec.parse(formatted));
            assertEquals(id, UuidFastCodec.parse(formatted.toUpperCase(Locale.ROOT)));
        }
        assertThrows(SQLException.class, () -> UuidFastCodec.fromBytes(new byte[15]));
        assertThrows(SQLException.class, () -> UuidFastCodec.parse("not-a-uuid"));
        assertThrows(SQLException.class, () -> UuidFastCodec.parse("zzzzzzzz-0000-0000-0000-000000000000"));
    }

    @Test
    void scopedValueIsolatesNestedDatabasesAndEnforcesScopeRules(@TempDir Path tempDir) throws Exception {
        try (AetherDatabase dbA = new AetherDatabase(tempDir, DatabaseConfig.sqlite("scope_a.db", "a_"), "ScopeA");
             AetherDatabase dbB = new AetherDatabase(tempDir, DatabaseConfig.sqlite("scope_b.db", "b_"), "ScopeB");
             var vts = Executors.newVirtualThreadPerTaskExecutor()) {
            dbA.initialize();
            dbB.initialize();
            SchemaMigrator.migrate(dbA, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))));
            SchemaMigrator.migrate(dbB, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))));
            UUID owner = UUID.randomUUID();

            // Run nested cross-DB scopes on a virtual thread (verifies ScopedValue isolation & zero-leak)
            long result = vts.submit(() -> dbA.read(sA -> {
                assertThrows(SQLException.class, () -> dbA.write(w -> 1));
                assertThrows(IllegalStateException.class, dbA::close);
                // Nested write on a DIFFERENT database inside dbA's read scope must succeed!
                long inserted = dbB.write(sB -> sB.repo(SampleLogRowTable.INSTANCE)
                        .insertReturningId(new TestEntities.SampleLogRow(0, owner, "CROSS", "vt", 42L)));
                return inserted + sA.repo(SampleLogRowTable.INSTANCE).count();
            })).get(5, TimeUnit.SECONDS);

            assertEquals(1L, result);
            assertEquals(0L, dbA.repo(SampleLogRowTable.INSTANCE).count());
            assertEquals(1L, dbB.repo(SampleLogRowTable.INSTANCE).count());
        }
    }

    @Test
    void sqliteReaderThreadAffinityAndMixedSyncAsyncConcurrency(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("affinity.db", "af_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "AffinityPool")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))));
            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            Instant now = Instant.now();
            List<UUID> ids = new ArrayList<>();
            List<TestEntities.SampleWarpRow> seed = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                UUID id = UUID.randomUUID();
                ids.add(id);
                seed.add(new TestEntities.SampleWarpRow(
                        id, UUID.randomUUID(), "W" + i, "w" + i, "general", "d",
                        new TestEntities.Point("sky", i, 64, i, 0, 0), true, i, null, now, now));
            }
            repo.upsertBatch(seed);

            // Verify uncontended readAsync tasks run on dedicated platform ReaderThreads and keep 1:1 session affinity
            var threadToSession = new java.util.concurrent.ConcurrentHashMap<Thread, Integer>();
            List<java.util.concurrent.CompletableFuture<Void>> affinityChecks = new ArrayList<>();
            for (int i = 0; i < 80; i++) {
                affinityChecks.add(db.readAsync(s -> {
                    Thread current = Thread.currentThread();
                    assertFalse(current.isVirtual(), "SQLite reader must stay on platform thread");
                    int sessionId = System.identityHashCode(s);
                    Integer previous = threadToSession.putIfAbsent(current, sessionId);
                    if (previous != null) {
                        assertEquals(previous.intValue(), sessionId,
                                "SQLite ReaderThread should reuse its affine SqlSession when uncontended");
                    }
                    return null;
                }));
            }
            java.util.concurrent.CompletableFuture.allOf(affinityChecks.toArray(java.util.concurrent.CompletableFuture[]::new)).join();
            assertTrue(threadToSession.size() <= 4 && !threadToSession.isEmpty());

            // Mixed load: async reads + external sync reader threads + concurrent writer updates
            List<java.util.concurrent.CompletableFuture<Optional<TestEntities.SampleWarpRow>>> asyncReads = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                asyncReads.add(repo.findByIdAsync(ids.get(i % ids.size())));
            }
            try (var external = Executors.newFixedThreadPool(5)) {
                List<java.util.concurrent.Future<?>> syncTasks = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    int offset = t;
                    syncTasks.add(external.submit(() -> {
                        for (int i = 0; i < 50; i++) {
                            assertTrue(repo.findById(ids.get((i + offset * 7) % ids.size())).isPresent());
                        }
                        return null;
                    }));
                }
                syncTasks.add(external.submit(() -> {
                    for (int i = 0; i < 5; i++) {
                        repo.upsertBatch(seed);
                    }
                    return null;
                }));
                for (var f : syncTasks) {
                    f.get(10, TimeUnit.SECONDS);
                }
            }
            for (var f : asyncReads) {
                assertTrue(f.get(10, TimeUnit.SECONDS).isPresent());
            }
            assertTrue(db.statementCacheHits() >= 350, "Expected strong PS cache hits under mixed sync+async load");
        }
    }

    @Test
    void preparedStatementCacheReentrantEvictionSkipsInUseAndDdlInvalidation() throws Exception {
        try (var conn = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:")) {
            try (var st = conn.createStatement()) {
                st.execute("CREATE TABLE t (id INTEGER PRIMARY KEY, v TEXT)");
                st.execute("INSERT INTO t (id, v) VALUES (1, 'a'), (2, 'b'), (3, 'c')");
            }
            PreparedStatementCache cache = new PreparedStatementCache(conn, 2);

            String sql1 = "SELECT v FROM t WHERE id = 1";
            String sql2 = "SELECT v FROM t WHERE id = 2";
            String sql3 = "SELECT v FROM t WHERE id = 3";

            // Warmup & hit reuse (in-place CacheEntry)
            try (var l1 = cache.acquire(sql1)) {
                assertFalse(l1.statement().isClosed());
            }
            assertEquals(0L, cache.hits());
            assertEquals(1L, cache.misses());
            assertEquals(1, cache.cachedCount());

            // Nested identical SQL: outer uses pooled entry, inner gets uncached one-off PS
            try (var outer = cache.acquire(sql1)) {
                assertEquals(1L, cache.hits());
                try (var inner = cache.acquire(sql1)) {
                    assertNotSame(outer.statement(), inner.statement());
                    assertEquals(2L, cache.misses());
                }
                assertFalse(outer.statement().isClosed(), "Outer pooled statement must remain open after inner closes");
            }

            // Capacity=2 eviction must skip in-use entries, then evict back to capacity on release
            java.sql.PreparedStatement ps1Ref;
            java.sql.PreparedStatement ps2Ref;
            java.sql.PreparedStatement ps3Ref;
            try (var l1 = cache.acquire(sql1);
                 var l2 = cache.acquire(sql2);
                 var l3 = cache.acquire(sql3)) {
                ps1Ref = l1.statement();
                ps2Ref = l2.statement();
                ps3Ref = l3.statement();
                assertEquals(3, cache.cachedCount(), "All 3 entries are inUse and must not be evicted mid-use");
                assertFalse(ps1Ref.isClosed());
                assertFalse(ps2Ref.isClosed());
                assertFalse(ps3Ref.isClosed());
            }
            assertEquals(2, cache.cachedCount(), "Cache must trim back to capacity once entries are released");

            // DDL invalidation while a statement is borrowed: idle closed immediately, active closes on lease release
            java.sql.PreparedStatement activePs;
            try (var active = cache.acquire(sql3)) {
                activePs = active.statement();
                cache.close();
                assertEquals(0, cache.cachedCount());
                assertEquals(1L, cache.invalidations());
                assertFalse(activePs.isClosed(), "Active borrowed statement must not be closed mid-execution");
            }
            assertTrue(activePs.isClosed(), "Stale generation statement must close automatically on release");
        }
    }

    @Test
    void remotePoolPermitQuotasReserveWriteCapacity() {
        assertEquals(0, AetherDatabase.remoteWriteReserve(1));
        assertEquals(1, AetherDatabase.remoteReadPermitCount(1));

        assertEquals(1, AetherDatabase.remoteWriteReserve(2));
        assertEquals(1, AetherDatabase.remoteReadPermitCount(2));

        assertEquals(1, AetherDatabase.remoteWriteReserve(4));
        assertEquals(3, AetherDatabase.remoteReadPermitCount(4));

        assertEquals(2, AetherDatabase.remoteWriteReserve(8));
        assertEquals(6, AetherDatabase.remoteReadPermitCount(8));

        assertEquals(2, AetherDatabase.remoteWriteReserve(10));
        assertEquals(8, AetherDatabase.remoteReadPermitCount(10));

        assertEquals(4, AetherDatabase.remoteWriteReserve(16));
        assertEquals(12, AetherDatabase.remoteReadPermitCount(16));
    }

    @Test
    void batchersCoalesceAndRecoverOnFailure() {
        WriteBehindBatcher<String, Integer> wb = new WriteBehindBatcher<>();
        wb.markDirty("a", 1);
        wb.markDirty("a", 2);
        wb.markDirty("b", 10);
        assertEquals(2, wb.pendingCount());

        // Simulated flush failure restores entries WITHOUT overwriting newer concurrent values
        assertThrows(IllegalStateException.class, () -> wb.flushAll(batch -> {
            wb.markDirty("a", 99); // concurrent update while flushing
            throw new IllegalStateException("disk full");
        }));
        assertEquals(2, wb.pendingCount());

        AtomicReference<Map<String, Integer>> captured = new AtomicReference<>();
        assertEquals(2, wb.flushAll(captured::set));
        assertEquals(99, captured.get().get("a"), "Newer concurrent value must not be clobbered by failed retry");
        assertEquals(10, captured.get().get("b"));
        assertFalse(wb.isDirty());

        // DirtyMaskBatcher failure restoration
        DirtyMaskBatcher<Integer> dm = new DirtyMaskBatcher<>();
        dm.markDirty(1, 0b01);
        assertThrows(RuntimeException.class, () -> dm.drainAndApply(10, batch -> {
            dm.markDirty(1, 0b10);
            throw new RuntimeException("tx failed");
        }));
        assertEquals(0b11, dm.peekMask(1));
    }

    @Test
    void appendBatcherDrainsAndCountsBatches() {
        AtomicInteger total = new AtomicInteger();
        try (AppendBatcher<Integer> batcher = new AppendBatcher<>(64, Duration.ofMillis(50), items -> {
            total.addAndGet(items.size());
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        })) {
            for (int i = 0; i < 300; i++) {
                assertTrue(batcher.offer(i));
            }
            batcher.append(300).join();
            batcher.flushAll().join();
            assertEquals(301, total.get());
            assertTrue(batcher.flushedBatchCount() <= 6, "Expected <= 6 batches, got " + batcher.flushedBatchCount());
        }
    }

    @Test
    void databaseConfigBindsFromYamlAndPreservesFields(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("db.yml"), """
                type: SQLITE
                file: data/demo.db
                table-prefix: demo_
                max-pool-size: 6
                uuid-storage-mode: CHAR_36
                """);
        var cm = com.aether.config.core.ConfigManager.builder()
                .format(com.aether.config.yaml.YamlFormat.create())
                .build();
        DatabaseConfig cfg = cm.load(DatabaseConfig.class, tempDir.resolve("db.yml")).get();
        assertTrue(cfg.isSqlite());
        assertEquals("demo_", cfg.sanitizedTablePrefix());
        assertEquals(UuidStorageMode.CHAR_36, cfg.uuidMode());
        assertEquals(UuidStorageMode.CHAR_36, cfg.withFile("other.db").withMinPoolSize(10).uuidMode());
        assertEquals("other.db", cfg.withFile("other.db").file());
    }

    @Test
    void sqliteAppliesCustomJournalModeAndFallsBackToSingleConnection(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = new DatabaseConfig(
                "SQLITE", "custom.db", "127.0.0.1", 3306, "sqlite", "root", "", "a_",
                false, true, 1, 1200L, 5000L, 600_000L, 300_000L, 0L, -1, 0L,
                "DELETE", 2500, Map.of(), "", "BINARY_16"
        );
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "SqliteCustom")) {
            db.initialize();
            assertEquals(0, db.sqliteReaderCount(), "Non-WAL SQLite must not open separate readers");
            String journal = db.read(s -> s.sql("PRAGMA journal_mode").first(rs -> rs.getString(1)).orElse(""));
            int busy = db.read(s -> s.sql("PRAGMA busy_timeout").scalarInt(-1));
            assertEquals("delete", journal.toLowerCase(Locale.ROOT));
            assertEquals(2500, busy);
        }
    }

    @Test
    void concurrentDirtyMasksSurviveBoundedDrain() throws Exception {
        DirtyMaskBatcher<Integer> batcher = new DirtyMaskBatcher<>();
        Map<Integer, Integer> seen = new java.util.HashMap<>();
        try (var workers = Executors.newFixedThreadPool(2)) {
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

    @Test
    void paginatedSelectAndProjectionShareCachedPreparedStatement(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("paging.db", "p_")
                .withSqliteForeignKeys(false)
                .withSqliteWalAutocheckpoint(4000);
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "Paging")) {
            db.initialize();
            int fk = db.read(s -> s.sql("PRAGMA foreign_keys").scalarInt(-1));
            int checkpoint = db.write(s -> s.sql("PRAGMA wal_autocheckpoint").scalarInt(-1));
            assertEquals(0, fk);
            assertEquals(4000, checkpoint);
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))));
            var repo = db.repo(SampleLogRowTable.INSTANCE);
            UUID owner = UUID.randomUUID();
            List<TestEntities.SampleLogRow> batch = new ArrayList<>(50);
            for (int i = 0; i < 50; i++) {
                batch.add(new TestEntities.SampleLogRow(0, owner, "ACT_" + i, "d", i));
            }
            repo.insertBatchAsyncOwned(batch).join();

            // Paginate across 10 different OFFSET/LIMIT pairs on a single reader slot; SQL template stays constant!
            db.read(s -> {
                long missesBefore = db.statementCacheMisses();
                for (int page = 1; page <= 10; page++) {
                    var rows = s.select(SampleLogRowTable.INSTANCE)
                            .orderBy(SampleLogRowTable.SEQ_ID, false)
                            .limit(5)
                            .offset(page * 3)
                            .list();
                    assertFalse(rows.isEmpty());
                }
                assertEquals(missesBefore + 1, db.statementCacheMisses(),
                        "LIMIT ? OFFSET ? must compile once regardless of offset value");

                long projMisses = db.statementCacheMisses();
                for (int lim = 1; lim <= 8; lim++) {
                    var ids = s.select(SampleLogRowTable.SEQ_ID)
                            .from(SampleLogRowTable.INSTANCE)
                            .orderBy(SampleLogRowTable.SEQ_ID, false)
                            .limit(lim)
                            .list();
                    assertEquals(lim, ids.size());
                }
                assertEquals(projMisses + 1, db.statementCacheMisses(),
                        "Projection LIMIT ? must compile once regardless of limit value");
                return null;
            });
        }
    }

    @Test
    void sqliteGroupCommitCoalescesIsolatesFailuresAndDrainsOnClose(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("grouped.db", "g_")
                .withSqliteGroupCommit(15L, 256);
        UUID owner = UUID.randomUUID();
        List<UUID> goodIds = new ArrayList<>();
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "Grouped")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))));
            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            Instant now = Instant.now();

            UUID dupId = UUID.randomUUID();
            var dupRow = new TestEntities.SampleWarpRow(
                    dupId, owner, "Dup", "dup", "general", "d",
                    new TestEntities.Point("sky", 0, 64, 0, 0, 0), true, 0, null, now, now);
            repo.insert(dupRow);

            List<java.util.concurrent.CompletableFuture<Integer>> okFutures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                UUID id = UUID.randomUUID();
                goodIds.add(id);
                var row = new TestEntities.SampleWarpRow(
                        id, owner, "W-" + i, "w-" + i, "general", "d",
                        new TestEntities.Point("sky", i, 64, 0, 0, 0), true, i, null, now, now);
                okFutures.add(repo.insertGroupedAsync(row));
            }
            // Inject a duplicate primary key inside the SAME group-commit window; healthy ops must still commit!
            var badFuture = repo.insertGroupedAsync(dupRow);
            db.flushGroupedAsync().join();

            for (var f : okFutures) {
                assertEquals(1, f.join());
            }
            assertTrue(badFuture.isCompletedExceptionally());
            assertEquals(41L, repo.count());

            // Enqueue one more grouped write and rely on close() to drain it cleanly
            UUID tailId = UUID.randomUUID();
            goodIds.add(tailId);
            repo.upsertGroupedAsync(new TestEntities.SampleWarpRow(
                    tailId, owner, "Tail", "tail", "general", "d",
                    new TestEntities.Point("sky", 99, 64, 0, 0, 0), true, 1, null, now, now));
        }
        try (AetherDatabase reopened = new AetherDatabase(tempDir, cfg, "GroupedReopen")) {
            reopened.initialize();
            assertEquals(42L, reopened.repo(SampleWarpRowTable.INSTANCE).count());
        }
    }
}
