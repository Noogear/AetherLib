package com.aether.runtime.spatial;

import java.util.UUID;

public record PlayerPose(UUID playerId, UUID worldId, String worldKey,
                         double x, double y, double z, float yaw, float pitch, int flags, long seq) {
    public static final int FLAG_ON_GROUND = 1;
    public static final int FLAG_VEHICLE = 2;
    public static final int FLAG_TELEPORT = 4;
    public static final int FLAG_WORLD_CHANGE = 8;
    public static final int FLAG_AUTHORITATIVE = 16;
    public static final int FLAG_SERVER_SAMPLE = 32;

    public int blockX() { return (int) Math.floor(x); }
    public int blockY() { return (int) Math.floor(y); }
    public int blockZ() { return (int) Math.floor(z); }
    public int chunkX() { return blockX() >> 4; }
    public int chunkZ() { return blockZ() >> 4; }
    public long chunkKey() { return (chunkX() & 0xffffffffL) | ((long) chunkZ() << 32); }

    public boolean authoritative() { return (flags & FLAG_AUTHORITATIVE) != 0; }
}
