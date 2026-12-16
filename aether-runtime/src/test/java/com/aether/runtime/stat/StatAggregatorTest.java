package com.aether.runtime.stat;

import com.aether.runtime.stat.StatAggregator.StackingPolicy;
import com.aether.runtime.stat.StatAggregator.StatModifier;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatAggregatorTest {

    @Test
    void aggregatesFlatPercentMultiplyAndPoliciesWithClamping() {
        StatAggregator agg = new StatAggregator();
        agg.setPassiveModifiers(List.of(
                new StatModifier("passive", 0, StatOperation.ADD_FLAT, 10.0, 1, 1, StackingPolicy.REFRESH, 0L),
                new StatModifier("passive", 0, StatOperation.ADD_PERCENT, 0.50, 1, 1, StackingPolicy.REFRESH, 0L)
        ));
        agg.applyTimed(new StatModifier("buff", 0, StatOperation.ADD_FLAT, 5.0, 1, 3, StackingPolicy.STACK_N, 100L), 10L);
        agg.applyTimed(new StatModifier("buff", 0, StatOperation.ADD_FLAT, 5.0, 1, 3, StackingPolicy.STACK_N, 120L), 20L);
        agg.applyTimed(new StatModifier("mul", 0, StatOperation.MULTIPLY_FINAL, 0.20, 1, 1, StackingPolicy.MAX_ONLY, 120L), 20L);

        double[] bases = {20.0};
        double[] mins = {0.0};
        double[] maxs = {100.0};
        // (20 + 10 + 10) * (1 + 0.5) * 1.2 = 40 * 1.5 * 1.2 = 72.0
        double[] res = agg.compute(bases, mins, maxs, 50L);
        assertEquals(72.0, res[0], 1e-9);

        assertTrue(agg.purgeExpired(120L));
        double[] after = agg.compute(bases, mins, maxs, 120L);
        // (20 + 10) * 1.5 = 45.0
        assertEquals(45.0, after[0], 1e-9);
    }
}
