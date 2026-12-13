package com.aether.trigger.filter;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class PlacedBlockTrackerTest {
    @Test
    void tracksNegativeWorldCoordinatesAndBreakStampWindowInMemory() {
        var now = new AtomicLong(1_000L);
        var tracker = new PlacedBlockTracker(now::get);
        var world = UUID.randomUUID();
        var otherWorld = UUID.randomUUID();

        tracker.markPlaced(world, -1, -64, 16);
        tracker.markPlaced(world, 29_999_999, 319, -29_999_999);
        assertTrue(tracker.isPlaced(world, -1, -64, 16));
        assertTrue(tracker.isPlaced(world, 29_999_999, 319, -29_999_999));
        assertFalse(tracker.isPlaced(otherWorld, -1, -64, 16));

        assertTrue(tracker.unmark(world, -1, -64, 16));
        assertFalse(tracker.isPlaced(world, -1, -64, 16));
        assertFalse(tracker.unmark(world, -1, -64, 16));
        assertFalse(tracker.unmark(world, 5, 64, 5));

        now.set(1_150L);
        assertTrue(tracker.wasPlacedRecently(world, -1, -64, 16));
        assertFalse(tracker.wasPlacedRecently(otherWorld, -1, -64, 16));
        now.set(1_151L);
        assertFalse(tracker.wasPlacedRecently(world, -1, -64, 16));

        // Re-placing inside the same position restores active placement immediately
        tracker.markPlaced(world, -1, -64, 16);
        assertTrue(tracker.isPlaced(world, -1, -64, 16));
        assertFalse(tracker.wasPlacedRecently(world, -1, -64, 16));
    }

}
