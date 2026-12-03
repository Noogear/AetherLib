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
    void metadataSchemaHandlesAvatarIndexShift() {
        MetadataSchemaRegistry v214 = new MetadataSchemaRegistry(ServerVersion.V_1_21_4);
        MetadataSchemaRegistry v219 = new MetadataSchemaRegistry(ServerVersion.V_1_21_9);
        assertEquals(17, v214.playerSkinPartsIndex());
        assertEquals(16, v219.playerSkinPartsIndex());
    }

    @Test
    void metadataContainerDirtyTrackingAndOverlayRollback() {
        EntityDataType<String> testType = new EntityDataType<>(null, w -> "", (w, v) -> {});
        MetadataContainer container = new MetadataContainer(new MetadataSchemaRegistry(ServerVersion.V_1_21_4));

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

        List<UUID> near = grid.queryNearby(world, 12.0, 64.0, 12.0, 16.0);
        assertEquals(List.of(p1), near);

        grid.removePlayer(p1);
        assertTrue(grid.queryNearby(world, 12.0, 64.0, 12.0, 16.0).isEmpty());
    }
}
