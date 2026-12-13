package com.aether.database;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-05 regression test: AppendBatcher flushes cleanly and honors bounded close timeout.
 */
class AppendBatcherBackpressureAndCloseTest {

    @Test
    void flushesBatchesAndClosesCleanly() {
        List<String> written = new CopyOnWriteArrayList<>();
        try (AppendBatcher<String> batcher = new AppendBatcher<>(8, Duration.ofMillis(15), batch -> {
            written.addAll(batch);
            return CompletableFuture.completedFuture(null);
        })) {
            for (int i = 0; i < 50; i++) {
                batcher.append("row-" + i);
            }
            long start = System.nanoTime();
            batcher.close(Duration.ofSeconds(2));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMs < 2_000L);
        }
        assertEquals(50, written.size());
    }
}
