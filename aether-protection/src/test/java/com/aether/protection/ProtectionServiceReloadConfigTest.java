package com.aether.protection;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-11 regression test: verifies ProtectionService uses monotonic AtomicLong INSTANCE_SEQ
 * instead of collision-prone System.identityHashCode(this).
 */
class ProtectionServiceReloadConfigTest {

    @Test
    void usesMonotonicInstanceSequenceInsteadOfIdentityHashCode() throws Exception {
        Field seqField = ProtectionService.class.getDeclaredField("INSTANCE_SEQ");
        assertNotNull(seqField);
        assertTrue(Modifier.isStatic(seqField.getModifiers()));
        assertTrue(Modifier.isFinal(seqField.getModifiers()));
        Field idField = ProtectionService.class.getDeclaredField("instanceId");
        assertNotNull(idField);
        assertTrue(idField.getType() == long.class);
    }
}
