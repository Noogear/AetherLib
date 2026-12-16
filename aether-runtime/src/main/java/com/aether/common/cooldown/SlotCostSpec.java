package com.aether.common.cooldown;

/**
 * Dense resource-slot cost descriptor evaluated directly against a caller-defined scope {@code S}
 * inside {@link CostTransaction.SlotReservation} with zero boxing or intermediate array allocation.
 */
public interface SlotCostSpec<S> {
    int slot();
    String resourceId();
    double evalAmount(S scope);
}
