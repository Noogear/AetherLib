package com.aether.protection.combat;

import com.aether.protection.ProviderDecision;
import com.aether.protection.Verdict;
import com.aether.protection.VerdictReason;
import com.aether.protection.VerdictSource;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CombatProtectionProbeTest {

    @Test
    void guardsNullArgsAndClassifiesActions() {
        CombatProtectionProbe probe = new CombatProtectionProbe(null, "test.bypass");
        assertFalse(probe.canAffect(null, null, CombatAction.DAMAGE_HOSTILE));
        Verdict nullCheck = probe.check(null, null, null);
        assertEquals(VerdictSource.INVALID_ARG, nullCheck.source());
        assertEquals(VerdictReason.NULL_ARGUMENT, nullCheck.reason());
        assertNull(nullCheck.culprit());
        assertEquals("NULL_ARGUMENT", nullCheck.describeCulprit());
        Verdict nullTemp = probe.canPlaceTempBlock(null, null);
        assertEquals(VerdictSource.INVALID_ARG, nullTemp.source());
        assertEquals(VerdictReason.NULL_ARGUMENT, nullTemp.reason());

        World world = proxyWorld(true);
        Player p1 = proxyPlayer(UUID.randomUUID(), world, false);
        Player p2 = proxyPlayer(UUID.randomUUID(), world, false);
        Enemy mob = proxyEntity(Enemy.class, UUID.randomUUID(), world);
        Animals cow = proxyEntity(Animals.class, UUID.randomUUID(), world);

        assertEquals(CombatAction.PVP, CombatProtectionProbe.classifyDamageAction(p2));
        assertEquals(CombatAction.DAMAGE_HOSTILE, CombatProtectionProbe.classifyDamageAction(mob));
        assertEquals(CombatAction.DAMAGE_PASSIVE, CombatProtectionProbe.classifyDamageAction(cow));
        assertTrue(probe.isPassiveEntity(cow));
        assertFalse(probe.isPassiveEntity(mob));
        assertEquals(TeamRelation.SELF, probe.relation(p1, p1));
        assertTrue(probe.canAffect(p1, p1, CombatAction.PVP));
    }

    @Test
    void honorsWorldPvpTeamRelationsAndCustomCombatProviders() throws Exception {
        World noPvp = proxyWorld(false);
        World pvp = proxyWorld(true);
        Player actor = proxyPlayer(UUID.randomUUID(), pvp, false);
        Player victimNoPvp = proxyPlayer(UUID.randomUUID(), noPvp, false);
        Player bypassActor = proxyPlayer(UUID.randomUUID(), noPvp, true);
        Enemy mob = proxyEntity(Enemy.class, UUID.randomUUID(), pvp);

        CombatProtectionProbe probe = new CombatProtectionProbe(null, "test.bypass",
                w -> "world_pvp".equals(w.getName()));
        Verdict deniedPvp = probe.check(actor, victimNoPvp, CombatAction.PVP);
        assertFalse(deniedPvp.allowed());
        assertEquals(VerdictSource.GUARD, deniedPvp.source());
        assertEquals(VerdictReason.WORLD_PVP_DISABLED, deniedPvp.reason());
        assertNull(deniedPvp.culprit());
        assertTrue(probe.canAffect(bypassActor, victimNoPvp, CombatAction.PVP));

        Enemy invulnMob = proxyEntity(Enemy.class, UUID.randomUUID(), pvp, true);
        Verdict deniedInvuln = probe.check(actor, invulnMob, CombatAction.DAMAGE_HOSTILE);
        assertFalse(deniedInvuln.allowed());
        assertEquals(VerdictReason.TARGET_INVULNERABLE, deniedInvuln.reason());

        // Custom TeamRelationProvider marking mob as ALLY protects it
        try (AutoCloseable ignored = probe.addRelationProvider((_, _) -> TeamRelation.ALLY)) {
            assertEquals(TeamRelation.ALLY, probe.relation(actor, mob));
            Verdict deniedAlly = probe.check(actor, mob, CombatAction.DAMAGE_HOSTILE);
            assertFalse(deniedAlly.allowed());
            assertEquals(VerdictReason.ALLY_PROTECTED, deniedAlly.reason());
        }
        assertTrue(probe.canAffect(actor, mob, CombatAction.DAMAGE_HOSTILE));

        // Custom CombatProvider DENY overrides default allow
        try (AutoCloseable ignored = probe.addCombatProvider((_, _, _, _) -> ProviderDecision.DENY)) {
            Verdict deniedProvider = probe.check(actor, mob, CombatAction.DAMAGE_HOSTILE);
            assertFalse(deniedProvider.allowed());
            assertEquals(VerdictSource.PROVIDER, deniedProvider.source());
            assertEquals(VerdictReason.PROVIDER_DENIED, deniedProvider.reason());
        }
        assertTrue(probe.canAffect(actor, mob, CombatAction.DAMAGE_HOSTILE));
    }

    private static World proxyWorld(boolean pvp) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (_, method, _) ->
                switch (method.getName()) {
                    case "getName" -> pvp ? "world_pvp" : "world_safe";
                    case "hashCode" -> System.identityHashCode(method);
                    case "equals" -> false;
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Player proxyPlayer(UUID id, World world, boolean bypass) {
        Location loc = new Location(world, 0, 64, 0);
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (_, method, args) ->
                switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getLocation" -> loc;
                    case "hasPermission" -> bypass && args != null && "test.bypass".equals(args[0]);
                    case "isMarkedInvulnerable", "isDead" -> false;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> args != null && args[0] instanceof Player other && id.equals(other.getUniqueId());
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static <T extends LivingEntity> T proxyEntity(Class<T> type, UUID id, World world) {
        return proxyEntity(type, id, world, false);
    }

    @SuppressWarnings("unchecked")
    private static <T extends LivingEntity> T proxyEntity(Class<T> type, UUID id, World world, boolean invulnerable) {
        Location loc = new Location(world, 4, 64, 0);
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (_, method, _) ->
                switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getLocation" -> loc;
                    case "isMarkedInvulnerable" -> invulnerable;
                    case "isDead" -> false;
                    case "hashCode" -> id.hashCode();
                    default -> defaultReturn(method.getReturnType());
                });
    }

    private static Object defaultReturn(Class<?> ret) {
        if (ret == boolean.class) return false;
        if (ret == int.class) return 0;
        if (ret == long.class) return 0L;
        if (ret == double.class) return 0.0;
        if (ret == float.class) return 0.0f;
        return null;
    }
}
