package com.aether.database;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

class AppendBatcherBackpressureTest {

    @Test
    void dropsExcessWhenQueueIsFullAndClosesWithinTimeout() {
        var started = new CountDownLatch(1);
        var never = new CompletableFuture<Void>();
        var batcher = new AppendBatcher<String>(
                2,
                Duration.ofMillis(10),
                batch -> {
                    started.countDown();
                    return never;
                },
                0,
                Duration.ofMillis(10),
                null,
                4
        );

        assertTrue(batcher.offer("a"));
        assertTrue(batcher.offer("b"));
        assertTrue(batcher.offer("c"));
        assertTrue(batcher.offer("d"));
        assertFalse(batcher.offer("overflow"));
        assertEquals(1L, batcher.droppedItemCount());

        long startNanos = System.nanoTime();
        batcher.close(Duration.ofMillis(120));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMs < 2_000L, "Bounded close should return promptly, took " + elapsedMs + "ms");
        never.complete(null);
    }
}
