package com.aether.packet;

import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.injector.ChannelInjector;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.NettyManager;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.settings.PacketEventsSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SpatialVisibilityTrackerTest {

    private static boolean installedStub;

    @BeforeAll
    static void initPacketEventsStub() {
        if (PacketEvents.getAPI() != null) return;
        PacketEventsSettings settings = new PacketEventsSettings().checkForUpdates(false);
        ServerManager serverManager = new ServerManager() {
            @Override public ServerVersion getVersion() { return ServerVersion.V_26_3; }
            @Override public Object getRegistryCacheKey(User user, ClientVersion version) { return ServerVersion.V_26_3; }
        };
        NettyManager nettyManager = new io.github.retrooper.packetevents.netty.NettyManagerImpl();
        PacketEvents.setAPI(new PacketEventsAPI<>() {
            @Override public PacketEventsSettings getSettings() { return settings; }
            @Override public void load() {}
            @Override public boolean isLoaded() { return true; }
            @Override public void init() {}
            @Override public boolean isInitialized() { return true; }
            @Override public void terminate() {}
            @Override public boolean isTerminated() { return false; }
            @Override public Object getPlugin() { return null; }
            @Override public ServerManager getServerManager() { return serverManager; }
            @Override public ProtocolManager getProtocolManager() { return null; }
            @Override public PlayerManager getPlayerManager() { return null; }
            @Override public NettyManager getNettyManager() { return nettyManager; }
            @Override public ChannelInjector getInjector() { return null; }
        });
        installedStub = true;
    }

    @AfterAll
    static void restorePacketEventsStub() {
        if (installedStub) {
            PacketEvents.setAPI(null);
            installedStub = false;
        }
    }

    private record Item(String world, double x, double y, double z, VisibilityMode mode, double radius) {}

    @Test
    void packChunkKeyMatchesPaperBitOrder() {
        long key = SpatialVisibilityTracker.packChunkKey(3, -5);
        long expected = (3L & 0xFFFFFFFFL) | (((long) -5) << 32);
        assertEquals(expected, key);
        assertEquals(key, SpatialVisibilityTracker.packChunkKey(48.5, -65.0));
    }

    @Test
    void chunkOnlyAndNearRadiusWithHysteresisTriggerEnterAndLeave() {
        List<String> events = new ArrayList<>();
        var tracker = new SpatialVisibilityTracker<String, Item>(
                new SpatialVisibilityTracker.Adapter<>() {
                    @Override public String worldName(Item i) { return i.world(); }
                    @Override public double x(Item i) { return i.x(); }
                    @Override public double y(Item i) { return i.y(); }
                    @Override public double z(Item i) { return i.z(); }
                    @Override public VisibilityMode visibilityMode(Item i) { return i.mode(); }
                    @Override public double viewDistance(Item i) { return i.radius(); }
                },
                new SpatialVisibilityTracker.Listener<>() {
                    @Override public void onEnter(String k, Item i, UUID p, User u) { events.add("enter:" + k); }
                    @Override public void onLeave(String k, Item i, UUID p, User u, boolean quit) { events.add("leave:" + k + ":" + quit); }
                }
        );
        tracker.configureVisibility(16.0, 1.0, 4.0);

        UUID pid = UUID.randomUUID();
        UUID worldId = SpatialVisibilityTracker.worldId("world");
        User user = new User(null, null, null, new UserProfile(pid, "tester"));

        Item chunkItem = new Item("world", 32.5, 64.0, -16.5, VisibilityMode.CHUNK_ONLY, 0);
        Item nearItem = new Item("world", 0.0, 64.0, 0.0, VisibilityMode.NEAR_RADIUS, 10.0);
        tracker.register("c1", chunkItem);
        tracker.register("n1", nearItem);

        long ck = SpatialVisibilityTracker.packChunkKey(32.5, -16.5);
        tracker.onChunkChangeWithUser(pid, "world", ck, true, user);
        assertTrue(tracker.isViewer("c1", pid));
        assertEquals(List.of("enter:c1"), events);

        tracker.onPlayerPoseWithUser(new PlayerPose(pid, worldId, "world", 8.0, 64.0, 0.0, 0f, 0f, 0, 1L), user);
        assertTrue(tracker.isViewer("n1", pid));
        assertEquals(List.of("enter:c1", "enter:n1"), events);

        // Within hysteresis (10 + 4 = 14) -> stays visible
        tracker.onPlayerPoseWithUser(new PlayerPose(pid, worldId, "world", 12.0, 64.0, 0.0, 0f, 0f, 0, 2L), user);
        assertTrue(tracker.isViewer("n1", pid));

        // Beyond hysteresis (15 > 14) -> leaves
        tracker.onPlayerPoseWithUser(new PlayerPose(pid, worldId, "world", 15.0, 64.0, 0.0, 0f, 0f, 0, 3L), user);
        assertFalse(tracker.isViewer("n1", pid));

        // Quit removes remaining chunk viewer with playerQuit=true
        tracker.removePlayer(pid);
        assertFalse(tracker.isViewer("c1", pid));
        assertEquals(List.of("enter:c1", "enter:n1", "leave:n1:false", "leave:c1:true"), events);
    }

    @Test
    void worldIdCacheAndNearRadiusReverseIndexAvoidGlobalScan() {
        assertSame(SpatialVisibilityTracker.worldId("World_A"), SpatialVisibilityTracker.worldId("World_A"));
        List<String> events = new ArrayList<>();
        var tracker = new SpatialVisibilityTracker<String, Item>(
                new SpatialVisibilityTracker.Adapter<>() {
                    @Override public String worldName(Item i) { return i.world(); }
                    @Override public double x(Item i) { return i.x(); }
                    @Override public double y(Item i) { return i.y(); }
                    @Override public double z(Item i) { return i.z(); }
                    @Override public VisibilityMode visibilityMode(Item i) { return i.mode(); }
                    @Override public double viewDistance(Item i) { return i.radius(); }
                },
                new SpatialVisibilityTracker.Listener<>() {
                    @Override public void onEnter(String k, Item i, UUID p, User u) { events.add("enter:" + k); }
                    @Override public void onLeave(String k, Item i, UUID p, User u, boolean quit) { events.add("leave:" + k); }
                }
        );
        tracker.configureVisibility(8.0, 1.0, 2.0);
        for (int i = 0; i < 5_000; i++) {
            tracker.register("chunk_" + i, new Item("world", i * 32.0, 64.0, 0.0, VisibilityMode.CHUNK_ONLY, 0));
        }
        tracker.register("near", new Item("world", 2.0, 64.0, 0.0, VisibilityMode.NEAR_RADIUS, 8.0));
        UUID pid = UUID.randomUUID();
        User user = new User(null, null, null, new UserProfile(pid, "p"));
        tracker.onPlayerPoseWithUser(new PlayerPose(pid, SpatialVisibilityTracker.worldId("world"), "world",
                0.0, 64.0, 0.0, 0f, 0f, 0, 1L), user);
        assertTrue(tracker.isViewer("near", pid));
        assertEquals(1, tracker.viewerCount("near"));
        tracker.forEachViewer("near", viewer -> assertSame(user, viewer));
        assertEquals(List.of("enter:near"), events);
        tracker.unregister("near");
        assertEquals(List.of("enter:near", "leave:near"), events);
        tracker.clear();
    }
}
