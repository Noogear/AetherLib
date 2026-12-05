package com.aether.runtime.tx;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class TransactionGateTest {
    @Test void expiredPermitCannotReleaseAReplacement() throws InterruptedException {
        var gate = new TransactionGate();
        var original = gate.tryAcquire("sale", "chest", Duration.ofMillis(250)).orElseThrow();
        assertTrue(gate.tryAcquire("sale", "chest", Duration.ofSeconds(1)).isEmpty());
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (original.active() && System.nanoTime() < deadline) Thread.sleep(5);
        assertFalse(original.active());
        try (var next = gate.tryAcquire("sale", "chest", Duration.ofSeconds(1)).orElseThrow()) {
            original.close();
            assertTrue(next.active());
        }
        assertEquals(2, gate.snapshot("sale").acquired());
        assertEquals(1, gate.snapshot("sale").busyRejected());
        assertEquals(1, gate.snapshot("sale").leaseTimeouts());
    }
}
