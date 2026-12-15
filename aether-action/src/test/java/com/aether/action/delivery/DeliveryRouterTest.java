package com.aether.action.delivery;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DeliveryRouterTest {
    @Test
    void overflowAndManualClaimDeferWithoutReserving() {
        var attempts = new AtomicInteger();
        var reservations = new AtomicInteger();
        var router = new DeliveryRouter((request, reserve) -> {
            attempts.incrementAndGet();
            return DeliveryResult.OVERFLOW;
        });
        java.util.function.Supplier<Boolean> reserve = () -> reservations.incrementAndGet() == 1;
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("auto", "claim_box", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("claim", "claim_box", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("mail", "mail", false, null, reserve));
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("mail", "mail", true, null, reserve));
        assertEquals(2, attempts.get());
        assertEquals(0, reservations.get());
    }

    @Test
    void replacedClaimBoxReceivesAutoOverflowButNotPassiveClaimMode() {
        var claimBoxCalls = new AtomicInteger();
        var reservations = new AtomicInteger();
        var router = new DeliveryRouter((request, reserve) -> DeliveryResult.OVERFLOW);
        router.replace("claim_box", (request, reserve) -> {
            claimBoxCalls.incrementAndGet();
            return reserve.get() ? DeliveryResult.QUEUED_CLAIM_BOX : DeliveryResult.FAILED;
        });
        java.util.function.Supplier<Boolean> reserve = () -> reservations.incrementAndGet() == 1;

        // Passive claim mode must NOT hit external claim_box or reserve
        assertEquals(DeliveryResult.DEFERRED_CLAIM_BOX, router.route("claim", "claim_box", false, null, reserve));
        assertEquals(0, claimBoxCalls.get());
        assertEquals(0, reservations.get());

        // Auto overflow hits replaced claim_box and reserves
        assertEquals(DeliveryResult.QUEUED_CLAIM_BOX, router.route("auto", "claim_box", false, null, reserve));
        assertEquals(1, claimBoxCalls.get());
        assertEquals(1, reservations.get());
    }

    @Test
    void deliveryRequestNormalizesScopesAndItemRewardHandlesNullWorldOverflowSafely() {
        var playerId = java.util.UUID.randomUUID();
        assertEquals("PLAYER", DeliveryRequest.normalizeOwnerScope(" player "));
        assertEquals(playerId, DeliveryRequest.normalizeOwnerKey("PLAYER", playerId.toString()));
        assertEquals("global", DeliveryRequest.normalizeOwnerKey("server", "SERVER"));
        assertEquals("team_alpha", DeliveryRequest.normalizeOwnerKey("TEAM", " team_alpha "));
        assertThrows(IllegalArgumentException.class, () -> DeliveryRequest.normalizeOwnerScope("UNKNOWN"));

        var dropped = new AtomicInteger();
        var overflowItem = new org.bukkit.inventory.ItemStack() {
            @Override public int getAmount() { return 2; }
            @Override public boolean isEmpty() { return false; }
            @Override public org.bukkit.inventory.ItemStack clone() { return this; }
        };
        var inv = (org.bukkit.inventory.PlayerInventory) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.inventory.PlayerInventory.class.getClassLoader(),
                new Class<?>[]{org.bukkit.inventory.PlayerInventory.class},
                (_, method, _) -> "addItem".equals(method.getName())
                        ? new java.util.HashMap<>(java.util.Map.of(0, overflowItem)) : null);

        // Null world must NOT throw NPE on overflow
        var nullWorldPlayer = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Player.class},
                (_, method, _) -> "getInventory".equals(method.getName()) ? inv : null);
        ItemReward reward = _ -> overflowItem;
        assertEquals(com.aether.action.ActionResult.CONTINUE,
                reward.execute(com.aether.action.EvalContext.of(null, nullWorldPlayer)));

        // Non-null world drops overflow items naturally
        var world = (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.World.class.getClassLoader(),
                new Class<?>[]{org.bukkit.World.class},
                (_, method, _) -> {
                    if ("dropItemNaturally".equals(method.getName())) {
                        dropped.incrementAndGet();
                    }
                    return null;
                });
        var worldPlayer = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Player.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getInventory" -> inv;
                    case "getWorld" -> world;
                    case "getLocation" -> new org.bukkit.Location(world, 0, 64, 0);
                    default -> null;
                });
        assertEquals(com.aether.action.ActionResult.CONTINUE,
                reward.execute(com.aether.action.EvalContext.of(null, worldPlayer)));
        assertEquals(1, dropped.get());
    }
}
