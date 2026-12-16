package com.aether.packet.fx;

import com.aether.packet.hud.CoalescedBossBar;
import com.aether.packet.hud.HudArbitrator;
import com.aether.text.CuePriority;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class FxBudgetAndHudTest {

    @Test
    void fxBudgetEnforcesTiersAndMonotonicBuckets() {
        FxBudget fx = new FxBudget();
        fx.updateFromTps(20.0);
        assertEquals(FxBudget.LoadTier.FULL, fx.tier());
        assertEquals(240, fx.allocatePoints(CuePriority.LOW, 240, 100L));
        assertEquals(0, fx.allocatePoints(CuePriority.LOW, 8, 50L));
        assertEquals(8, fx.allocatePoints(CuePriority.LOW, 8, 101L));

        fx.updateFromTps(14.0);
        assertEquals(FxBudget.LoadTier.LOW, fx.tier());
        assertEquals(0, fx.allocatePoints(CuePriority.NORMAL, 10, 102L));
        assertTrue(fx.allocatePoints(CuePriority.ESSENTIAL, 10, 102L) >= 1);
    }

    @Test
    void hudArbitratorDeltaTitleAndCoalescedBossBarElideNoopUpdates() {
        record SentTitle(boolean sendTimes, boolean sendSub) {}
        List<SentTitle> titles = new ArrayList<>();
        AtomicLong clock = new AtomicLong(0L);
        UUID pid = UUID.randomUUID();
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (_, m, _) -> switch (m.getName()) {
                    case "getUniqueId" -> pid;
                    case "isOnline" -> true;
                    default -> null;
                }
        );

        try (HudArbitrator arb = HudArbitrator.forTesting(false, clock::get,
                (_, _, _, _, _, _, sendTimes, sendSub) -> titles.add(new SentTitle(sendTimes, sendSub)))) {
            arb.showTitle(player, Component.text("A"), Component.empty(), 4, 30, 6);
            clock.set(100L);
            arb.showTitle(player, Component.text("A"), Component.empty(), 4, 30, 6); // dedup
            clock.set(150L);
            arb.showTitle(player, Component.text("B"), Component.text("Sub"), 4, 30, 6);
            clock.set(400L);
            arb.showTitle(player, Component.text("C"), Component.empty(), 4, 30, 6); // clears sub
            clock.set(700L);
            arb.showTitle(player, Component.text("D"), Component.empty(), 4, 30, 6); // text only

            assertEquals(4, titles.size());
            assertTrue(titles.get(0).sendTimes() && !titles.get(0).sendSub());
            assertTrue(!titles.get(1).sendTimes() && titles.get(1).sendSub());
            assertTrue(!titles.get(2).sendTimes() && titles.get(2).sendSub());
            assertTrue(!titles.get(3).sendTimes() && !titles.get(3).sendSub());

            arb.notifyExternalActionBar(pid);
            assertTrue(arb.isExternalActionBarPaused(pid, 2500L));
            clock.set(3500L);
            assertFalse(arb.isExternalActionBarPaused(pid, 2500L));
        }

        CoalescedBossBar cb = new CoalescedBossBar();
        BossBar bar = cb.apply(Component.text("XP"), 0.500f, BossBar.Color.BLUE, BossBar.Overlay.NOTCHED_10);
        assertNotNull(bar);
        AtomicInteger progressChanges = new AtomicInteger();
        bar.addListener(new BossBar.Listener() {
            @Override public void bossBarProgressChanged(BossBar b, float oldP, float newP) {
                progressChanges.incrementAndGet();
            }
        });
        assertNull(cb.apply(Component.text("XP"), 0.502f, BossBar.Color.BLUE, BossBar.Overlay.NOTCHED_10));
        assertEquals(0, progressChanges.get());
        assertNull(cb.apply(Component.text("XP"), 1.0f, BossBar.Color.BLUE, BossBar.Overlay.NOTCHED_10));
        assertEquals(1, progressChanges.get());
    }
}
