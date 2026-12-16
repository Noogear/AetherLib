package com.aether.runtime.tag;

import com.aether.runtime.slot.IndexTable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HierarchicalTagAndSlotTest {

    @Test
    void indexTableMapsNormalizedKeys() {
        IndexTable table = IndexTable.of(List.of("Attack-Speed", "crit_chance", "attack_speed"));
        assertEquals(2, table.size());
        assertEquals(0, table.slotOf("attack_speed"));
        assertEquals(0, table.slotOf("Attack-Speed"));
        assertEquals(1, table.slotOf("crit-chance"));
        assertEquals("attack_speed", table.keyAt(0));
        assertEquals(-1, table.slotOf("unknown"));
    }

    @Test
    void hierarchicalTagPrefixAndContainerBitmaskSemantics() {
        HierarchicalTag frost = HierarchicalTag.of("State.Marked.Frostbite");
        assertEquals("state.marked.frostbite", frost.value());
        assertEquals(List.of("state", "state.marked", "state.marked.frostbite"), frost.hierarchy());
        assertTrue(frost.matches(HierarchicalTag.of("state")));
        assertTrue(frost.matches(HierarchicalTag.of("state.marked")));
        assertFalse(frost.matches(HierarchicalTag.of("state.mark")));
        assertFalse(HierarchicalTag.of("state.marked").matches(frost));
        assertThrows(IllegalArgumentException.class, () -> HierarchicalTag.of("state..bad"));

        TagIndex index = TagIndex.build(List.of(frost, HierarchicalTag.of("state.burn")));
        EntityTagContainer container = new EntityTagContainer(index);
        container.add(frost, 2, 5, 40L, 100L, "test");

        assertTrue(container.hasTagSlot(index.slotOf("state")));
        assertTrue(container.hasTagSlot(index.slotOf("state.marked")));
        assertTrue(container.hasTagSlot(index.slotOf("state.marked.frostbite")));
        assertFalse(container.hasTagSlot(index.slotOf("state.burn")));
        assertEquals(2, container.stacks(frost, 110L));
        assertTrue(container.hasTimedTags());

        assertFalse(container.purgeExpired(139L));
        assertTrue(container.purgeExpired(140L));
        assertFalse(container.hasTagSlot(index.slotOf("state")));
        assertFalse(container.hasTimedTags());
    }
}
