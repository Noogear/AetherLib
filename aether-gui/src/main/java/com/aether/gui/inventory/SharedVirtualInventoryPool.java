package com.aether.gui.inventory;

import com.aether.gui.menu.MenuSession;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.inventory.event.InventoryPostUpdateEvent;
import net.momirealms.sparrow.ui.inventory.event.SlotChange;
import net.momirealms.sparrow.ui.inventory.event.UpdateReason;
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
    private static final UpdateReason SYNC_REASON = new UpdateReason() {};

    public interface SlotCallbacks<K> {
        VirtualInventory createInventory(K key);
        void onPlayerUpdate(K key, Player player, VirtualInventory inventory, InventoryPostUpdateEvent event);
    }

    public interface Lease<K> extends AutoCloseable {
        K key();
        VirtualInventory inventory();
        boolean isFrozen();
        @Override void close();
    }

    private final ConcurrentHashMap<K, Shared> active = new ConcurrentHashMap<>();

    public Lease<K> acquire(K key, SlotCallbacks<K> callbacks) {
        Shared shared = active.compute(key, (id, current) -> {
            Shared entry = (current == null || current.inventory.frozen()) ? new Shared(id, callbacks) : current;
            entry.references++;
            return entry;
        });
        AtomicBoolean closed = new AtomicBoolean();
        return new Lease<>() {
            @Override public K key() { return key; }
            @Override public VirtualInventory inventory() { return shared.inventory; }
            @Override public boolean isFrozen() { return shared.inventory.frozen(); }

            @Override
            public void close() {
                if (closed.compareAndSet(false, true)) {
                    active.computeIfPresent(key, (id, entry) ->
                            entry == shared && --entry.references == 0 ? null : entry);
                }
            }
        };
    }

    public void sync(K key, Consumer<VirtualInventory> mutator) {
        Shared entry = active.get(key);
        if (entry != null) {
            synchronized (entry) {
                if (active.get(key) == entry && !entry.inventory.frozen()) {
                    mutator.accept(entry.inventory);
                }
            }
        }
    }

    public UpdateReason syncReason() {
        return SYNC_REASON;
    }

    public boolean replaceIfUnchanged(VirtualInventory inventory, int slot, @Nullable ItemStack expected,
                                      @Nullable ItemStack replacement) {
        return InventoryTransactions.mutate(SYNC_REASON, inventory, plan -> {
            ItemStack current = plan.planned()[slot];
            if (inventory.frozen() || !Objects.equals(current, expected)) return null;
            return new SlotChange(slot, current, replacement);
        }, change -> change == null || change.isUnchanged() ? List.of() : List.of(change)) != null;
    }

    /** Freezes and drains the slots in the same Sparrow inventory transaction. */
    public ItemStack @Nullable [] invalidateAndFreeze(K key) {
        Shared entry = active.remove(key);
        if (entry == null) return null;
        synchronized (entry) {
            VirtualInventory inventory = entry.inventory;
            return InventoryTransactions.mutate(SYNC_REASON, inventory, plan -> {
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
        return entry != null && !entry.inventory.frozen();
    }

    public int activeCount() {
        return (int) active.values().stream().filter(entry -> !entry.inventory.frozen()).count();
    }

    public Lease<K> bindToSession(MenuSession.Builder builder, String inventoryId, K key, SlotCallbacks<K> callbacks) {
        Lease<K> lease = acquire(key, callbacks);
        builder.virtualInventory(inventoryId, lease.inventory())
                .windowCustomizer(window -> window.addCloseHandler((closed, reason) -> lease.close()));
        return lease;
    }

    private final class Shared {
        final VirtualInventory inventory;
        int references;

        Shared(K key, SlotCallbacks<K> callbacks) {
            inventory = Objects.requireNonNull(callbacks.createInventory(key));
            inventory.serialPostDispatch(true);
            inventory.subscribePostUpdate(event -> {
                if (event.reason() != SYNC_REASON && event.player() != null && !inventory.frozen()) {
                    callbacks.onPlayerUpdate(key, event.player(), inventory, event);
                }
            });
        }
    }
}
