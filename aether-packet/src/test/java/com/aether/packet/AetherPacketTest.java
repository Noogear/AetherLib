package com.aether.packet;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AetherPacketTest {

    @Test
    void entityIdAllocatorWrapsCleanly() {
        EntityIdAllocator alloc = new EntityIdAllocator(100, 102);
        assertEquals(100, alloc.nextEntityId());
        assertEquals(101, alloc.nextEntityId());
        assertEquals(102, alloc.nextEntityId());
        assertEquals(100, alloc.nextEntityId());
    }

    @Test
    void defaultEntityIdAllocatorsShareNonCollidingIds() {
        EntityIdAllocator first = new EntityIdAllocator();
        EntityIdAllocator second = new EntityIdAllocator();
        int id1 = first.nextEntityId();
        int id2 = second.nextEntityId();
        assertNotEquals(id1, id2);
    }

    @Test
    void metadataSchemaUsesNativeMannequinIndices() {
        var schema = new MetadataSchemaRegistry(ServerVersion.V_26_3);
        assertEquals(16, schema.playerSkinPartsIndex());
        assertEquals(15, schema.playerMainHandIndex());
        assertEquals(17, MetadataSchemaRegistry.MANNEQUIN_PROFILE);
    }

    @Test
    void metadataContainerDirtyTrackingAndOverlayRollback() {
        EntityDataType<String> testType = new EntityDataType<>(null, w -> "", (w, v) -> {});
        MetadataContainer container = new MetadataContainer(new MetadataSchemaRegistry(ServerVersion.V_26_3));

        container.set(2, testType, "base_name");
        assertTrue(container.hasDirty());
        assertEquals(1, container.drainDirty().size());
        assertFalse(container.hasDirty());

        // Setting same value should not mark dirty
        container.set(2, testType, "base_name");
        assertFalse(container.hasDirty());

        // Overlay override & rollback
        container.beginOverlay();
        container.set(2, testType, "talk_bubble");
        container.endOverlay();
        assertTrue(container.hasDirty());
        List<EntityData<?>> overlayDirty = container.drainDirty();
        assertEquals(1, overlayDirty.size());
        assertEquals("talk_bubble", overlayDirty.getFirst().getValue());

        container.clearOverlays();
        List<EntityData<?>> restored = container.drainDirty();
        assertEquals(1, restored.size());
        assertEquals("base_name", restored.getFirst().getValue());
    }

    @Test
    void worldSpatialGridQueriesNearbyAndRemoves() {
        WorldSpatialGrid grid = new WorldSpatialGrid();
        UUID world = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        grid.updatePlayer(p1, world, 10.0, 64.0, 10.0);
        grid.updatePlayer(p2, world, 100.0, 64.0, 100.0);
        assertEquals(2, grid.trackedPlayerCount());
        long topoBeforeIntraChunk = grid.topologyVersion();
        grid.updatePlayer(p1, world, 11.5, 64.0, 11.5);
        assertEquals(topoBeforeIntraChunk, grid.topologyVersion());

        List<UUID> near = grid.queryNearby(world, 12.0, 64.0, 12.0, 16.0);
        assertEquals(List.of(p1), near);

        grid.updatePlayer(p1, world, 40.0, 64.0, 40.0);
        assertTrue(grid.topologyVersion() > topoBeforeIntraChunk);
        assertTrue(grid.queryNearby(world, 12.0, 64.0, 12.0, 16.0).isEmpty());
        assertEquals(List.of(p1), grid.queryNearby(world, 40.0, 64.0, 40.0, 4.0));

        grid.removePlayer(p1);
        assertTrue(grid.queryNearby(world, 40.0, 64.0, 40.0, 16.0).isEmpty());
    }

    @Test
    void spatialGridTracksWorldTransitionsAndRemovesViewersCleanly() {
        WorldSpatialGrid grid = new WorldSpatialGrid();
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        UUID player = UUID.randomUUID();

        grid.updatePlayer(player, worldA, 15.0, 0.0, 0.0);
        assertEquals(List.of(player), grid.queryNearby(worldA, 0.0, 0.0, 0.0, 16.0));
        assertTrue(grid.queryNearby(worldB, 0.0, 0.0, 0.0, 16.0).isEmpty());

        grid.updatePlayer(player, worldB, 15.0, 0.0, 0.0);
        assertTrue(grid.queryNearby(worldA, 0.0, 0.0, 0.0, 16.0).isEmpty());
        assertEquals(List.of(player), grid.queryNearby(worldB, 0.0, 0.0, 0.0, 16.0));

        grid.removePlayer(player);
        assertTrue(grid.queryNearby(worldB, 0.0, 0.0, 0.0, 16.0).isEmpty());
    }

    @Test
    void hologramViewControllerSeparatesStaticAndDynamicLifecycles() {
        try (var controller = new com.aether.hologram.HologramViewController()) {
            var text = new com.aether.hologram.TextHologram(
                    "test:static", controller.manager().allocateEntityId(),
                    "world", 0.5, 64.0, 0.5,
                    com.aether.hologram.HologramDisplayOptions.DEFAULT,
                    net.kyori.adventure.text.Component.text("hello")
            );
            controller.registerStatic(text);
            assertEquals(1, controller.size());
            assertEquals(0, controller.dynamicCount());

            var dyn = new com.aether.hologram.TextHologram(
                    "test:dyn", controller.manager().allocateEntityId(),
                    "world", 1.5, 64.0, 1.5,
                    com.aether.hologram.HologramDisplayOptions.DEFAULT,
                    net.kyori.adventure.text.Component.text("tick")
            );
            controller.registerDynamic(dyn, _ -> {});
            assertEquals(2, controller.size());
            assertEquals(1, controller.dynamicCount());

            controller.unregisterByPrefix("test:");
            assertEquals(0, controller.size());
            assertEquals(0, controller.dynamicCount());
        }
    }

    @Test
    void eulerRotationUsesNormalizedYxzHamiltonProduct() {
        var q = new org.joml.Quaternionf().rotationYXZ(
                (float) Math.toRadians(90), (float) Math.toRadians(90), (float) Math.toRadians(90));
        assertArrayEquals(new float[] {0.70710677f, 0, 0, 0.70710677f}, new float[] {q.x, q.y, q.z, q.w}, 0.0001f);
    }
}
