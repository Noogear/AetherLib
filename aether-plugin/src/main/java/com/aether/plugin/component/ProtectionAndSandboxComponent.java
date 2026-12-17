package com.aether.plugin.component;

import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.plugin.AetherLibPlugin;
import com.aether.protection.ProtectionService;
import com.aether.protection.RegionQuotaService;
import com.aether.protection.combat.CombatProtectionProbe;
import com.aether.protection.sandbox.TempBlockService;
import com.aether.runtime.sandbox.TempBlockBridge;
import com.aether.runtime.scheduler.AetherScheduler;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages shared region protection, combat probes, region quotas, and journaled temporary blocks.
 */
public final class ProtectionAndSandboxComponent implements ComponentLifecycle.Enableable {

    private final AetherLibPlugin plugin;

    public ProtectionAndSandboxComponent(AetherLibPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable(ComponentContext ctx) {
        RegionQuotaService.shared(plugin);
        ProtectionService protection = ProtectionService.sharedOrLocal(
                plugin, plugin.getSLF4JLogger(), "aetherlib.bypass.protection");
        CombatProtectionProbe combatProtection = CombatProtectionProbe.sharedOrLocal(
                plugin, protection, "aetherlib.bypass.protection");
        ctx.register(ProtectionService.class, protection);
        ctx.register(CombatProtectionProbe.class, combatProtection);

        AetherScheduler scheduler = ctx.get(AetherScheduler.class);
        TempBlockService tempBlocks = new TempBlockService(
                scheduler,
                combatProtection,
                plugin.getDataPath().resolve("data/temp-blocks-journal.json")
        );
        AtomicBoolean listenerRegistered = new AtomicBoolean();
        Runnable ensureListener = () -> {
            if (listenerRegistered.compareAndSet(false, true)) {
                plugin.getServer().getPluginManager().registerEvents(tempBlocks, plugin);
            }
        };
        tempBlocks.setOnActivate(ensureListener);
        if (tempBlocks.loadJournal() > 0) {
            ensureListener.run();
        }
        ctx.onClose(() -> {
            HandlerList.unregisterAll(tempBlocks);
            tempBlocks.close();
        });
        ctx.register(TempBlockService.class, tempBlocks);
        ctx.exportToBukkit(TempBlockBridge.class, tempBlocks, ServicePriority.Normal);
    }
}
