package com.aether.database;

/**
 * Preset SQLite off-heap page cache and mmap memory profiles so multi-plugin servers stay strictly
 * within the <=260 MB combined SQLite off-heap memory SLA (default {@link #STANDARD}: 1W 16MB +
 * 2R 8MB + 64MB mmap).
 */
public enum MemoryProfile {
    /** Minimal footprint: 1 writer (8MB) + 1 reader (4MB) + 32MB mmap (~44MB ceiling). */
    LOW(8192, 4096, 1, 33_554_432L),
    /** Default balanced profile: 1 writer (16MB) + 2 readers (8MB each) + 64MB mmap (~32MB cache + 64MB mmap). */
    STANDARD(16384, 8192, 2, 67_108_864L),
    /** High-throughput single-plugin profile: 1 writer (32MB) + 4 readers (16MB each) + 128MB mmap. */
    HIGH(32768, 16384, 4, 134_217_728L);

    private final int writerCacheKb;
    private final int readerCacheKb;
    private final int readerConnections;
    private final long mmapBytes;

    MemoryProfile(int writerCacheKb, int readerCacheKb, int readerConnections, long mmapBytes) {
        this.writerCacheKb = writerCacheKb;
        this.readerCacheKb = readerCacheKb;
        this.readerConnections = readerConnections;
        this.mmapBytes = mmapBytes;
    }

    public int writerCacheKb() {
        return writerCacheKb;
    }

    public int readerCacheKb() {
        return readerCacheKb;
    }

    public int readerConnections() {
        return readerConnections;
    }

    public long mmapBytes() {
        return mmapBytes;
    }

    public long estimatedOffHeapCacheBytes() {
        return ((long) writerCacheKb + (long) readerCacheKb * readerConnections) * 1024L;
    }

    public static MemoryProfile fromProperty() {
        String raw = System.getProperty("aether.db.sqlite.memoryProfile");
        if (raw == null || raw.isBlank()) {
            return STANDARD;
        }
        try {
            return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return STANDARD;
        }
    }
}
