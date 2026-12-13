package com.aether.advancement.delivery;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryRouterTest {
    @Test
    void overflowAndManualClaimDeferWithoutReserving() {
        var attempts = new AtomicInteger();
        var reservations = new AtomicInteger();
        var router = new DeliveryRouter((request, reserve) -> {
            attempts.incrementAndGet();
            return DeliveryResult.OVERFLOW;
        });
        java.util.function.Supplier<Boolean> reserve = () -> reservations.incrementAndGet() == 1;
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("auto", "claim_box", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("claim", "claim_box", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("mail", "mail", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("mail", "mail", true, null, reserve));
        assertEquals(2, attempts.get());
        assertEquals(0, reservations.get());
    }

    @Test
    void replacedClaimBoxReceivesAutoOverflowButNotPassiveClaimMode() {
        var claimBoxCalls = new AtomicInteger();
        var reservations = new AtomicInteger();
        var router = new DeliveryRouter((request, reserve) -> DeliveryResult.OVERFLOW);
        router.replace("claim_box", (request, reserve) -> {
            claimBoxCalls.incrementAndGet();
            return reserve.get() ? DeliveryResult.QUEUED_CLAIM_BOX : DeliveryResult.FAILED;
        });
        java.util.function.Supplier<Boolean> reserve = () -> reservations.incrementAndGet() == 1;

        // Passive claim mode must NOT hit external claim_box or reserve
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("claim", "claim_box", false, null, reserve));
        assertEquals(0, claimBoxCalls.get());
        assertEquals(0, reservations.get());

        // Auto overflow hits replaced claim_box and reserves
        assertEquals(DeliveryResult.QUEUED_CLAIM_BOX, router.route("auto", "claim_box", false, null, reserve));
        assertEquals(1, claimBoxCalls.get());
        assertEquals(1, reservations.get());
    }
}
