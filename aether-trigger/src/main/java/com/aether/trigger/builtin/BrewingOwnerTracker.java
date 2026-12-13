package com.aether.trigger.builtin;

import com.aether.trigger.bus.TriggerBus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.UUID;

/**
 * Lazy-mounted pure in-memory tracker associating brewing stand coordinates with the last
 * interacting player UUID. Listeners are only registered while {@code vanilla:brew} has demand.
 */
public final class BrewingOwnerTracker implements Listener, AutoCloseable {
    private static final long MAX_ENTRIES = 16_384L;
    private static final Duration ENTRY_TTL = Duration.ofMinutes(30);

    private record BrewPos(UUID worldId, long packedPos) {}

    private final Plugin host;
    private final Cache<BrewPos, UUID> owners = Caffeine.newBuilder()
            .maximumSize(MAX_ENTRIES)
            .expireAfterWrite(ENTRY_TTL)
            .build();
    private final TriggerBus.Subscription demandHandle;
    private boolean registered;

    public BrewingOwnerTracker(Plugin host, TriggerBus bus) {
        this.host = host;
        this.demandHandle = bus.watchDemand(VanillaTriggerChannels.BREW, this::setMounted);
    }

    private synchronized void setMounted(boolean mount) {
        if (mount == registered) return;
        if (mount) {
            host.getServer().getPluginManager().registerEvents(this, host);
            registered = true;
        } else {
            HandlerList.unregisterAll(this);
            owners.invalidateAll();
            registered = false;
        }
    }

    public @Nullable UUID ownerOf(Block block) {
        if (block == null) return null;
        return owners.getIfPresent(new BrewPos(block.getWorld().getUID(), packPos(block.getX(), block.getY(), block.getZ())));
    }

    private void record(Inventory inventory, UUID playerId) {
        if (inventory.getType() != InventoryType.BREWING) return;
        if (inventory.getHolder(false) instanceof BrewingStand stand) {
            owners.put(new BrewPos(stand.getWorld().getUID(), packPos(stand.getX(), stand.getY(), stand.getZ())), playerId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        record(event.getView().getTopInventory(), event.getWhoClicked().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        record(event.getView().getTopInventory(), event.getWhoClicked().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.BREWING_STAND) {
            owners.invalidate(new BrewPos(block.getWorld().getUID(), packPos(block.getX(), block.getY(), block.getZ())));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        UUID worldId = event.getWorld().getUID();
        owners.asMap().keySet().removeIf(pos -> pos.worldId.equals(worldId));
    }

    private static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    @Override
    public void close() {
        demandHandle.close();
        setMounted(false);
    }
}
