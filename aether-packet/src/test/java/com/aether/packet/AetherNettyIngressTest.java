package com.aether.packet;

import com.aether.runtime.hub.AetherServiceHub;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AetherNettyIngressTest {

    @Test
    void ingressUsesNormalPriorityToPreemptAntiCheatFalsePositives() {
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

        try {
            AetherNettyIngress ingress = AetherNettyIngress.sharedOrLocal(owner);
            assertEquals(PacketListenerPriority.NORMAL, ingress.getPriority());
        } finally {
            AetherServiceHub.closePluginScope(owner);
        }
    }
}
