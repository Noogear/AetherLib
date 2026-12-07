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
        float[] rotation = com.aether.common.math.QuaternionMath.fromEulerDeg(90, 90, 90);
        assertArrayEquals(new float[] {0.70710677f, 0, 0, 0.70710677f}, rotation, 0.0001f);
    }

    @Test
    void metadataWriterDefaultDisplayMethodsRemainBackwardCompatible() {
        float[] captured = new float[4];
        MetadataWriter minimal = new MetadataWriter() {
            @Override public void setInvisible(boolean invisible) {}
            @Override public void setSilent(boolean silent) {}
            @Override public void setNoGravity(boolean noGravity) {}
            @Override public void setGlowing(boolean glowing) {}
            @Override public void setOnFire(boolean onFire) {}
            @Override public void setPose(com.github.retrooper.packetevents.protocol.entity.pose.EntityPose pose) {}
            @Override public void setCustomName(net.kyori.adventure.text.Component name) {}
            @Override public void setCustomNameVisible(boolean visible) {}
            @Override public void setBaby(boolean baby) {}
            @Override public void setTamed(boolean tamed) {}
            @Override public void setSitting(boolean sitting) {}
            @Override public void setAggressive(boolean aggressive) {}
            @Override public void setArmorStandFlags(boolean small, boolean arms, boolean noBasePlate, boolean marker) {}
            @Override public void setArmorStandHeadRotation(float x, float y, float z) {}
            @Override public void setArmorStandBodyRotation(float x, float y, float z) {}
            @Override public void setArmorStandLeftArmRotation(float x, float y, float z) {}
            @Override public void setArmorStandRightArmRotation(float x, float y, float z) {}
            @Override public void setArmorStandLeftLegRotation(float x, float y, float z) {}
            @Override public void setArmorStandRightLegRotation(float x, float y, float z) {}
            @Override public void setPlayerSkinParts(byte mask) {}
            @Override public void setDisplayScale(float x, float y, float z) {}
            @Override public void setDisplayTranslation(float x, float y, float z) {}
            @Override public void setDisplayLeftRotation(float x, float y, float z, float w) {
                captured[0] = x; captured[1] = y; captured[2] = z; captured[3] = w;
            }
            @Override public void setTextDisplayText(net.kyori.adventure.text.Component text) {}
            @Override public void setTextDisplayStyle(int lineWidth, int backgroundColor, byte opacity, boolean shadow, boolean seeThrough) {}
            @Override public void setInteractionSize(float width, float height, boolean responsive) {}
            @Override public void setSlimeSize(int size) {}
            @Override public void setArmadilloState(String stateName) {}
            @Override public void setCustomRaw(int index, com.github.retrooper.packetevents.protocol.entity.data.EntityDataType<?> type, Object value) {}
        };
        minimal.setDisplayLeftRotationEulerDeg(90, 90, 90);
        assertArrayEquals(new float[] {0.70710677f, 0, 0, 0.70710677f}, captured, 0.0001f);
        minimal.setDisplayBrightness(15 << 20);
        minimal.setDisplayViewRange(1.0f);
    }
}
