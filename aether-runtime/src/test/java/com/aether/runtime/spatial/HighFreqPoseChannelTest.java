package com.aether.runtime.spatial;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HighFreqPoseChannelTest {
    @Test
    void concurrentReadsNeverObserveMixedCoordinatesOrReplaceNewAnchor() throws Exception {
        UUID world = UUID.randomUUID();
        var channel = new HighFreqPoseChannel();
        var out = new HighFreqPoseChannel.PoseOut();
        channel.anchor(new PlayerPose(UUID.randomUUID(), world, "world", 0, 0, 0, 0, 0, 0, 1), 1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var writes = executor.submit(() -> {
                for (int i = 1; i <= 200_000; i++) channel.write(i, i * 2.0, -i, i, i, true, true, 0, 1);
            });
            for (int i = 0; i < 200_000; i++) {
                if (channel.readLatest(out)) {
                    assertEquals(out.x * 2, out.y);
                    assertTrue(out.x == -out.z);
                    assertEquals(out.yaw, out.pitch);
                }
            }
            writes.get(5, TimeUnit.SECONDS);
        }
        UUID nextWorld = UUID.randomUUID();
        channel.anchor(new PlayerPose(UUID.randomUUID(), nextWorld, "new", 5, 6, 7, 8, 9, 0, 2), 2);
        channel.write(99, 99, 99, 99, 99, true, true, 0, 1);
        assertTrue(channel.readLatest(out));
        assertEquals(nextWorld, out.worldId);
        assertEquals(5, out.x);
        assertEquals(9, out.pitch);
    }

    @Test
    void chunkKeyAndBlockCoordinatesFloorNegativeValues() {
        var pose = new PlayerPose(UUID.randomUUID(), UUID.randomUUID(), "world", -0.1, -0.5, 16, 0, 0, 0, 0);
        assertEquals(-1, pose.blockX());
        assertEquals(-1, pose.blockY());
        assertEquals(org.bukkit.Chunk.getChunkKey(-1, 1), pose.chunkKey());
    }
}
