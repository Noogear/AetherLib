package com.aether.loop;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AetherLoopTest {

    @Test
    void tickWheelHandlesShortLongAndCancelledTimers() {
        TickWheel wheel = new TickWheel();
        AtomicInteger hits = new AtomicInteger();

        wheel.schedule(hits::incrementAndGet, 3);
        TickWheel.TimerHandle cancelled = wheel.schedule(hits::incrementAndGet, 5);
        cancelled.cancel();
        wheel.schedule(hits::incrementAndGet, 300);

        wheel.advanceBy(2, Throwable::printStackTrace);
        assertEquals(0, hits.get());
        wheel.advanceBy(1, Throwable::printStackTrace);
        assertEquals(1, hits.get());
        wheel.advanceBy(10, Throwable::printStackTrace);
        assertEquals(1, hits.get());
        wheel.advanceBy(290, Throwable::printStackTrace);
        assertEquals(2, hits.get());
        assertTrue(wheel.isEmpty());
    }

    @Test
    void shardedEventLoopGroupExecutesTickablesAndBalancesLoad() throws Exception {
        try (ShardedEventLoopGroup group = new ShardedEventLoopGroup("Test", 2, null, Throwable::printStackTrace)) {
            group.startAll();
            ShardedEventLoop s1 = group.assignLeastLoaded();
            ShardedEventLoop s2 = group.assignLeastLoaded();
            if (group.shardCount() > 1) {
                assertNotSame(s1, s2);
            }

            CountDownLatch latch = new CountDownLatch(2);
            UUID id = UUID.randomUUID();
            s1.registerTickable(id, latch::countDown);
            assertTrue(latch.await(2, TimeUnit.SECONDS));
            s1.unregisterTickable(id);
        }
    }

    @Test
    void backgroundIoExecutorRunsAsyncTasks() throws Exception {
        try (BackgroundIoExecutor io = new BackgroundIoExecutor("TestIO", 2)) {
            Integer result = io.supplyAsync(() -> 42).get(2, TimeUnit.SECONDS);
            assertEquals(42, result);
        }
    }

    @Test
    void resolveWorkerCountLeavesAtLeastOneCoreFree() {
        assertEquals(1, ShardedEventLoopGroup.resolveWorkerCount(8, 1));
        assertEquals(1, ShardedEventLoopGroup.resolveWorkerCount(8, 2));
        assertEquals(3, ShardedEventLoopGroup.resolveWorkerCount(8, 4));
        assertEquals(7, ShardedEventLoopGroup.resolveWorkerCount(8, 8));
        assertEquals(8, ShardedEventLoopGroup.resolveWorkerCount(16, 16));
        assertEquals(2, ShardedEventLoopGroup.resolveWorkerCount(0, 4));
        assertEquals(4, ShardedEventLoopGroup.resolveWorkerCount(0, 16));
    }

    @Test
    void shardedEventLoopStickyAffinityDelayedMillisAndUnregisterCallback() throws Exception {
        try (ShardedEventLoopGroup group = new ShardedEventLoopGroup("Sticky", 2, null, Throwable::printStackTrace)) {
            group.startAll();
            UUID owner = UUID.randomUUID();
            ShardedEventLoop shard = group.assignShard(owner);
            assertSame(shard, group.shardFor(owner));
            assertSame(shard, group.assignShard(owner));
            assertEquals(1, shard.assignedLoad());

            CountDownLatch timerLatch = new CountDownLatch(1);
            CountDownLatch cancelledLatch = new CountDownLatch(1);
            TickWheel.TimerHandle cancelled = shard.scheduleDelayedMillis(cancelledLatch::countDown, 100L);
            cancelled.cancel();
            shard.scheduleDelayedMillis(timerLatch::countDown, 50L);
            assertTrue(timerLatch.await(2, TimeUnit.SECONDS));
            assertEquals(1, cancelledLatch.getCount());

            CountDownLatch unregLatch = new CountDownLatch(1);
            UUID tickId = UUID.randomUUID();
            shard.registerTickable(tickId, () -> {});
            shard.unregisterTickable(tickId, unregLatch::countDown);
            assertTrue(unregLatch.await(2, TimeUnit.SECONDS));

            assertEquals(group.shardCount(), group.shardStats().size());
            group.releaseShard(owner);
            assertEquals(0, shard.assignedLoad());
        }
    }
}
