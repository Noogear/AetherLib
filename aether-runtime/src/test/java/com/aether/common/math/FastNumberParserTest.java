package com.aether.common.math;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FastNumberParserTest {

    @Test
    void parsesStandardDecimalsCommasPercentAndScientificNotation() {
        assertEquals(0.0, FastNumberParser.parseDouble("0", -1.0));
        assertEquals(42.5, FastNumberParser.parseDouble(" 42.5 ", -1.0), 1e-9);
        assertEquals(-12345.67, FastNumberParser.parseDouble("-12,345.67", 0.0), 1e-9);
        assertEquals(75.5, FastNumberParser.parseDouble("75.5%", 0.0), 1e-9);
        assertEquals(1.5e-4, FastNumberParser.parseDouble("1.5e-4", 0.0), 1e-12);
        assertEquals(2.5e6, FastNumberParser.parseDouble("+2.5E6", 0.0), 1e-3);
        assertEquals(99.0, FastNumberParser.parseDouble(null, 99.0));
        assertEquals(99.0, FastNumberParser.parseDouble("", 99.0));
        assertEquals(99.0, FastNumberParser.parseDouble("abc", 99.0));
        assertEquals(99.0, FastNumberParser.parseDouble("12e", 99.0));
    }
}
