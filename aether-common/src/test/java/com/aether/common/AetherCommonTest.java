package com.aether.common;

import com.aether.common.cooldown.CooldownManager;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.math.FastTrig;
import com.aether.common.metrics.SlidingSalesTracker;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AetherCommonTest {

    @Test
    void numberFormatCompact() {
        assertEquals("0", NumberFormatUtil.formatCompact(Double.NaN));
        assertEquals("999", NumberFormatUtil.formatCompact(999L));
        assertEquals("1.2K", NumberFormatUtil.formatCompact(1_200L));
        assertEquals("3.5M", NumberFormatUtil.formatCompact(3_500_000L));
        assertEquals("2.4B", NumberFormatUtil.formatCompact(2_400_000_000L));
        assertEquals("1.1T", NumberFormatUtil.formatCompact(1_100_000_000_000L));
        assertEquals("-1.5K", NumberFormatUtil.formatCompact(-1_500.0));
    }

    @Test
    void fastTrigAccuracy() {
        for (int i = 0; i < 360; i += 15) {
            double rad = Math.toRadians(i);
            assertEquals(Math.sin(rad), FastTrig.sin(rad), 0.002);
            assertEquals(Math.cos(rad), FastTrig.cos(rad), 0.002);
        }
    }

    @Test
    void slidingSalesTrackerAccumulatesAndExpires() {
        SlidingSalesTracker tracker = new SlidingSalesTracker();
        long windowMs = 60_000L; // 60 buckets -> 1000ms per bucket
        long t0 = 1_000_000L;

        tracker.record(t0, windowMs, 10, 12.5);
        tracker.record(t0 + 500, windowMs, 5, 7.5);
        tracker.record(t0 + 30_000, windowMs, 3, 5.0);

        var stats = tracker.snapshot(t0 + 30_000, windowMs);
        assertEquals(18L, stats.soldItems());
        assertEquals(25.0, stats.revenueDouble(), 0.0001);

        // Advance beyond full 60s window from t0, only t0+30s remains
        var later = tracker.snapshot(t0 + 65_000, windowMs);
        assertEquals(3L, later.soldItems());
        assertEquals(5.0, later.revenueDouble(), 0.0001);
    }

    @Test
    void cooldownManagerTryAcquireAndClear() {
        CooldownManager cm = new CooldownManager();
        UUID player = UUID.randomUUID();
        assertTrue(cm.tryAcquire(player, "teleport", 5_000L));
        assertFalse(cm.tryAcquire(player, "teleport", 5_000L));
        assertTrue(cm.isOnCooldown(player, "teleport"));

        cm.clear(player, "teleport");
        assertFalse(cm.isOnCooldown(player, "teleport"));
        assertTrue(cm.tryAcquire(player, "teleport", 5_000L));
    }
}
