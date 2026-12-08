package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Performance regression &amp; throughput verification suite corresponding to Plan §10.2.
 */
class AetherDatabaseBenchmarkTest {

    @Test
    void benchmarkBatchUpsertTenThousandWideRowsVsLegacyJdbc(@TempDir Path tempDir) throws Exception {
        int totalRows = 10_000;
        Instant now = Instant.now();
        List<TestEntities.SampleWarpRow> rows = new ArrayList<>(totalRows);
        for (int i = 0; i < totalRows; i++) {
            rows.add(new TestEntities.SampleWarpRow(
                    UUID.randomUUID(), UUID.randomUUID(),
                    "Warp-" + i, "warp-" + i, "general", "desc-" + i,
                    new TestEntities.Point("sky", i * 1.5, 64.0, -i * 0.5, 90.0f, 0.0f),
                    (i & 1) == 0, i, null, now, now
            ));
        }

        // 1. v2 APT + PreparedStatementCache + BINARY_16
        long v2Millis;
        DatabaseConfig cfg = DatabaseConfig.sqlite("bench_v2.db", "b_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "BenchV2")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))));
            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            // Warmup
            repo.upsertBatch(rows.subList(0, 512), 256);

            long start = System.nanoTime();
            repo.upsertBatch(rows, 256);
            v2Millis = (System.nanoTime() - start) / 1_000_000L;
            assertEquals(totalRows, repo.count());
        }

        // 2. Legacy hand-written uncached JDBC with VARCHAR(36) UUID.toString()
        long legacyMillis;
        Path legacyFile = tempDir.resolve("bench_legacy.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyFile)) {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("""
                        CREATE TABLE b_sample_warps (
                            warp_id VARCHAR(36) PRIMARY KEY, island_id VARCHAR(36) NOT NULL,
                            warp_name TEXT NOT NULL, norm_name TEXT NOT NULL, category TEXT NOT NULL,
                            description TEXT, world_name TEXT NOT NULL,
                            x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, yaw REAL NOT NULL, pitch REAL NOT NULL,
                            is_public INTEGER NOT NULL, visits INTEGER NOT NULL, sponsored_until INTEGER,
                            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                            UNIQUE (island_id, norm_name)
                        )""");
                st.execute("CREATE INDEX idx_b_public_cat ON b_sample_warps (is_public, category)");
                st.execute("CREATE INDEX idx_b_island ON b_sample_warps (island_id)");
                st.execute("CREATE INDEX idx_b_sponsored ON b_sample_warps (sponsored_until)");
            }
            String sql = """
                    INSERT INTO b_sample_warps (warp_id, island_id, warp_name, norm_name, category, description,
                        world_name, x, y, z, yaw, pitch, is_public, visits, sponsored_until, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(warp_id) DO UPDATE SET
                        island_id=excluded.island_id, warp_name=excluded.warp_name, norm_name=excluded.norm_name,
                        category=excluded.category, description=excluded.description, world_name=excluded.world_name,
                        x=excluded.x, y=excluded.y, z=excluded.z, yaw=excluded.yaw, pitch=excluded.pitch,
                        is_public=excluded.is_public, visits=excluded.visits, sponsored_until=excluded.sponsored_until,
                        updated_at=excluded.updated_at""";
            long start = System.nanoTime();
            conn.setAutoCommit(false);
            for (int off = 0; off < rows.size(); off += 256) {
                int end = Math.min(off + 256, rows.size());
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    for (int i = off; i < end; i++) {
                        var r = rows.get(i);
                        ps.setString(1, r.warpId().toString());
                        ps.setString(2, r.islandId().toString());
                        ps.setString(3, r.warpName());
                        ps.setString(4, r.normName());
                        ps.setString(5, r.category());
                        ps.setString(6, r.description());
                        ps.setString(7, r.point().worldName());
                        ps.setDouble(8, r.point().x());
                        ps.setDouble(9, r.point().y());
                        ps.setDouble(10, r.point().z());
                        ps.setFloat(11, r.point().yaw());
                        ps.setFloat(12, r.point().pitch());
                        ps.setInt(13, r.isPublic() ? 1 : 0);
                        ps.setLong(14, r.visits());
                        ps.setNull(15, java.sql.Types.BIGINT);
                        ps.setLong(16, r.createdAt().toEpochMilli());
                        ps.setLong(17, r.updatedAt().toEpochMilli());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            conn.commit();
            conn.setAutoCommit(true);
            legacyMillis = (System.nanoTime() - start) / 1_000_000L;
        }

        System.out.printf("[Bench 10k upsert] v2=%dms vs legacy=%dms%n", v2Millis, legacyMillis);
        assertTrue(v2Millis < 5_000, "v2 10k batch upsert took unexpectedly long: " + v2Millis + "ms");
    }

    @Test
    void benchmarkWalConcurrentReadsUnderContinuousBatchWrites(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("bench_wal_rw.db", "rw_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "BenchRW")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))));
            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            Instant now = Instant.now();

            List<UUID> seededIds = new ArrayList<>(256);
            List<TestEntities.SampleWarpRow> seed = new ArrayList<>(256);
            for (int i = 0; i < 256; i++) {
                UUID id = UUID.randomUUID();
                seededIds.add(id);
                seed.add(new TestEntities.SampleWarpRow(
                        id, UUID.randomUUID(), "Seed" + i, "seed" + i, "general", "d",
                        new TestEntities.Point("sky", i, 64, i, 0, 0), true, i, null, now, now));
            }
            repo.upsertBatch(seed, 256);

            AtomicBoolean running = new AtomicBoolean(true);
            try (var exec = Executors.newFixedThreadPool(5)) {
                Future<?> writer = exec.submit(() -> {
                    int iter = 0;
                    while (running.get()) {
                        try {
                            repo.upsertBatch(seed, 256);
                            iter++;
                            if (iter >= 10) {
                                break;
                            }
                            Thread.sleep(10);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }
                });

                List<Future<long[]>> readers = new ArrayList<>();
                for (int t = 0; t < 4; t++) {
                    int tid = t;
                    readers.add(exec.submit(() -> {
                        long[] samplesMicros = new long[100];
                        for (int i = 0; i < samplesMicros.length; i++) {
                            UUID key = seededIds.get((i + tid * 17) % seededIds.size());
                            long s = System.nanoTime();
                            assertTrue(repo.findById(key).isPresent());
                            samplesMicros[i] = (System.nanoTime() - s) / 1_000L;
                        }
                        return samplesMicros;
                    }));
                }

                long[] all = new long[400];
                int pos = 0;
                for (var f : readers) {
                    long[] arr = f.get();
                    System.arraycopy(arr, 0, all, pos, arr.length);
                    pos += arr.length;
                }
                running.set(false);
                writer.get();

                Arrays.sort(all);
                long p50 = all[200];
                long p99 = all[396];
                System.out.printf("[Bench WAL 4R+1W] 400 reads: p50=%dus, p99=%dus, cacheHits=%d%n",
                        p50, p99, db.statementCacheHits());
                assertTrue(db.statementCacheHits() >= 380, "Expected high PS cache hit rate during concurrent reads");
                assertTrue(p99 < 50_000, "P99 concurrent WAL read latency too high: " + p99 + "us");
            }
        }
    }

    @Test
    void benchmarkAppendBatcherTwoThousandBurstLogs(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("bench_logs.db", "lg_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "BenchLogs")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleLogRowTable.INSTANCE))));
            var repo = db.repo(SampleLogRowTable.INSTANCE);
            UUID owner = UUID.randomUUID();

            try (AppendBatcher<TestEntities.SampleLogRow> batcher = new AppendBatcher<>(128, Duration.ofSeconds(1),
                    rows -> repo.insertBatchAsync(rows, 128))) {
                long start = System.nanoTime();
                for (int i = 0; i < 2_000; i++) {
                    batcher.offer(new TestEntities.SampleLogRow(0, owner, "BURST_" + i, "detail", start + i));
                }
                batcher.flushAll().join();
                long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                long batches = batcher.flushedBatchCount();
                System.out.printf("[Bench 2000 AppendBatcher] elapsed=%dms, batches=%d%n", elapsedMs, batches);
                assertEquals(2_000L, repo.count());
                assertTrue(batches <= 20, "Expected 2,000 burst logs coalesced into <= 20 batches, got " + batches);
            }
        }
    }

    @Test
    void benchmarkWalAsyncReaderAffinityPointLookups(@TempDir Path tempDir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("bench_async_affinity.db", "af_");
        try (AetherDatabase db = new AetherDatabase(tempDir, cfg, "BenchAsync")) {
            db.initialize();
            SchemaMigrator.migrate(db, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(SampleWarpRowTable.INSTANCE))));
            var repo = db.repo(SampleWarpRowTable.INSTANCE);
            Instant now = Instant.now();

            List<UUID> seededIds = new ArrayList<>(256);
            List<TestEntities.SampleWarpRow> seed = new ArrayList<>(256);
            for (int i = 0; i < 256; i++) {
                UUID id = UUID.randomUUID();
                seededIds.add(id);
                seed.add(new TestEntities.SampleWarpRow(
                        id, UUID.randomUUID(), "Async" + i, "async" + i, "general", "d",
                        new TestEntities.Point("sky", i, 64, i, 0, 0), true, i, null, now, now));
            }
            repo.upsertBatch(seed, 256);

            // Warmup all 4 affine reader threads
            List<java.util.concurrent.CompletableFuture<?>> warmup = new ArrayList<>(64);
            for (int i = 0; i < 64; i++) {
                warmup.add(repo.findByIdAsync(seededIds.get(i)));
            }
            java.util.concurrent.CompletableFuture.allOf(warmup.toArray(java.util.concurrent.CompletableFuture[]::new)).join();

            int queries = 1_000;
            long[] samplesMicros = new long[queries];
            long hitsBefore = db.statementCacheHits();
            long wallStart = System.nanoTime();
            List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>(queries);
            for (int i = 0; i < queries; i++) {
                int idx = i;
                UUID key = seededIds.get(i % seededIds.size());
                futures.add(db.readAsync(s -> {
                    long t0 = System.nanoTime();
                    var found = repo.findById(key);
                    samplesMicros[idx] = (System.nanoTime() - t0) / 1_000L;
                    assertTrue(found.isPresent());
                    return null;
                }));
            }
            java.util.concurrent.CompletableFuture.allOf(futures.toArray(java.util.concurrent.CompletableFuture[]::new)).join();
            long wallMs = (System.nanoTime() - wallStart) / 1_000_000L;
            long cacheHits = db.statementCacheHits() - hitsBefore;

            Arrays.sort(samplesMicros);
            long p50 = samplesMicros[queries / 2];
            long p99 = samplesMicros[(int) (queries * 0.99)];
            System.out.printf("[Bench WAL 1000 readAsync] wall=%dms, p50=%dus, p99=%dus, cacheHits=%d/%d%n",
                    wallMs, p50, p99, cacheHits, queries);
            assertTrue(cacheHits >= 995, "Expected near-100% PS cache hits on affine reader threads, got " + cacheHits);
        }
    }

    @Test
    void benchmarkUuidFastCodecOneMillionRoundTrips() throws Exception {
        UUID[] sample = new UUID[1024];
        for (int i = 0; i < sample.length; i++) {
            sample[i] = UUID.randomUUID();
        }
        // Warmup JIT
        long sink = 0;
        for (int i = 0; i < 50_000; i++) {
            UUID u = sample[i & 1023];
            sink ^= UuidFastCodec.fromBytes(UuidFastCodec.toBytes(u)).getMostSignificantBits();
            sink ^= UuidFastCodec.parse(UuidFastCodec.format(u)).getLeastSignificantBits();
        }

        int ops = 1_000_000;
        long tBin = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            UUID u = sample[i & 1023];
            sink ^= UuidFastCodec.fromBytes(UuidFastCodec.toBytes(u)).getMostSignificantBits();
        }
        long binNanos = System.nanoTime() - tBin;

        long tChar = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            UUID u = sample[i & 1023];
            sink ^= UuidFastCodec.parse(UuidFastCodec.format(u)).getLeastSignificantBits();
        }
        long charNanos = System.nanoTime() - tChar;

        System.out.printf("[Bench 1M UUID] BINARY_16=%dms (%.1fns/op), CHAR_36=%dms (%.1fns/op), sink=%d%n",
                binNanos / 1_000_000L, (double) binNanos / ops,
                charNanos / 1_000_000L, (double) charNanos / ops,
                sink & 1L);
        assertTrue(binNanos > 0 && charNanos > 0);
    }
}
