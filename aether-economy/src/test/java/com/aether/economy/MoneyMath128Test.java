package com.aether.economy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MoneyMath128Test {
    @Test
    void matchesArbitraryPrecisionForSignedValuesAndOverflow() {
        var random = new Random(173);
        for (int i = 0; i < 10_000; i++) {
            long amount = i == 0 ? Long.MIN_VALUE : i == 1 ? Long.MAX_VALUE : random.nextLong();
            long ppm = i < 2 ? 1_000_000 : i % 2 == 0 ? random.nextLong(-2_000_000, 2_000_000)
                    : random.nextLong();
            for (var rounding : MoneyMath128.Rounding.values()) {
                var reference = BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(ppm))
                        .movePointLeft(6).setScale(0, rounding == MoneyMath128.Rounding.CEIL ? RoundingMode.CEILING : RoundingMode.valueOf(rounding.name()));
                if (reference.compareTo(BigDecimal.valueOf(Long.MIN_VALUE)) < 0
                        || reference.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0) {
                    assertThrows(ArithmeticException.class, () -> MoneyMath128.multiplyPpm(amount, ppm, rounding));
                } else {
                    assertEquals(reference.longValueExact(), MoneyMath128.multiplyPpm(amount, ppm, rounding));
                }
            }
        }
    }

    @Test
    void multiplyDivScaleShiftAndFormattingWorkExactly() {
        assertEquals(333L, MoneyMath128.multiplyDiv(1_000L, 1L, 3L, MoneyMath128.Rounding.FLOOR));
        assertEquals(334L, MoneyMath128.multiplyDiv(1_000L, 1L, 3L, MoneyMath128.Rounding.CEIL));
        assertEquals(500L, MoneyMath128.multiplyDiv(1_000_000_000_000L, 1_000_000L, 2_000_000_000_000_000L, MoneyMath128.Rounding.HALF_UP));
        assertEquals(150L, MoneyMath128.multiplyBps(10_000L, 150L, MoneyMath128.Rounding.FLOOR));
        assertEquals(1234500L, MoneyMath128.scaleShift(12345L, 2, 4, MoneyMath128.Rounding.FLOOR));
        assertEquals(123L, MoneyMath128.scaleShift(12345L, 2, 0, MoneyMath128.Rounding.FLOOR));
        assertEquals(124L, MoneyMath128.scaleShift(12345L, 2, 0, MoneyMath128.Rounding.CEIL));
        assertEquals(30L, MoneyMath128.fromDouble(0.1 + 0.2, 2, MoneyMath128.Rounding.HALF_UP));
        assertEquals("123.45", MoneyMath128.formatMinor(12345L, 2));
        assertEquals("-0.05", MoneyMath128.formatMinor(-5L, 2));
        assertEquals("42", MoneyMath128.formatMinor(42L, 0));
    }
}
