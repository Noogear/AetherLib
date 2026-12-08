package com.aether.gui.reactive;

import com.aether.item.InventoryOps;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Per-player ephemeral staging inventory controller (e.g. drop-in Sell Basket).
 * Top rows hold player-staged items; bottom row is reserved for action/summary controls.
 * Guarantees 100% item return (or overflow escrow callback) on close, disconnect, or plugin disable.
 */
public final class EphemeralStagingWidget implements Listener, AutoCloseable {

    public interface SessionCallbacks {
        void onStageChanged(Player player, Inventory inv, List<ItemStack> staged);
        void onControlClick(Player player, Inventory inv, int slot, List<ItemStack> staged);
        void onOverflowEscrow(UUID playerId, List<ItemStack> unreturnedItems);
    }

    private final class BasketHolder implements InventoryHolder {
        final UUID ownerId;
        final int stagingSlots;
        final Predicate<ItemStack> acceptFilter;
        final SessionCallbacks callbacks;
        Inventory inventory;
        volatile boolean settled;

        BasketHolder(UUID ownerId, int stagingSlots, Predicate<ItemStack> acceptFilter, SessionCallbacks callbacks) {
            this.ownerId = ownerId;
            this.stagingSlots = stagingSlots;
            this.acceptFilter = acceptFilter;
            this.callbacks = callbacks;
        }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    private final Plugin plugin;
    private final ConcurrentHashMap<UUID, BasketHolder> active = new ConcurrentHashMap<>();

    public EphemeralStagingWidget(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        if (Bukkit.getServer() != null) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
        }
    }

    public Inventory open(
            Player player,
            net.kyori.adventure.text.Component title,
            int rows,
            Predicate<ItemStack> acceptFilter,
            SessionCallbacks callbacks
    ) {
        int clampedRows = Math.max(2, Math.min(6, rows));
        int stagingSlots = (clampedRows - 1) * 9;
        BasketHolder holder = new BasketHolder(player.getUniqueId(), stagingSlots, acceptFilter, callbacks);
        Inventory inv = Bukkit.createInventory(holder, clampedRows * 9, title);
        holder.inventory = inv;
        BasketHolder prev = active.put(player.getUniqueId(), holder);
        if (prev != null && !prev.settled) {
            returnAll(player, prev);
        }
        callbacks.onStageChanged(player, inv, List.of());
        player.openInventory(inv);
        return inv;
    }

