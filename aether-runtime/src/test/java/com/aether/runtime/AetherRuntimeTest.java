package com.aether.runtime;

import com.aether.runtime.executor.BackgroundIoExecutor;
import com.aether.runtime.loop.ShardedEventLoop;
import com.aether.runtime.loop.ShardedEventLoopGroup;
import com.aether.runtime.loop.TickWheel;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AetherRuntimeTest {

    @Test
    void tickWheelHandlesShortLongAndCancelledTimers() {
        TickWheel wheel = new TickWheel();
        AtomicInteger hits = new AtomicInteger();

        wheel.schedule(hits::incrementAndGet, 3);
        TickWheel.TimerHandle cancelled = wheel.schedule(hits::incrementAndGet, 5);
        cancelled.cancel();
        wheel.schedule(hits::incrementAndGet, 300); // overflow bucket

        wheel.advanceBy(2, Throwable::printStackTrace);
        assertEquals(0, hits.get());
        wheel.advanceBy(1, Throwable::printStackTrace);
        assertEquals(1, hits.get());
        wheel.advanceBy(10, Throwable::printStackTrace);
        assertEquals(1, hits.get()); // cancelled task did not fire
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
    void blockPosChunkKeyAndLoadedChunkRegistry() {
        BlockPos pos = new BlockPos("World", -17, 64, 33);
        assertEquals("world", pos.world());
        assertEquals(-2, pos.chunkX());
        assertEquals(2, pos.chunkZ());

        long packed = pos.packedChunkKey();
        assertEquals(-2, BlockPos.unpackChunkX(packed));
        assertEquals(2, BlockPos.unpackChunkZ(packed));

        ChunkKey ck = ChunkKey.of(pos);
        LoadedChunkRegistry reg = new LoadedChunkRegistry();
        assertFalse(reg.isLoaded(pos));
        reg.markLoaded("WORLD", -2, 2);
        assertTrue(reg.isLoaded(ck));
        reg.markUnloaded("world", -2, 2);
        assertFalse(reg.isLoaded(pos));
    }

    @Test
    void backgroundIoExecutorRunsAsyncTasks() throws Exception {
        try (BackgroundIoExecutor io = new BackgroundIoExecutor("TestIO", 2)) {
            Integer result = io.supplyAsync(() -> 42).get(2, TimeUnit.SECONDS);
            assertEquals(42, result);
        }
    }

    @org.junit.jupiter.api.Test
    void resolveWorkerCountLeavesAtLeastOneCoreFree() {
        org.junit.jupiter.api.Assertions.assertEquals(1, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(8, 1));
        org.junit.jupiter.api.Assertions.assertEquals(1, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(8, 2));
        org.junit.jupiter.api.Assertions.assertEquals(3, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(8, 4));
        org.junit.jupiter.api.Assertions.assertEquals(7, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(8, 8));
        org.junit.jupiter.api.Assertions.assertEquals(8, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(16, 16));
        org.junit.jupiter.api.Assertions.assertEquals(2, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(0, 4));
        org.junit.jupiter.api.Assertions.assertEquals(4, com.aether.runtime.loop.ShardedEventLoopGroup.resolveWorkerCount(0, 16));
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

    @Test
    void onlineOwnerRegistryAndMinecraftVersionComparison() {
        OnlineOwnerRegistry registry = new OnlineOwnerRegistry();
        UUID id = UUID.randomUUID();
        assertFalse(registry.isOnline(id));
        registry.markOnline(id);
        assertTrue(registry.isOnline(id));
        assertEquals(1, registry.onlineCount());
        registry.markOffline(id);
        assertFalse(registry.isOnline(id));

        var v1214 = PaperRuntime.MinecraftVersion.parse("1.21.4");
        var v1218 = PaperRuntime.MinecraftVersion.parse("1.21.8-R0.1-SNAPSHOT");
        var v12111 = PaperRuntime.MinecraftVersion.parse("1.21.11");
        var v261 = PaperRuntime.MinecraftVersion.parse("26.1");
        var v263 = PaperRuntime.MinecraftVersion.parse("26.3.0");
        assertTrue(v1218.compareTo(v1214) > 0);
        assertTrue(v12111.compareTo(v1218) > 0);
        assertTrue(v261.compareTo(v12111) > 0);
        assertTrue(v263.isAtLeast(26, 1, 0));
        assertTrue(v261.isAtLeast(1, 21, 9));
        assertFalse(v1214.isAtLeast(1, 21, 8));
    }
}
