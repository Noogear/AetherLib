package com.aether.runtime.spatial;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class LoadedChunkRegistryTest {

    @Test
    void concurrentLoadUnloadAndReadsNeverFailUnderRehash() throws Exception {
        LoadedChunkRegistry registry = new LoadedChunkRegistry();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int w = 0; w < 2; w++) {
                final int writerId = w;
                tasks.add(() -> {
                    for (int i = 0; i < 4000; i++) {
                        int cx = writerId * 10000 + i;
                        registry.markLoaded("world", cx, i & 63);
                        if ((i & 3) == 0) {
                            registry.markUnloaded("world", cx - 4, (i - 4) & 63);
                        }
                    }
                    return null;
                });
            }
            for (int r = 0; r < 6; r++) {
                tasks.add(() -> {
                    for (int i = 0; i < 8000; i++) {
                        registry.isLoaded("world", i & 2047, i & 63);
                    }
                    return null;
                });
            }
            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) {
                f.get();
            }
            assertTrue(registry.isLoaded("world", 3999, 3999 & 63));
        } finally {
            pool.shutdownNow();
        }
    }
}
