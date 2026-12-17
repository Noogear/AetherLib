package com.aether.runtime;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrency regression test: concurrent {@link ResourceScope#track(AutoCloseable)} and
 * {@link ResourceScope#close()} must close every tracked resource exactly once with zero leaks.
 */
class ResourceScopeConcurrentCloseTest {

    @Test
    void concurrentTrackAndCloseLeaksZeroHandles() throws Exception {
        for (int round = 0; round < 50; round++) {
            ResourceScope scope = new ResourceScope();
            AtomicInteger opened = new AtomicInteger();
            AtomicInteger closed = new AtomicInteger();
            int threads = 8;
            int perThread = 200;
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads + 1);
            try (ExecutorService pool = Executors.newFixedThreadPool(threads + 1)) {
                for (int t = 0; t < threads; t++) {
                    pool.submit(() -> {
                        try {
                            start.await();
                            for (int i = 0; i < perThread; i++) {
                                opened.incrementAndGet();
                                scope.track(closed::incrementAndGet);
                            }
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                pool.submit(() -> {
                    try {
                        start.await();
                        Thread.yield();
                        scope.close();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
                start.countDown();
                done.await();
            }
            assertTrue(scope.isClosed());
            assertEquals(opened.get(), closed.get(), "Every tracked resource must be closed exactly once");
            assertEquals(0, scope.trackedCount());
        }
    }
}
