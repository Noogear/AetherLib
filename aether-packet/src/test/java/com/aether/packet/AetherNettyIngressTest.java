package com.aether.packet;

import com.aether.runtime.PlayerVisibility;
import com.aether.runtime.hub.AetherServiceHub;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.Action;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate.PlayerInfo;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AetherNettyIngressTest {

    @Test
    void ingressUsesNormalPriorityAndTracksLayer3TabVisibility() {
        PluginManager pm = (PluginManager) Proxy.newProxyInstance(
                PluginManager.class.getClassLoader(),
                new Class<?>[]{PluginManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isPluginEnabled" -> false;
                    default -> null;
                }
        );
        Server server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPluginManager" -> pm;
                    case "getOnlinePlayers" -> List.of();
                    default -> null;
                }
        );
        Plugin owner = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getServer" -> server;
                    case "isEnabled" -> true;
                    case "getName" -> "TestPlugin";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "TestPlugin";
                    default -> null;
                }
        );

        SpatialVisibilityTrackerTest.initPacketEventsStub();
        try {
            AetherNettyIngress ingress = AetherNettyIngress.sharedOrLocal(owner);
            assertEquals(PacketListenerPriority.NORMAL, ingress.getPriority());

            UUID viewerId = UUID.randomUUID();
            UUID targetId = UUID.randomUUID();
            assertTrue(PlayerVisibility.canSeeAsync(viewerId, targetId));

            ingress.handleTabRemove(viewerId, new WrapperPlayServerPlayerInfoRemove(targetId));
            assertFalse(PlayerVisibility.canSeeAsync(viewerId, targetId));

            // UPDATE_LATENCY alone must not unhide target
            ingress.handleTabUpdate(viewerId, new WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(Action.UPDATE_LATENCY), List.of(new PlayerInfo(new UserProfile(targetId, "Admin")))));
            assertFalse(PlayerVisibility.canSeeAsync(viewerId, targetId));

            // ADD_PLAYER restores visibility
            ingress.handleTabUpdate(viewerId, new WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(Action.ADD_PLAYER), List.of(new PlayerInfo(new UserProfile(targetId, "Admin")))));
            assertTrue(PlayerVisibility.canSeeAsync(viewerId, targetId));
        } finally {
            AetherServiceHub.closePluginScope(owner);
            SpatialVisibilityTrackerTest.restorePacketEventsStub();
        }
    }
}
