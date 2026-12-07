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
            ShardedEventLoop.TickHandle handle = s1.registerTickHandle(id, latch::countDown);
            assertTrue(latch.await(2, TimeUnit.SECONDS));
            handle.cancel();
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
            ShardedEventLoop.TickHandle tickHandle = shard.registerTickHandle(tickId, () -> {});
            tickHandle.cancel(unregLatch::countDown);
            assertTrue(unregLatch.await(2, TimeUnit.SECONDS));

            assertEquals(group.shardCount(), group.shardStats().size());
            group.releaseShard(owner);
            assertEquals(0, shard.assignedLoad());
        }
    }

    @Test
    void pausedTickHandleResumesAndCancellationIsPermanent() throws Exception {
        try (ShardedEventLoopGroup group = new ShardedEventLoopGroup("Pause", 1, null, Throwable::printStackTrace)) {
            group.startAll();
            ShardedEventLoop shard = group.primaryShard();
            AtomicInteger ticks = new AtomicInteger();
            CountDownLatch tick = new CountDownLatch(1);
            var handle = shard.registerTickHandle(UUID.randomUUID(), () -> {
                ticks.incrementAndGet();
                tick.countDown();
            }, true);
            assertFalse(tick.await(150, TimeUnit.MILLISECONDS));
            handle.resume();
            assertTrue(tick.await(2, TimeUnit.SECONDS));
            CountDownLatch paused = new CountDownLatch(1);
            shard.execute(() -> {
                handle.pause();
                paused.countDown();
            });
            assertTrue(paused.await(2, TimeUnit.SECONDS));
            int before = ticks.get();
            CountDownLatch cancelled = new CountDownLatch(1);
            handle.cancel(cancelled::countDown);
            handle.resume();
            assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            assertTrue(handle.isCancelled());
            assertEquals(0, shard.activeCount());
            assertEquals(before, ticks.get());
        }
    }

    @Test
    void groupedRetriesWakeOnlyTheirGroupAndIgnoreReplacedTimer() {
        GroupBackoffScheduler<Integer, String, Integer> scheduler = new GroupBackoffScheduler<>();
        var retries = new java.util.ArrayList<Integer>();
        for (int i = 0; i < 550; i++) {
            scheduler.schedule(i, i < 50 ? "target" : "other", 100, i, (key, value) -> retries.add(value));
        }
        assertEquals(50, scheduler.wakeGroup("target", (key, value) ->
                scheduler.schedule(key, null, 1, value, (id, payload) -> retries.add(payload))));
        assertEquals(49, scheduler.schedule(49, null, 2, -1, (key, value) -> retries.add(value)));
        assertEquals(49, scheduler.advanceOneTick(null));
        assertEquals(1, scheduler.advanceOneTick(null));
        assertEquals(-1, retries.getLast());
        assertEquals(500, scheduler.pendingCount());

        AtomicInteger wakeErrors = new AtomicInteger();
        AtomicInteger wakeSuccess = new AtomicInteger();
        scheduler.schedule(9001, "faulty", 50, 1, (k, v) -> {});
        scheduler.schedule(9002, "faulty", 50, 2, (k, v) -> {});
        assertEquals(2, scheduler.wakeGroup("faulty", (k, v) -> {
            if (v == 1) throw new IllegalStateException("boom");
            wakeSuccess.incrementAndGet();
        }, err -> wakeErrors.incrementAndGet()));
        assertEquals(1, wakeErrors.get());
        assertEquals(1, wakeSuccess.get());
    }
}
