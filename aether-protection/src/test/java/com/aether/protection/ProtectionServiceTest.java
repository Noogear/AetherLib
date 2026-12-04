package com.aether.protection;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ProtectionServiceTest {

    private final List<RegisteredListener> registeredBreak = new ArrayList<>();
    private final List<RegisteredListener> registeredPlace = new ArrayList<>();
    private final List<RegisteredListener> registeredInteract = new ArrayList<>();
    private final List<RegisteredListener> registeredLifecycle = new ArrayList<>();

    @AfterEach
    void cleanupHandlers() {
        for (RegisteredListener rl : registeredBreak) {
            BlockBreakEvent.getHandlerList().unregister(rl);
        }
        for (RegisteredListener rl : registeredPlace) {
            BlockPlaceEvent.getHandlerList().unregister(rl);
        }
        for (RegisteredListener rl : registeredInteract) {
            PlayerInteractEvent.getHandlerList().unregister(rl);
        }
        for (RegisteredListener rl : registeredLifecycle) {
            ProtectionProbeCheckEvent.getHandlerList().unregister(rl);
        }
        registeredBreak.clear();
        registeredPlace.clear();
        registeredInteract.clear();
        registeredLifecycle.clear();
    }

    @Test
    void breakProbeDisablesDropsAndExpAndTagsProbeEvent() {
        Plugin host = pluginProxy("HostPlugin", true);
        Plugin claim = pluginProxy("Dominion", true);
        ProtectionService service = newService(host, new AtomicLong(1_000L));

        List<Event> seen = new ArrayList<>();
        register(BlockBreakEvent.getHandlerList(), registeredBreak, claim, EventPriority.NORMAL, false, event -> {
            seen.add(event);
            BlockBreakEvent bbe = (BlockBreakEvent) event;
            assertTrue(ProtectionProbeEvent.isProbe(bbe));
            assertFalse(bbe.isDropItems());
            assertEquals(0, bbe.getExpToDrop());
            bbe.setCancelled(true);
        });

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 10, 64, 20, Material.CHEST);
        Verdict verdict = service.canBreakDetailed(player, block);

        assertEquals(1, seen.size());
        assertFalse(verdict.allowed());
        assertEquals(VerdictSource.PROBE, verdict.source());
        assertEquals("Dominion", verdict.culprit());
        assertNotNull(verdict.listenerClass());
        assertTrue(verdict.describeCulprit().contains("Dominion"));
    }

    @Test
    void interactProbeDetectsUseInteractedBlockDenyAndAttributesCulprit() {
        Plugin host = pluginProxy("HostPlugin", true);
        Plugin wg = pluginProxy("WorldGuard", true);
        ProtectionService service = newService(host, new AtomicLong(1_000L));
        service.configure(new ProtectionConfig(true, ProbeMode.INTERACT, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 0, true, List.of()));

        register(PlayerInteractEvent.getHandlerList(), registeredInteract, wg, EventPriority.NORMAL, false, event -> {
            PlayerInteractEvent pie = (PlayerInteractEvent) event;
            pie.setUseInteractedBlock(Event.Result.DENY);
        });

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 5, 70, 5, Material.CHEST);

        Verdict containerVerdict = service.canOpenContainerDetailed(player, block, BlockFace.UP);
        assertFalse(containerVerdict.allowed());
        assertEquals("WorldGuard", containerVerdict.culprit());
        assertNotNull(containerVerdict.listenerClass());
        assertEquals("useInteractedBlock=DENY", containerVerdict.reason());

        Verdict interactVerdict = service.canInteractAtDetailed(player, block.getLocation());
        assertFalse(interactVerdict.allowed());
        assertEquals("WorldGuard", interactVerdict.culprit());
    }

    @Test
    void skipsMonitorOwnerExcludedAndIgnoredListeners() {
        Plugin host = pluginProxy("HostPlugin", true);
        Plugin excluded = pluginProxy("CraftEngine", true);
        Plugin ignoredByName = pluginProxy("QuickShop", true);
        Plugin monitorPlugin = pluginProxy("CoreProtect", true);
        ProtectionService service = newService(host, new AtomicLong(1_000L));
        service.excludePlugin("CraftEngine");
        service.configure(new ProtectionConfig(
            true,
            ProbeMode.BREAK,
            ProbePolicy.ANY_ALLOW,
            List.of(),
            List.of("@QuickShop"),
            true,
            0,
            true,
            List.of()
        ));

        AtomicInteger calls = new AtomicInteger();
        register(BlockBreakEvent.getHandlerList(), registeredBreak, host, EventPriority.NORMAL, false, e -> {
            calls.incrementAndGet();
            ((BlockBreakEvent) e).setCancelled(true);
        });
        register(BlockBreakEvent.getHandlerList(), registeredBreak, excluded, EventPriority.NORMAL, false, e -> {
            calls.incrementAndGet();
            ((BlockBreakEvent) e).setCancelled(true);
        });
        register(BlockBreakEvent.getHandlerList(), registeredBreak, ignoredByName, EventPriority.NORMAL, false, e -> {
            calls.incrementAndGet();
            ((BlockBreakEvent) e).setCancelled(true);
        });
        register(BlockBreakEvent.getHandlerList(), registeredBreak, monitorPlugin, EventPriority.MONITOR, false, e -> {
            calls.incrementAndGet();
            ((BlockBreakEvent) e).setCancelled(true);
        });

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 1, 64, 1, Material.STONE);
        Verdict verdict = service.canBreakDetailed(player, block);

        assertTrue(verdict.allowed());
        assertEquals(0, calls.get());
    }

    @Test
    void triStateProviderAllowShortCircuitsProbeAndDenyWinsOverAllow() {
        Plugin claim = pluginProxy("Residence", true);
        ProtectionService service = newService(null, new AtomicLong(1_000L));
        service.configure(new ProtectionConfig(true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 0, true, List.of()));

        AtomicInteger probeCalls = new AtomicInteger();
        register(BlockBreakEvent.getHandlerList(), registeredBreak, claim, EventPriority.NORMAL, false, e -> {
            probeCalls.incrementAndGet();
            ((BlockBreakEvent) e).setCancelled(true);
        });

        ProtectionProvider authoritativeAllow = new ProtectionProvider() {
            @Override
            public String name() {
                return "CustomContainerPlugin";
            }

            @Override
            public ProviderDecision check(ProtectionAction action, Player player, Location location) {
                return ProviderDecision.ALLOW;
            }
        };
        service.addProvider(authoritativeAllow);

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 2, 64, 2, Material.CHEST);

        Verdict allowed = service.canOpenContainerDetailed(player, block, BlockFace.UP);
        assertTrue(allowed.allowed());
        assertEquals(VerdictSource.PROVIDER, allowed.source());
        assertEquals(0, probeCalls.get());

        service.addProvider(new ProtectionProvider() {
            @Override
            public String name() {
                return "StrictLock";
            }

            @Override
            public ProviderDecision check(ProtectionAction action, Player p, Location loc) {
                return action == ProtectionAction.OPEN_CONTAINER ? ProviderDecision.DENY : ProviderDecision.ABSTAIN;
            }
        });
        Verdict denied = service.canOpenContainerDetailed(player, block, BlockFace.UP);
        assertFalse(denied.allowed());
        assertEquals(VerdictSource.PROVIDER, denied.source());
        assertEquals("StrictLock", denied.culprit());
    }

    @Test
    void offlineChecksRespectProviderDenialWithoutFiringProbes() {
        ProtectionService service = newService(null, new AtomicLong(1_000L));
        service.configure(new ProtectionConfig(true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 10, true, List.of()));

        UUID kickedPlayer = UUID.randomUUID();
        UUID ownerPlayer = UUID.randomUUID();
        service.addProvider(new ProtectionProvider() {
            @Override
            public String name() {
                return "AetherSky";
            }

            @Override
            public ProviderDecision check(ProtectionAction action, Player player, Location location) {
                return player.getUniqueId().equals(ownerPlayer) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
            }

            @Override
            public ProviderDecision checkOffline(ProtectionAction action, UUID playerId, Location location) {
                return playerId.equals(ownerPlayer) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
            }
        });

        Location loc = new Location(worldProxy("skyworld"), 10, 80, 10);
        assertTrue(service.canBreakOffline(ownerPlayer, loc));
        assertFalse(service.canBreakOffline(kickedPlayer, loc));
        Verdict denied = service.checkOffline(ProtectionAction.OPEN_CONTAINER, kickedPlayer, loc);
        assertFalse(denied.allowed());
        assertEquals("AetherSky", denied.culprit());
        assertEquals("provider-offline-denied", denied.reason());
    }

    @Test
    void relocationSafeBridgingWorksForProtectionAndRegionQuotaProviders() {
        UUID allowedUser = UUID.randomUUID();
        Location loc = new Location(worldProxy("sky"), 100, 64, 200);

        ProtectionProvider localImpl = new ProtectionProvider() {
            @Override
            public String name() {
                return "RelocatedSky";
            }

            @Override
            public ProviderDecision check(ProtectionAction action, Player player, Location location) {
                return player.getUniqueId().equals(allowedUser) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
            }

            @Override
            public ProviderDecision checkOffline(ProtectionAction action, UUID playerId, Location location) {
                return playerId.equals(allowedUser) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
            }
        };
        ProtectionProvider bridged = ProtectionService.bridgeForeignProvider(ProtectionProvider.class, localImpl);
        assertNotNull(bridged);
        assertEquals("RelocatedSky", bridged.name());
        assertEquals(ProviderDecision.ALLOW, bridged.check(ProtectionAction.BREAK, playerProxy(allowedUser, null), loc));
        assertEquals(ProviderDecision.DENY, bridged.checkOffline(ProtectionAction.BREAK, UUID.randomUUID(), loc));

        RegionQuotaProvider localQuota = l -> new RegionIdentity("AetherSky", "island-42");
        RegionQuotaProvider bridgedQuota = RegionQuotaService.bridgeForeignProvider(RegionQuotaProvider.class, localQuota);
        assertNotNull(bridgedQuota);
        RegionIdentity resolved = bridgedQuota.resolveRegion(loc);
        assertNotNull(resolved);
        assertEquals("AetherSky", resolved.provider());
        assertEquals("island-42", resolved.id());
    }

    @Test
    void lifecycleEventFiresBeginAndEndWhenListenerPresent() {
        Plugin observer = pluginProxy("AntiCheat", true);
        ProtectionService service = newService(null, new AtomicLong(1_000L));
        service.configure(new ProtectionConfig(true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 0, true, List.of()));

        List<ProtectionProbeCheckEvent.Phase> phases = new ArrayList<>();
        register(ProtectionProbeCheckEvent.getHandlerList(), registeredLifecycle, observer, EventPriority.NORMAL, false, e -> {
            ProtectionProbeCheckEvent ce = (ProtectionProbeCheckEvent) e;
            phases.add(ce.getPhase());
            assertTrue(ProtectionProbeEvent.isProbe(ce.getProbeEvent()));
        });

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 3, 64, 3, Material.STONE);
        service.canBreakDetailed(player, block);

        assertEquals(List.of(ProtectionProbeCheckEvent.Phase.BEGIN, ProtectionProbeCheckEvent.Phase.END), phases);
    }

    @Test
    void cacheExpiresAndSupportsPlayerAndLocationInvalidation() {
        AtomicLong clock = new AtomicLong(10_000L);
        Plugin claim = pluginProxy("Lands", true);
        ProtectionService service = newService(null, clock);
        service.configure(new ProtectionConfig(true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 10, true, List.of()));

        AtomicInteger calls = new AtomicInteger();
        register(BlockBreakEvent.getHandlerList(), registeredBreak, claim, EventPriority.NORMAL, false, e -> calls.incrementAndGet());

        UUID uuid = UUID.randomUUID();
        Player player = playerProxy(uuid, null);
        Block block = blockProxy(worldProxy("world"), 7, 64, 9, Material.CHEST);

        assertTrue(service.canOpenContainer(player, block, BlockFace.UP));
        assertTrue(service.canOpenContainer(player, block, BlockFace.UP));
        assertEquals(1, calls.get());

        clock.addAndGet(11_000L);
        assertTrue(service.canOpenContainer(player, block, BlockFace.UP));
        assertEquals(2, calls.get());

        service.invalidatePlayer(uuid);
        assertTrue(service.canOpenContainer(player, block, BlockFace.UP));
        assertEquals(3, calls.get());

        service.invalidateLocation(block.getLocation());
        assertTrue(service.canOpenContainer(player, block, BlockFace.UP));
        assertEquals(4, calls.get());
    }

    @Test
    void listenerExceptionIsLoggedRatherThanSilentlySwallowed() {
        Plugin buggy = pluginProxy("BuggyPlugin", true);
        List<String> records = new ArrayList<>();
        Logger logger = (Logger) Proxy.newProxyInstance(
                Logger.class.getClassLoader(),
                new Class<?>[]{Logger.class},
                (proxy, method, args) -> {
                    if (("warn".equals(method.getName()) || "error".equals(method.getName()) || "info".equals(method.getName()))
                            && args != null && args.length > 0 && args[0] != null) {
                        records.add(String.valueOf(args[0]));
                    }
                    return null;
                }
        );

        ProtectionService service = new ProtectionService(null, logger, null, loc -> true, System::currentTimeMillis);
        service.configure(new ProtectionConfig(true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 0, true, List.of()));

        register(BlockBreakEvent.getHandlerList(), registeredBreak, buggy, EventPriority.NORMAL, false, e -> {
            throw new IllegalStateException("boom");
        });

        Player player = playerProxy(UUID.randomUUID(), null);
        Block block = blockProxy(worldProxy("world"), 0, 64, 0, Material.STONE);
        assertTrue(service.canBreak(player, block));
        assertTrue(records.stream().anyMatch(m -> m.contains("BuggyPlugin")));
    }

    // ------------------------------------------------------------------ test helpers

    private static ProtectionService newService(Plugin owner, AtomicLong clock) {
        Logger logger = LoggerFactory.getLogger("test-" + UUID.randomUUID());
        return new ProtectionService(owner, logger, "test.bypass", loc -> true, clock::get);
    }

    private static void register(
        HandlerList list,
        List<RegisteredListener> tracker,
        Plugin plugin,
        EventPriority priority,
        boolean ignoreCancelled,
        java.util.function.Consumer<Event> handler
    ) {
        Listener dummy = new Listener() {};
        RegisteredListener rl = new RegisteredListener(
            dummy,
            (listener, event) -> handler.accept(event),
            priority,
            plugin,
            ignoreCancelled
        );
        list.register(rl);
        tracker.add(rl);
    }

    private static Plugin pluginProxy(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
            Plugin.class.getClassLoader(),
            new Class<?>[]{Plugin.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getName" -> name;
                case "isEnabled" -> enabled;
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> null;
            }
        );
    }

    private static Player playerProxy(UUID uuid, String grantedPerm) {
        return (Player) Proxy.newProxyInstance(
            Player.class.getClassLoader(),
            new Class<?>[]{Player.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> uuid;
                case "getName" -> "Tester";
                case "hasPermission" -> grantedPerm != null && grantedPerm.equals(args[0]);
                case "equals" -> proxy == args[0];
                case "hashCode" -> uuid.hashCode();
                default -> null;
            }
        );
    }

    private static World worldProxy(String name) {
        return (World) Proxy.newProxyInstance(
            World.class.getClassLoader(),
            new Class<?>[]{World.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getName" -> name;
                case "isChunkLoaded" -> true;
                case "getBlockAt" -> {
                    if (args.length == 1 && args[0] instanceof Location l) {
                        yield blockProxy((World) proxy, l.getBlockX(), l.getBlockY(), l.getBlockZ(), Material.STONE);
                    }
                    yield blockProxy((World) proxy, (int) args[0], (int) args[1], (int) args[2], Material.STONE);
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> name.hashCode();
                default -> null;
            }
        );
    }

    private static Block blockProxy(World world, int x, int y, int z, Material type) {
        Location loc = new Location(world, x, y, z);
        BlockState state = (BlockState) Proxy.newProxyInstance(
            BlockState.class.getClassLoader(),
            new Class<?>[]{BlockState.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getType" -> type;
                case "getLocation" -> loc;
                default -> null;
            }
        );
        return (Block) Proxy.newProxyInstance(
            Block.class.getClassLoader(),
            new Class<?>[]{Block.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getWorld" -> world;
                case "getX" -> x;
                case "getY" -> y;
                case "getZ" -> z;
                case "getLocation" -> loc;
                case "getType" -> type;
                case "getState" -> state;
                case "getRelative" -> {
                    BlockFace face = (BlockFace) args[0];
                    yield blockProxy(world, x + face.getModX(), y + face.getModY(), z + face.getModZ(), Material.STONE);
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> loc.hashCode();
                default -> null;
            }
        );
    }
}
