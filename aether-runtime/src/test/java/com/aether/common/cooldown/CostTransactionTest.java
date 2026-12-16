package com.aether.common.cooldown;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CostTransactionTest {

    private record FixedCost(int slot, String resourceId, double fixed) implements SlotCostSpec<Void> {
        @Override public double evalAmount(Void scope) { return fixed; }
    }

    @Test
    void pooledSlotReservationIsAtomicAndSupportsNestingAndRefund() {
        double[] pool = {100.0, 50.0, 20.0};
        ChargeCooldownStore cds = new ChargeCooldownStore();

        @SuppressWarnings("unchecked")
        SlotCostSpec<Void>[] threeCosts = new SlotCostSpec[]{
                new FixedCost(0, "mana", 10.0),
                new FixedCost(1, "stamina", 10.0),
                new FixedCost(2, "focus", 25.0)
        };
        @SuppressWarnings("unchecked")
        SlotCostSpec<Void>[] twoCosts = new SlotCostSpec[]{
                new FixedCost(0, "mana", 30.0),
                new FixedCost(1, "stamina", 20.0)
        };

        var rFail = CostTransaction.SlotReservation.borrow();
        try {
            assertFalse(rFail.reserve(pool, threeCosts, null, cds, "sk#a", 2, 5000L, 1000L, true));
            assertEquals(CostTransaction.ReserveFailure.Reason.INSUFFICIENT_RESOURCE, rFail.failReason());
            assertEquals("focus", rFail.failDetail());
            assertEquals(100.0, pool[0], 1e-9);
            assertEquals(2, cds.availableCharges("sk#a", 2, 5000L, 1000L));
        } finally {
            rFail.release();
        }

        var outer = CostTransaction.SlotReservation.borrow();
        try {
            assertTrue(outer.reserve(pool, twoCosts, null, cds, "sk#outer", 1, 4000L, 1000L, true));
            assertEquals(70.0, pool[0], 1e-9);
            assertEquals(30.0, pool[1], 1e-9);
            var inner = CostTransaction.SlotReservation.borrow();
            try {
                assertTrue(inner.reserve(pool, twoCosts, null, cds, "sk#inner", 2, 3000L, 1000L, true));
                assertEquals(CostTransaction.Status.REFUNDED, inner.complete(0, false));
            } finally {
                inner.release();
            }
            assertEquals(70.0, pool[0], 1e-9);
            assertEquals(CostTransaction.Status.SETTLED, outer.complete(1, false));
        } finally {
            outer.release();
        }
        assertEquals(0, cds.availableCharges("sk#outer", 1, 4000L, 2000L));
        assertEquals(1, cds.availableCharges("sk#outer", 1, 4000L, 5000L));
    }
}
