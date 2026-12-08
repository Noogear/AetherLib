package com.aether.common;

import org.junit.jupiter.api.Test;

import static com.aether.common.MoneyParser.Error.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MoneyParserTest {

    @Test
    void parsesScaledAndRelativeAmountsWithinExactLimits() {
        assertEquals(150_000, MoneyParser.parse("1.5k", 0, 1, 200_000).amount());
        assertEquals(200_000_000, MoneyParser.parse("2m", 0, 1, Long.MAX_VALUE).amount());
        assertEquals(50_000_000_000L, MoneyParser.parse("0.5b", 0, 1, Long.MAX_VALUE).amount());
        assertEquals(25, MoneyParser.parse("25%", 103, 1, 500).amount());
        assertEquals(51, MoneyParser.parse("half", 103, 1, 500).amount());
        assertEquals(50, MoneyParser.parse("all", 103, 1, 50).amount());
        assertEquals(101, MoneyParser.parse("1.01", 103, 101, 500).amount());
        assertEquals(TOO_MANY_DECIMALS, MoneyParser.parse("0.001", 0, 1, 500).error());
        assertEquals(BELOW_MINIMUM, MoneyParser.parse("1", 103, 101, 500).error());
        assertEquals(EXCEEDS_CAPACITY, MoneyParser.parse("5.01", 0, 1, 500).error());
        assertEquals(INVALID_SYNTAX, MoneyParser.parse("-1", 0, 1, 500).error());
    }
}
