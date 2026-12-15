package com.aether.packet;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-09 regression test: VirtualEntity dirty flags are volatile and state mutators are synchronized
 * to prevent concurrent races with ShardedEventLoop packet builders.
 */
class VirtualEntityConcurrencyTest {

    @Test
    void dirtyFlagsAreVolatileAndEquipmentMutatorsAreSynchronized() throws Exception {
        for (String flag : new String[]{"equipmentDirty", "attributesDirty", "passengersDirty"}) {
            Field f = VirtualEntity.class.getDeclaredField(flag);
            assertTrue(Modifier.isVolatile(f.getModifiers()), flag + " must be volatile");
        }
        Field dirtyEquipment = VirtualEntity.class.getDeclaredField("dirtyEquipmentSlots");
        assertTrue(java.util.EnumSet.class.isAssignableFrom(dirtyEquipment.getType()),
                "dirtyEquipmentSlots must track changed slots only");
        var clearOverlays = VirtualEntity.class.getMethod("clearEquipmentOverlays");
        assertTrue(Modifier.isSynchronized(clearOverlays.getModifiers()),
                "clearEquipmentOverlays must be synchronized");
    }
}
