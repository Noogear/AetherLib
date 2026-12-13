package com.aether.kernel;

import com.aether.extension.ResourceScope;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicIntegerArray;
import static org.junit.jupiter.api.Assertions.*;

class PluginKernelTest {
    @Test void graphValidationPrecedesAllSideEffects() {
        for (String dependency : List.of("missing", "a", "b")) {
            var graph = new ModuleGraph();
            graph.add("independent", _ -> fail());
            graph.add("a", _ -> fail(), dependency);
            graph.add("b", _ -> fail(), "a");
            assertThrows(IllegalArgumentException.class, () -> new PluginKernel(null).start(graph));
        }
    }

    @Test void partialStartUnwindsInReverseAndIsolatesCleanupFailures() {
        var events = new ArrayList<String>();
        var graph = new ModuleGraph();
        graph.add("second", scope -> {
            events.add("second");
            scope.onClose(() -> events.add("stop second"));
            scope.onClose(() -> { throw new IllegalStateException(); });
            throw new Exception("failed");
        }, "first");
        graph.add("first", scope -> {
            events.add("first");
            scope.onClose(() -> events.add("stop first"));
        });
        var kernel = new PluginKernel(_ -> events.add("cleanup failure"));
        assertThrows(IllegalStateException.class, () -> kernel.start(graph));
        kernel.close();
        assertEquals(List.of("first", "second", "cleanup failure", "stop second", "stop first"), events);
    }

    @Test void concurrentCloseReleasesEveryHandleExactlyOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(9)) {
            for (int round = 0; round < 100; round++) {
                var counts = new AtomicIntegerArray(128);
                var scope = new ResourceScope();
                var barrier = new CyclicBarrier(9);
                var work = new ArrayList<Future<?>>();
                for (int worker = 0; worker < 8; worker++) {
                    int offset = worker * 16;
                    work.add(pool.submit(() -> {
                        barrier.await();
                        for (int i = offset; i < offset + 16; i++) {
                            int id = i;
                            scope.onClose(() -> counts.incrementAndGet(id));
                        }
                        return null;
                    }));
                }
                barrier.await();
                scope.close();
                for (var future : work) future.get();
                for (int i = 0; i < counts.length(); i++) assertEquals(1, counts.get(i));
                assertEquals(0, scope.trackedCount());
            }
        }
    }

    @Test void reloadCoordinatorCommitsAtomicallyAndAbortsAllOnStage1Failure() {
        var log = new ArrayList<String>();
        var graph = new ModuleGraph();
        var failSecond = new java.util.concurrent.atomic.AtomicBoolean(true);

        graph.addModule("first", ctx -> ctx.onReload(() -> ReloadPrepared.of(
                () -> log.add("commit:first"),
                () -> log.add("after:first")
        )));
        graph.addModule("second", ctx -> ctx.onReload(() -> {
            if (failSecond.get()) throw new IllegalArgumentException("bad yaml line 42");
            return ReloadPrepared.of(() -> log.add("commit:second"), () -> log.add("after:second"));
        }), "first");

        var kernel = new PluginKernel(_ -> {});
        kernel.start(graph);

        ReloadReport failed = kernel.reloader().reloadSync();
        assertInstanceOf(ReloadReport.Failure.class, failed);
        assertEquals("second", ((ReloadReport.Failure) failed).failedModuleId());
        assertTrue(log.isEmpty(), "Stage 1 failure must commit zero modules");

        failSecond.set(false);
        ReloadReport ok = kernel.reloader().reloadSync();
        assertInstanceOf(ReloadReport.Success.class, ok);
        assertEquals(List.of("commit:first", "commit:second", "after:first", "after:second"), log);
        assertEquals(1L, kernel.reloader().reloadCount());
        kernel.close();
    }
}
