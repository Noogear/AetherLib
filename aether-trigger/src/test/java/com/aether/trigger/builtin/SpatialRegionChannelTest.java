package com.aether.trigger.builtin;

import com.aether.runtime.spatial.PlayerPose;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SpatialRegionChannelTest {
    @Test
    void supportsPluggableNamedRegionResolverAndRejectsUnresolvedRegion() {
        SpatialRegionChannel.RegionResolver resolver = (world, region, params) ->
                world.equals("world") && region.equals("spawn_hub")
                        ? pose -> Math.abs(pose.x()) <= 10 && Math.abs(pose.z()) <= 10
                        : null;
        var predicate = SpatialRegionChannel.compile("world", SpatialRegionChannel.ENTER,
                Map.of("world", "world", "region", "spawn_hub"), List.of(resolver));
        var inside = new PlayerPose(UUID.randomUUID(), UUID.randomUUID(), "world", 5, 64, -5, 0, 0, 0, 1);
        var outside = new PlayerPose(UUID.randomUUID(), UUID.randomUUID(), "world", 25, 64, 0, 0, 0, 0, 2);
        assertTrue(predicate.test(inside));
        assertFalse(predicate.test(outside));
        var leavePredicate = SpatialRegionChannel.compile("world", SpatialRegionChannel.LEAVE,
                Map.of("world", "world", "region", "spawn_hub"), List.of(resolver));
        assertTrue(leavePredicate.test(inside));
        assertFalse(leavePredicate.test(outside));
        assertThrows(IllegalArgumentException.class, () -> SpatialRegionChannel.compile(
                "world", SpatialRegionChannel.ENTER, Map.of("world", "world", "region", "unknown"), List.of(resolver)));
    }
}
