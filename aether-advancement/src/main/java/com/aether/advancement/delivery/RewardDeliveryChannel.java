package com.aether.advancement.delivery;

import java.util.function.Supplier;

@FunctionalInterface
public interface RewardDeliveryChannel {
    /**
     * Return the outcome without running the delivery unless it has been reserved.
     * Any inventory preflight must run before calling the reservation.
     */
    DeliveryResult deliver(DeliveryRequest request, Supplier<Boolean> reserve);
}
