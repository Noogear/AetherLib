package com.aether.runtime;

import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerHideEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShowEntityEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerVisibilityTest {

    @Test
    void layer1MetadataAndSpectatorDetection() {
        Player normal = fakePlayer(UUID.randomUUID(), GameMode.SURVIVAL, false, Set.of());
        Player vanished = fakePlayer(UUID.randomUUID(), GameMode.SURVIVAL, true, Set.of());
        Player spectator = fakePlayer(UUID.randomUUID(), GameMode.SPECTATOR, false, Set.of());

        assertFalse(PlayerVisibility.isVanished(normal));
        assertTrue(PlayerVisibility.isPubliclyVisible(normal));

        assertTrue(PlayerVisibility.isVanished(vanished));
        assertFalse(PlayerVisibility.isPubliclyVisible(vanished));

        assertFalse(PlayerVisibility.isVanished(spectator));
        assertFalse(PlayerVisibility.isPubliclyVisible(spectator));
    }

    @Test
    void layer2HideShowAndLayer3TabHiddenAndQuitCleanup() {
        UUID viewerId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Player viewer = fakePlayer(viewerId, GameMode.SURVIVAL, false, Set.of());
        Player target = fakePlayer(targetId, GameMode.SURVIVAL, false, Set.of());
        CommandSender console = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class},
                (_, method, _) -> "getName".equals(method.getName()) ? "CONSOLE" : null
        );

        assertTrue(PlayerVisibility.canSee(console, target));
        assertTrue(PlayerVisibility.canSee(viewer, viewer));
        assertTrue(PlayerVisibility.canSee(viewer, target));

        try (var vis = new PlayerVisibility()) {
            // L2 hide/show events
            vis.onHideEntity(new PlayerHideEntityEvent(viewer, target));
            assertTrue(vis.isHiddenCached(viewerId, targetId));
            vis.onShowEntity(new PlayerShowEntityEvent(viewer, target));
            assertFalse(vis.isHiddenCached(viewerId, targetId));

            // L3 tab remove/add denylist
            vis.setTabHidden(viewerId, targetId, true);
            assertTrue(vis.isHiddenCached(viewerId, targetId));
            vis.setTabHidden(viewerId, targetId, false);
            assertFalse(vis.isHiddenCached(viewerId, targetId));

            // Quit cleans both viewer and target entries
            vis.setTabHidden(viewerId, targetId, true);
            vis.onQuit(new PlayerQuitEvent(target, (net.kyori.adventure.text.Component) null, PlayerQuitEvent.QuitReason.DISCONNECTED));
            assertFalse(vis.isHiddenCached(viewerId, targetId));
        }

        // Stateless fallback respects live viewer.canSee(target)
        Player hidingViewer = fakePlayer(UUID.randomUUID(), GameMode.SURVIVAL, false, Set.of(targetId));
        assertFalse(PlayerVisibility.canSee(hidingViewer, target));
    }

    @SuppressWarnings("deprecation") // Verifies L1 Bukkit "vanished" metadata interop
    private static Player fakePlayer(UUID uuid, GameMode mode, boolean vanishedMeta, Set<UUID> hiddenIds) {
        var metaVal = Proxy.newProxyInstance(
                org.bukkit.metadata.MetadataValue.class.getClassLoader(),
                new Class<?>[]{org.bukkit.metadata.MetadataValue.class},
                (_, method, _) -> "asBoolean".equals(method.getName()) ? true : null
        );
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getGameMode" -> mode;
                    case "hasMetadata" -> vanishedMeta && "vanished".equals(args[0]);
                    case "getMetadata" -> (vanishedMeta && "vanished".equals(args[0])) ? List.of(metaVal) : List.of();
                    case "canSee" -> args != null && args.length == 1 && args[0] instanceof Player target
                            && !hiddenIds.contains(target.getUniqueId());
                    case "hashCode" -> uuid.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> null;
                }
        );
    }
}
