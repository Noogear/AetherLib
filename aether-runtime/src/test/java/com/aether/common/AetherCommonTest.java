package com.aether.common;

import com.aether.common.cooldown.CooldownManager;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.math.FastTrig;
import com.aether.common.metrics.SlidingWindowCounter;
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
    void slidingWindowCounterAccumulatesAndExpires() {
        SlidingWindowCounter tracker = new SlidingWindowCounter();
        long windowMs = 60_000L; // 60 buckets -> 1000ms per bucket
        long t0 = 1_000_000L;

        tracker.record(t0, windowMs, 10, 12.5);
        tracker.record(t0 + 500, windowMs, 5, 7.5);
        tracker.record(t0 + 30_000, windowMs, 3, 5.0);

        var stats = tracker.snapshot(t0 + 30_000, windowMs);
        assertEquals(18L, stats.count());
        assertEquals(25.0, stats.valueDouble(), 0.0001);

        var later = tracker.snapshot(t0 + 65_000, windowMs);
        assertEquals(3L, later.count());
        assertEquals(5.0, later.valueDouble(), 0.0001);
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

    @Test
    void numberFormatterSupportsWesternAndChineseCompactUnits() {
        var zh = com.aether.common.format.NumberFormatter.of(com.aether.common.format.NumberFormatConfig.ZH_CN);
        assertEquals("9999", zh.format(9_999L));
        assertEquals("1.25万", zh.format(12_500L));
        assertEquals("2.5亿", zh.format(250_000_000L));
        assertEquals("¥1.25万", zh.formatCurrency(12_500L));
        assertEquals("-¥500", zh.formatCurrency(-500.0));

        var us = com.aether.common.format.NumberFormatter.of(com.aether.common.format.NumberFormatConfig.DEFAULT);
        assertEquals("1.5K", NumberFormatUtil.format(1_500.0, com.aether.common.format.NumberFormatConfig.DEFAULT));
        assertEquals("$1.5K", us.formatCurrency(1_500.0));
        assertEquals("1,000,000", us.formatGrouped(new java.math.BigDecimal("999999.996")));
        assertEquals("-1,234.5", us.formatGrouped(new java.math.BigDecimal("-1234.5000")));
        assertEquals("-0", us.formatGrouped(new java.math.BigDecimal("-0.001")));
    }
}
