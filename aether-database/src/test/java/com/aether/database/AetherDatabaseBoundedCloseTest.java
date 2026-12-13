package com.aether.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-04 + §7 SLA regression test: bounded database shutdown and SQLite off-heap memory profile ceiling.
 */
class AetherDatabaseBoundedCloseTest {

    @Test
    void memoryProfileStandardKeepsEightPluginsUnder260MbSla() {
        long perPluginCache = MemoryProfile.STANDARD.estimatedOffHeapCacheBytes();
        long eightPluginTotal = perPluginCache * 8L;
        assertTrue(eightPluginTotal <= 260L * 1024L * 1024L,
                "8 plugins STANDARD SQLite cache must be <= 260MB, got " + (eightPluginTotal / (1024 * 1024)) + "MB");
    }

    @Test
    void databaseCloseCompletesWithinBoundedTimeout(@TempDir Path dir) throws Exception {
        DatabaseConfig cfg = DatabaseConfig.sqlite("bounded.db", "test_");
        AetherDatabase db = new AetherDatabase(dir, cfg, "BoundedTest");
        db.initialize();
        long start = System.nanoTime();
        db.close();
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(elapsedMs < 5_000L, "Database close should finish quickly, took " + elapsedMs + "ms");
    }

    @Test
    void appendBatcherCloseReturnsWithinTimeoutWhenWriterBlocks() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean dropped = new AtomicBoolean(false);
        AppendBatcher<String> batcher = new AppendBatcher<>(4, Duration.ofMillis(10), batch -> {
            started.countDown();
            return CompletableFuture.runAsync(() -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }, 0, Duration.ofMillis(10), (b, err) -> dropped.set(true));

        batcher.append("item-1");
        long start = System.nanoTime();
        batcher.close(Duration.ofMillis(200));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        release.countDown();
        assertTrue(elapsedMs < 2_000L, "Bounded AppendBatcher.close(200ms) must not hang, took " + elapsedMs + "ms");
    }
}
