package com.aether.runtime;

import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AetherRuntimeTest {

    @Test
    void blockPosChunkKeySerializationAndLoadedChunkRegistry() {
        BlockPos pos = new BlockPos("World", -17, 64, 33);
        assertEquals("world", pos.world());
        assertEquals(-2, pos.chunkX());
        assertEquals(2, pos.chunkZ());

        long packed = pos.packedChunkKey();
        assertEquals(-2, BlockPos.unpackChunkX(packed));
        assertEquals(2, BlockPos.unpackChunkZ(packed));

        String encoded = pos.serialize();
        assertEquals("world,-17,64,33", encoded);
        assertEquals(pos, BlockPos.deserialize(encoded));
        assertEquals(pos, BlockPos.deserialize("World, -17, 64, 33"));

        ChunkKey ck = ChunkKey.of(pos);
        LoadedChunkRegistry reg = new LoadedChunkRegistry();
        assertFalse(reg.isLoaded(pos));
        reg.markLoaded("WORLD", -2, 2);
        assertTrue(reg.isLoaded(ck));
        reg.markUnloaded("world", -2, 2);
        assertFalse(reg.isLoaded(pos));
    }

    @Test
    void onlineOwnerRegistryAndMinecraftVersionComparison() {
        OnlineOwnerRegistry registry = new OnlineOwnerRegistry();
        UUID id = UUID.randomUUID();
        assertFalse(registry.isOnline(id));
        registry.markOnline(id);
        assertTrue(registry.isOnline(id));
        assertEquals(1, registry.onlineCount());
        registry.markOffline(id);
        assertFalse(registry.isOnline(id));

        var v1214 = PaperRuntime.MinecraftVersion.parse("1.21.4");
        var v1218 = PaperRuntime.MinecraftVersion.parse("1.21.8-R0.1-SNAPSHOT");
        var v12111 = PaperRuntime.MinecraftVersion.parse("1.21.11");
        var v261 = PaperRuntime.MinecraftVersion.parse("26.1");
        var v263 = PaperRuntime.MinecraftVersion.parse("26.3.0");
        assertTrue(v1218.compareTo(v1214) > 0);
        assertTrue(v12111.compareTo(v1218) > 0);
        assertTrue(v261.compareTo(v12111) > 0);
        assertTrue(v263.isAtLeast(26, 1, 0));
        assertTrue(v261.isAtLeast(1, 21, 9));
        assertFalse(v1214.isAtLeast(1, 21, 8));
    }
}
