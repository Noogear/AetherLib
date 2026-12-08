package com.aether.world;

import com.aether.world.api.ChunkWipeOptions;
import com.aether.world.schematic.SpongeSchematicCodec;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.InternalAPIBridge;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.block.BlockState;
import org.bukkit.block.Biome;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.mockito.MockedStatic;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldEngineTest {
    @BeforeAll
    static void initializeBiomeConstants() throws ClassNotFoundException {
        try (MockedStatic<InternalAPIBridge> bridge = mockStatic(InternalAPIBridge.class);
             MockedStatic<RegistryAccess> registries = mockStatic(RegistryAccess.class)) {
            bridge.when(InternalAPIBridge::get).thenReturn(mock(InternalAPIBridge.class));
            var access = mock(RegistryAccess.class, invocation -> java.lang.reflect.Proxy.newProxyInstance(
                    Registry.class.getClassLoader(), new Class<?>[]{Registry.class}, (_, _, _) -> null));
            registries.when(RegistryAccess::registryAccess).thenReturn(access);
            Class.forName(Biome.class.getName());
        }
    }

    @Test
    void automaticModeFallsBackWhenServerIsNotRunning() {
        var engine = new AetherWorldEngine(null, Runnable::run, config(WorldEngineConfig.Mode.AUTO));
        assertEquals("paper-api", engine.engineId());
        assertEquals("API fallback", engine.diagnostics().capabilities().get("CORE_CHUNK"));
        assertEquals("API fallback", engine.diagnostics().capabilities().get("FAST_WIPE"));
    }

    @Test
    void wipeClearsContainersEntitiesAndChunkDataAndReleasesColdChunks() {
        var engine = new AetherWorldEngine(null, Runnable::run, config(WorldEngineConfig.Mode.COMPATIBLE));
        World world = mock(World.class);
        Chunk chunk = mock(Chunk.class);
        Container container = mock(Container.class);
        Inventory inventory = mock(Inventory.class);
        Entity item = mock(Entity.class);
        Player player = mock(Player.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        NamespacedKey discard = new NamespacedKey("old", "value");
        NamespacedKey keep = new NamespacedKey("keep", "value");
        ChunkSnapshot snapshot = mock(ChunkSnapshot.class);
        when(world.getMaxHeight()).thenReturn(16);
        when(world.getChunkAtAsync(0, 0, false)).thenReturn(CompletableFuture.completedFuture(chunk));
        when(chunk.getTileEntities(false)).thenReturn(new BlockState[]{container});
        when(container.getInventory()).thenReturn(inventory);
        when(chunk.getEntities()).thenReturn(new Entity[]{item, player});
        when(chunk.getChunkSnapshot(false, false, false)).thenReturn(snapshot);
        when(snapshot.isSectionEmpty(0)).thenReturn(true);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(data.getKeys()).thenReturn(Set.of(discard, keep));

        engine.clearRegion(world, 0, 15, 0, 15, new ChunkWipeOptions(List.of(0L), null, true)).join();

        verify(inventory).clear();
        verify(item, times(2)).remove();
        verify(player, never()).remove();
        verify(data).remove(discard);
        verify(data, never()).remove(keep);
        verify(world).unloadChunkRequest(0, 0);
        verify(chunk, never()).getBlock(anyInt(), anyInt(), anyInt());
    }

    @Test
    @SuppressWarnings("deprecation")
    void compatibleWipeCanResetBiomeCellsInEmptySections() {
        var engine = new AetherWorldEngine(null, Runnable::run, config(WorldEngineConfig.Mode.COMPATIBLE));
        var access = mock(RegistryAccess.class, invocation -> java.lang.reflect.Proxy.newProxyInstance(
                Registry.class.getClassLoader(), new Class<?>[]{Registry.class}, (self, method, args) -> null));
        UnsafeValues unsafe = mock(UnsafeValues.class);
        try (var registries = mockStatic(RegistryAccess.class);
             var bukkit = mockStatic(Bukkit.class)) {
            registries.when(RegistryAccess::registryAccess).thenReturn(access);
            bukkit.when(Bukkit::getUnsafe).thenReturn(unsafe);
            Biome biome = mock(Biome.class);
            World world = mock(World.class);
            Chunk chunk = mock(Chunk.class);
            ChunkSnapshot snapshot = mock(ChunkSnapshot.class);
            when(world.getMinHeight()).thenReturn(-16);
            when(world.getChunkAtAsync(0, 0, false)).thenReturn(CompletableFuture.completedFuture(chunk));
            when(chunk.getTileEntities(false)).thenReturn(new BlockState[0]);
            when(chunk.getEntities()).thenReturn(new Entity[0]);
            when(chunk.getChunkSnapshot(false, false, false)).thenReturn(snapshot);
            when(chunk.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
            when(snapshot.isSectionEmpty(0)).thenReturn(true);

            engine.clearRegion(world, 0, 15, 0, 15, new ChunkWipeOptions(List.of(0L), biome, false)).join();

            verify(world, times(64)).setBiome(anyInt(), anyInt(), anyInt(), eq(biome));
            verify(world).setBiome(12, -4, 12, biome);
            verify(world, never()).unloadChunkRequest(anyInt(), anyInt());
        }
    }

    @Test
    void schematicRotationAndClippingIsolateTheRetainedPalette(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("structure.schem");
        SpongeSchematicCodec.writeSpongeV3(file, 2, 1, 1, 0, 0, 0,
                Map.of("minecraft:stone", 0, "minecraft:dirt", 1), new byte[]{0, 1},
                List.of(), List.of(), null, null, null);
        var engine = new AetherWorldEngine(null, Runnable::run, config(WorldEngineConfig.Mode.COMPATIBLE));
        World world = mock(World.class);
        when(world.getMaxHeight()).thenReturn(256);
        var bounds = new SchematicPasteOptions.ClipBounds(0, 15, 0, 255, 8, 8);
        var options = new SchematicPasteOptions(true, false, false, 90, bounds, Map.of());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.createBlockData("minecraft:stone")).thenThrow(IllegalArgumentException.class);
            engine.paste(file, world, 3, 70, 8, options).join();
            bukkit.verify(() -> Bukkit.createBlockData("minecraft:stone"));
            bukkit.verify(() -> Bukkit.createBlockData("minecraft:dirt"), never());
        }
    }

    private static WorldEngineConfig config(WorldEngineConfig.Mode mode) {
        return new WorldEngineConfig(mode, 6, 8, 8, 6, 16, true, Set.of("keep"));
    }
}
