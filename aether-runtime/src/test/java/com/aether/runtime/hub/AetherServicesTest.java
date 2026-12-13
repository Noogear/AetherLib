package com.aether.runtime.hub;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * §7 SLA test: lock-free {@link AetherServices} facade and {@link AetherServices.ServiceRef}
 * handle missing services safely without touching Bukkit's synchronized ServicesManager when absent.
 */
class AetherServicesTest {

    interface SampleService {}

    @Test
    void findAndWatchHandleAbsentServiceSafely() {
        assertNull(AetherServices.find(SampleService.class));
        AetherServices.ServiceRef<SampleService> ref = AetherServices.watch(SampleService.class);
        assertNull(ref.get());
        assertThrows(IllegalStateException.class, () -> AetherServices.require(SampleService.class));
    }
}
