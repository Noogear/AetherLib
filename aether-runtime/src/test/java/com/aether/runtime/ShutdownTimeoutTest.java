package com.aether.runtime;

import com.aether.common.update.GitHubUpdateChecker;
import com.aether.loop.BackgroundIoExecutor;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §7 SLA + Phase 1 runtime test: bounded parallel shutdown of event loops and IO executors,
 * semver update comparison, and zero-error chunk residency tracking.
 */
class ShutdownTimeoutTest {

    @Test
    void shardedEventLoopGroupShutsDownWithinTimeout() {
        ShardedEventLoopGroup group = new ShardedEventLoopGroup("TestShutdown", 2, null, null);
        group.startAll();
        long start = System.nanoTime();
        group.shutdownAll(2_000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(elapsedMs < 3_000L, "Parallel shutdown must complete well within timeout, took " + elapsedMs + "ms");
    }

    @Test
    void backgroundIoExecutorInterruptibleCloseDoesNotHang() throws Exception {
        BackgroundIoExecutor io = new BackgroundIoExecutor("TestIo", 2);
        CountDownLatch entered = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            io.execute(() -> {
                entered.countDown();
                try {
                    Thread.sleep(10_000L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        long start = System.nanoTime();
        io.shutdownAndAwait(200L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(elapsedMs < 2_000L, "Bounded IO shutdown must not hang, took " + elapsedMs + "ms");
    }

    @Test
    void semverUpdateCheckerAndLoadedChunkRegistry() {
        assertTrue(GitHubUpdateChecker.isNewerVersion("v2.0.1", "2.0.0"));
        assertTrue(GitHubUpdateChecker.isNewerVersion("2.0.0", "2.0.0-SNAPSHOT"));
        assertFalse(GitHubUpdateChecker.isNewerVersion("1.9.9", "2.0.0"));
        assertFalse(GitHubUpdateChecker.isNewerVersion("v2.0.0", "2.0.0"));

        try (LoadedChunkRegistry registry = new LoadedChunkRegistry()) {
            registry.markLoaded("World_Main", 3, -5);
            assertTrue(registry.isLoaded("world_main", 3, -5));
            assertTrue(registry.isLoaded("World_Main", 3, -5));
            registry.markUnloaded("WORLD_MAIN", 3, -5);
            assertFalse(registry.isLoaded("world_main", 3, -5));
        }
    }
}
