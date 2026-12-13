package com.aether.world.schematic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §7 SLA benchmark test: 1,000,000 blocks stored in {@link PackedVoxelSet} occupies <= 4 primitive
 * arrays (exact: 2 arrays — long[] coords + short[] palette) and preserves exact coordinates & palette.
 */
class SchematicVolumeMemoryTest {

    @Test
    void oneMillionBlocksStoredInTwoPrimitiveArrays() {
        int count = 1_000_000;
        PackedVoxelSet.Builder builder = new PackedVoxelSet.Builder(count, false);
        for (int i = 0; i < count; i++) {
            int x = (i % 100) - 50;
            int z = ((i / 100) % 100) - 50;
            int y = (i / 10_000) - 20;
            int pal = i & 0xFF;
            builder.add(x, y, z, pal);
        }
        PackedVoxelSet set = builder.build();
        assertEquals(count, set.size());
        assertTrue(set.backingArrayCount() <= 4, "Backing primitive array count must be <= 4");
        assertEquals(2, set.backingArrayCount(), "Expected exact 2 primitive arrays (long[] + short[])");

        // Spot-check boundary & negative coordinates
        for (int idx : new int[]{0, 1, 54321, 500_000, count - 1}) {
            int expectedX = (idx % 100) - 50;
            int expectedZ = ((idx / 100) % 100) - 50;
            int expectedY = (idx / 10_000) - 20;
            int expectedPal = idx & 0xFF;
            assertEquals(expectedX, set.dx(idx));
            assertEquals(expectedY, set.dy(idx));
            assertEquals(expectedZ, set.dz(idx));
            assertEquals(expectedPal, set.paletteIndex(idx));
        }
    }
}
