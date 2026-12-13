package com.aether.runtime.spatial;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * P0-02 regression test: concurrent RegionWorkDispatcher submission & chunk unload leaves zero zombie queues.
 */
class RegionWorkDispatcherRaceTest {

    @Test
    void unloadedChunkRejectsWorkAndLeavesZeroResidualQueues() throws Exception {
        Plugin fakePlugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (_, method, _) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName" -> "TestPlugin";
                    default -> null;
                }
        );
        try (LoadedChunkRegistry chunks = new LoadedChunkRegistry();
             RegionWorkDispatcher dispatcher = new RegionWorkDispatcher(fakePlugin, chunks, 8)) {
            ChunkKey key = new ChunkKey("world", 4, -2);
            assertFalse(dispatcher.submitChunkTask(key, () -> {}));
            chunks.markLoaded("world", 4, -2);
            int threads = 8;
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
                for (int t = 0; t < threads; t++) {
                    final int idx = t;
                    pool.submit(() -> {
                        try {
                            start.await();
                            for (int i = 0; i < 100; i++) {
                                if ((idx & 1) == 0) {
                                    dispatcher.submitChunkTask(key, () -> {});
                                } else {
                                    chunks.markUnloaded("world", 4, -2);
                                    chunks.markLoaded("world", 4, -2);
                                }
                            }
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                done.await();
            }
            dispatcher.shutdown();
            assertEquals(0, dispatcher.queuedChunkCount(), "No zombie chunk queues may remain after shutdown");
        }
    }
}
