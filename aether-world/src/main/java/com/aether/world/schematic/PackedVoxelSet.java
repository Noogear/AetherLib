package com.aether.world.schematic;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;

/**
 * Compact primitive-array voxel container storing coordinates as bit-packed {@code long[]}
 * (21-bit signed dx, 21-bit signed dz, 22-bit signed dy — covering +/-1,048,575 blocks per axis)
 * and palette indices as {@code short[]} (with optional {@code int[]} overflow for palettes > 32,767).
 *
 * <p>A 1,000,000-block schematic occupies just 2 primitive array objects (~10 MB total) instead of
 * ~2,000,000 boxed {@code Voxel}/{@code PlacedVoxel} objects (~96+ MB).
 */
public final class PackedVoxelSet {

    public static final PackedVoxelSet EMPTY = new PackedVoxelSet(new long[0], new short[0], null, 0);

    private static final int X_BITS = 21;
    private static final int Z_BITS = 21;
    private static final int Y_BITS = 22;
    private static final long X_MASK = (1L << X_BITS) - 1L;
    private static final long Z_MASK = (1L << Z_BITS) - 1L;
    private static final long Y_MASK = (1L << Y_BITS) - 1L;
    private static final int Z_SHIFT = X_BITS;
    private static final int Y_SHIFT = X_BITS + Z_BITS;

    private final long[] packedCoords;
    private final short[] paletteShorts;
    private final int[] paletteInts;
    private final int size;

    private PackedVoxelSet(long[] packedCoords, short[] paletteShorts, int[] paletteInts, int size) {
        this.packedCoords = packedCoords;
        this.paletteShorts = paletteShorts;
        this.paletteInts = paletteInts;
        this.size = size;
    }

    public static long packCoord(int x, int y, int z) {
        return (((long) y & Y_MASK) << Y_SHIFT)
                | (((long) z & Z_MASK) << Z_SHIFT)
                | ((long) x & X_MASK);
    }

    public static int unpackX(long packed) {
        return (int) ((packed << (64 - X_BITS)) >> (64 - X_BITS));
    }

    public static int unpackZ(long packed) {
        return (int) ((packed << (64 - Z_SHIFT - Z_BITS)) >> (64 - Z_BITS));
    }

    public static int unpackY(long packed) {
        return (int) (packed >> Y_SHIFT);
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public long packedCoord(int index) {
        return packedCoords[index];
    }

    public int dx(int index) {
        return unpackX(packedCoords[index]);
    }

    public int dy(int index) {
        return unpackY(packedCoords[index]);
    }

    public int dz(int index) {
        return unpackZ(packedCoords[index]);
    }

    public int paletteIndex(int index) {
        return paletteInts != null ? paletteInts[index] : (paletteShorts[index] & 0xFFFF);
    }

    /** Number of backing primitive array objects owned by this voxel volume (always <= 2). */
    public int backingArrayCount() {
        if (size == 0) return 0;
        return 2;
    }

    public List<SpongeSchematicCodec.Voxel> asVoxelList(String[] palette) {
        if (size == 0) {
            return List.of();
        }
        return new VoxelListView(this, palette);
    }

    public static final class Builder {
        private long[] coords;
        private short[] shorts;
        private int[] ints;
        private int size;

        public Builder(int initialCapacity, boolean widePalette) {
            int cap = Math.max(16, initialCapacity);
            this.coords = new long[cap];
            if (widePalette) {
                this.ints = new int[cap];
            } else {
                this.shorts = new short[cap];
            }
        }

        public void add(int dx, int dy, int dz, int paletteIndex) {
            int idx = size;
            if (idx == coords.length) {
                int nextCap = coords.length + (coords.length >> 1) + 16;
                coords = Arrays.copyOf(coords, nextCap);
                if (ints != null) {
                    ints = Arrays.copyOf(ints, nextCap);
                } else {
                    shorts = Arrays.copyOf(shorts, nextCap);
                }
            }
            coords[idx] = packCoord(dx, dy, dz);
            if (ints != null) {
                ints[idx] = paletteIndex;
            } else {
                shorts[idx] = (short) paletteIndex;
            }
            size = idx + 1;
        }

        public PackedVoxelSet build() {
            if (size == 0) {
                return EMPTY;
            }
            long[] finalCoords = (size == coords.length) ? coords : Arrays.copyOf(coords, size);
            if (ints != null) {
                int[] finalInts = (size == ints.length) ? ints : Arrays.copyOf(ints, size);
                return new PackedVoxelSet(finalCoords, null, finalInts, size);
            }
            short[] finalShorts = (size == shorts.length) ? shorts : Arrays.copyOf(shorts, size);
            return new PackedVoxelSet(finalCoords, finalShorts, null, size);
        }
    }

    private static final class VoxelListView extends AbstractList<SpongeSchematicCodec.Voxel> implements RandomAccess {
        private final PackedVoxelSet set;
        private final String[] palette;

        VoxelListView(PackedVoxelSet set, String[] palette) {
            this.set = set;
            this.palette = palette;
        }

        @Override
        public SpongeSchematicCodec.Voxel get(int index) {
            if (index < 0 || index >= set.size) {
                throw new IndexOutOfBoundsException(index);
            }
            long packed = set.packedCoords[index];
            int pal = set.paletteIndex(index);
            return new SpongeSchematicCodec.Voxel(unpackX(packed), unpackY(packed), unpackZ(packed), palette[pal]);
        }

        @Override
        public int size() {
            return set.size;
        }
    }
}