    /** Atomically drains all staged items and marks the session settled (used by Confirm Sell). */
    public List<ItemStack> drainAndSettle(Inventory inv) {
        if (!(inv.getHolder() instanceof BasketHolder holder) || holder.settled) {
            return List.of();
        }
        holder.settled = true;
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < holder.stagingSlots; i++) {
            ItemStack s = inv.getItem(i);
            if (s != null && !s.getType().isAir()) {
                out.add(s.clone());
                inv.setItem(i, null);
            }
        }
        return out;
    }

    public void restoreStaged(Inventory inv, List<ItemStack> items) {
        if (!(inv.getHolder() instanceof BasketHolder holder)) return;
        holder.settled = false;
        int idx = 0;
        for (ItemStack item : items) {
            if (idx >= holder.stagingSlots) break;
            inv.setItem(idx++, item);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof BasketHolder holder)) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) return;
        int raw = event.getRawSlot();
        int topSize = event.getView().getTopInventory().getSize();
        if (raw >= holder.stagingSlots && raw < topSize) {
            event.setCancelled(true);
            holder.callbacks.onControlClick(player, holder.inventory, raw, snapshotStaged(holder));
            return;
        }
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            ItemStack cursor = event.getCursor();
            if (raw >= 0 && raw < topSize || (cursor != null && !cursor.getType().isAir() && !holder.acceptFilter.test(cursor))) {
                event.setCancelled(true);
                return;
            }
        }
        if (raw >= 0 && raw < holder.stagingSlots) {
            ClickType clickType = event.getClick();
            if (clickType == ClickType.NUMBER_KEY) {
                int hotbar = event.getHotbarButton();
                ItemStack hotbarItem = hotbar >= 0 ? player.getInventory().getItem(hotbar) : null;
                if (hotbarItem != null && !hotbarItem.getType().isAir() && !holder.acceptFilter.test(hotbarItem)) {
                    event.setCancelled(true);
                    return;
                }
            } else if (clickType == ClickType.SWAP_OFFHAND) {
                ItemStack offhand = player.getInventory().getItemInOffHand();
                if (!offhand.getType().isAir() && !holder.acceptFilter.test(offhand)) {
                    event.setCancelled(true);
                    return;
                }
            }
            ItemStack cursor = event.getCursor();
            if (cursor != null && !cursor.getType().isAir() && !holder.acceptFilter.test(cursor)) {
                event.setCancelled(true);
                return;
            }
        } else if (raw >= topSize && (event.isShiftClick() || event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY)) {
            ItemStack clicked = event.getCurrentItem();
            if (clicked != null && !clicked.getType().isAir() && !holder.acceptFilter.test(clicked)) {
                event.setCancelled(true);
                return;
            }
        }
        scheduleRecompute(player, holder);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof BasketHolder holder)) {
            return;
        }
        int topSize = event.getView().getTopInventory().getSize();
        for (int raw : event.getRawSlots()) {
            if (raw >= holder.stagingSlots && raw < topSize) {
                event.setCancelled(true);
                return;
            }
            if (raw >= 0 && raw < holder.stagingSlots && !holder.acceptFilter.test(event.getOldCursor())) {
                event.setCancelled(true);
                return;
            }
        }
        if (event.getWhoClicked() instanceof Player player) {
            scheduleRecompute(player, holder);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof BasketHolder holder)) {
            return;
        }
        active.remove(holder.ownerId, holder);
        if (!holder.settled && event.getPlayer() instanceof Player player) {
            returnAll(player, holder);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        BasketHolder holder = active.remove(event.getPlayer().getUniqueId());
        if (holder != null && !holder.settled) {
            returnAll(event.getPlayer(), holder);
        }
    }

    private void scheduleRecompute(Player player, BasketHolder holder) {
        if (!plugin.isEnabled()) return;
        player.getScheduler().run(plugin, _ -> {
            if (player.isOnline() && !holder.settled && player.getOpenInventory().getTopInventory() == holder.inventory) {
                holder.callbacks.onStageChanged(player, holder.inventory, snapshotStaged(holder));
            }
        }, null);
    }

    private static List<ItemStack> snapshotStaged(BasketHolder holder) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < holder.stagingSlots; i++) {
            ItemStack item = holder.inventory.getItem(i);
            if (item != null && !item.getType().isAir()) {
                out.add(item.clone());
            }
        }
        return out;
    }

    private static void returnAll(@Nullable Player player, BasketHolder holder) {
        holder.settled = true;
        List<ItemStack> overflow = new ArrayList<>();
        for (int i = 0; i < holder.stagingSlots; i++) {
            ItemStack s = holder.inventory.getItem(i);
            if (s == null || s.getType().isAir()) continue;
            holder.inventory.setItem(i, null);
            if (player != null && player.isOnline()) {
                int rem = InventoryOps.giveOrOverflow(player.getInventory(), s, s.getAmount());
                if (rem > 0) {
                    overflow.add(s.asQuantity(rem));
                }
            } else {
                overflow.add(s.clone());
            }
        }
        if (!overflow.isEmpty()) {
            holder.callbacks.onOverflowEscrow(holder.ownerId, overflow);
        }
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        for (var entry : active.entrySet()) {
            BasketHolder holder = entry.getValue();
            if (!holder.settled) {
                Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(entry.getKey()) : null;
                if (online != null && online.isOnline() && plugin.isEnabled() && !Bukkit.isOwnedByCurrentRegion(online)) {
                    online.getScheduler().run(plugin,
                            _ -> { if (!holder.settled) returnAll(online, holder); },
                            () -> { if (!holder.settled) returnAll(null, holder); });
                } else {
                    returnAll(online, holder);
                }
            }
        }
        active.clear();
    }
}
