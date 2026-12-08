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
    void spatialIndexUsesHysteresisAndClearsViewersOnWorldChange() {
        record Node(UUID id, String world) {}
        var events = new java.util.ArrayList<String>();
        var index = new ChunkSpatialVisibilityIndex<>(new ChunkSpatialVisibilityIndex.Adapter<UUID, Node>() {
            @Override public UUID idOf(Node node) { return node.id(); }
            @Override public String worldOf(Node node) { return node.world(); }
            @Override public double xOf(Node node) { return 0; }
            @Override public double yOf(Node node) { return 0; }
            @Override public double zOf(Node node) { return 0; }
            @Override public void onEnterPrimary(Node node, UUID id,
                    com.github.retrooper.packetevents.protocol.player.User user) {
                events.add("enter");
            }
            @Override public void onLeavePrimary(Node node, UUID id,
                    com.github.retrooper.packetevents.protocol.player.User user) {
                events.add("leave");
            }
        });
        index.configure(VisibilityMode.NEAR_RADIUS, 16, 0, 1, 1, 3, 0);
        var node = new Node(UUID.randomUUID(), "world");
        index.register(node);
        UUID player = UUID.randomUUID();
        index.updateViewer(player, "world", 15, 0, 0, null, false);
        index.updateViewer(player, "world", 18, 0, 0, null, false);
        assertEquals(1, index.primaryViewerCount(node.id()));
        index.updateViewer(player, "world", 20, 0, 0, null, false);
        index.updateViewer(player, "world", 17, 0, 0, null, false);
        assertFalse(index.hasPrimaryViewers(node.id()));
        index.updateViewer(player, "world", 15, 0, 0, null, false);
        index.updateViewer(player, "other", 15, 0, 0, null, false);
        assertEquals(List.of("enter", "leave", "enter", "leave"), events);
    }

    @Test
    void chunkOnlyVisibilityDoesNotNeedPositionAndIgnoresDistance() {
        var index = new ChunkSpatialVisibilityIndex<>(new ChunkSpatialVisibilityIndex.Adapter<UUID, UUID>() {
            @Override public UUID idOf(UUID node) { return node; }
            @Override public String worldOf(UUID node) { return "world"; }
            @Override public double xOf(UUID node) { return 0; }
            @Override public double yOf(UUID node) { return 0; }
            @Override public double zOf(UUID node) { return 0; }
            @Override public void onEnterPrimary(UUID node, UUID id,
                    com.github.retrooper.packetevents.protocol.player.User user) {}
            @Override public void onLeavePrimary(UUID node, UUID id,
                    com.github.retrooper.packetevents.protocol.player.User user) {}
        });
        index.configure(VisibilityMode.CHUNK_ONLY, 32, 0, 1, 0, 0, 0);
        UUID node = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        index.register(node);
        index.onChunk(player, "world", 0, true);
        assertEquals(1, index.primaryViewerCount(node));
        index.updateViewer(player, "world", 256, 64, 256, null, false);
        assertEquals(1, index.primaryViewerCount(node));
        index.onChunk(player, "world", 0, false);
        assertEquals(0, index.primaryViewerCount(node));
    }

    @Test
    void eulerRotationUsesNormalizedYxzHamiltonProduct() {
        var q = new org.joml.Quaternionf().rotationYXZ(
                (float) Math.toRadians(90), (float) Math.toRadians(90), (float) Math.toRadians(90));
        assertArrayEquals(new float[] {0.70710677f, 0, 0, 0.70710677f}, new float[] {q.x, q.y, q.z, q.w}, 0.0001f);
    }
}
