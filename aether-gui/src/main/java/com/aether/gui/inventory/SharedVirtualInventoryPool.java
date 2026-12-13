package com.aether.gui.inventory;

import com.aether.gui.menu.MenuSession;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.inventory.event.SlotChange;
import net.momirealms.sparrow.ui.inventory.transaction.InventoryTransactions;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class SharedVirtualInventoryPool<K> {

    public interface SlotCallbacks<K> {
        GuiVirtualInventory createInventory(K key);
        void onPlayerUpdate(K key, Player player, GuiVirtualInventory inventory, GuiVirtualInventory.PostUpdateEvent event);
    }

    public interface Lease<K> extends AutoCloseable {
        K key();
        GuiVirtualInventory inventory();
        boolean isFrozen();
        @Override void close();
    }

    private final ConcurrentHashMap<K, Shared> active = new ConcurrentHashMap<>();

    public Lease<K> acquire(K key, SlotCallbacks<K> callbacks) {
        Shared shared = active.compute(key, (id, current) -> {
            Shared entry = (current == null || current.inventory.isFrozen()) ? new Shared(id, callbacks) : current;
            entry.references++;
            return entry;
        });
        AtomicBoolean closed = new AtomicBoolean();
        return new Lease<>() {
            @Override public K key() { return key; }
            @Override public GuiVirtualInventory inventory() { return shared.inventory; }
            @Override public boolean isFrozen() { return shared.inventory.isFrozen(); }

            @Override
            public void close() {
                if (closed.compareAndSet(false, true)) {
                    active.computeIfPresent(key, (id, entry) ->
                            entry == shared && --entry.references == 0 ? null : entry);
                }
            }
        };
    }

    public void sync(K key, Consumer<GuiVirtualInventory> mutator) {
        Shared entry = active.get(key);
        if (entry != null) {
            synchronized (entry) {
                if (active.get(key) == entry && !entry.inventory.isFrozen()) {
                    mutator.accept(entry.inventory);
                }
            }
        }
    }

    public boolean replaceIfUnchanged(GuiVirtualInventory inventory, int slot, @Nullable ItemStack expected,
                                      @Nullable ItemStack replacement) {
        VirtualInventory raw = inventory.unwrap();
        return InventoryTransactions.mutate(GuiVirtualInventory.SYNC_REASON, raw, plan -> {
            ItemStack current = plan.planned()[slot];
            if (raw.frozen() || !Objects.equals(current, expected)) return null;
            return new SlotChange(slot, current, replacement);
        }, change -> change == null || change.isUnchanged() ? List.of() : List.of(change)) != null;
    }

    /** Freezes and drains the slots in the same Sparrow inventory transaction. */
    public ItemStack @Nullable [] invalidateAndFreeze(K key) {
        Shared entry = active.remove(key);
        if (entry == null) return null;
        synchronized (entry) {
            VirtualInventory inventory = entry.inventory.unwrap();
            return InventoryTransactions.mutate(GuiVirtualInventory.SYNC_REASON, inventory, plan -> {
                inventory.frozen(true);
                return plan.planned().clone();
            }, prior -> {
                List<SlotChange> changes = new ArrayList<>();
                for (int slot = 0; slot < prior.length; slot++) {
                    if (prior[slot] != null) changes.add(new SlotChange(slot, prior[slot], null));
                }
                return changes;
            });
        }
    }

    public boolean isActive(K key) {
        Shared entry = active.get(key);
        return entry != null && !entry.inventory.isFrozen();
    }

    public int activeCount() {
        return (int) active.values().stream().filter(entry -> !entry.inventory.isFrozen()).count();
    }

    public Lease<K> bindToSession(MenuSession.Builder builder, String inventoryId, K key, SlotCallbacks<K> callbacks) {
        Lease<K> lease = acquire(key, callbacks);
        builder.virtualInventory(inventoryId, lease.inventory())
                .onWindowClose(ignored -> lease.close());
        return lease;
    }

    private final class Shared {
        final GuiVirtualInventory inventory;
        int references;

        Shared(K key, SlotCallbacks<K> callbacks) {
            inventory = Objects.requireNonNull(callbacks.createInventory(key));
            VirtualInventory raw = inventory.unwrap();
            raw.serialPostDispatch(true);
            raw.subscribePostUpdate(event -> {
                if (event.reason() != GuiVirtualInventory.SYNC_REASON && event.player() != null && !raw.frozen()) {
                    callbacks.onPlayerUpdate(key, event.player(), inventory, new GuiVirtualInventory.PostUpdateEvent(event));
                }
            });
        }
    }
}
