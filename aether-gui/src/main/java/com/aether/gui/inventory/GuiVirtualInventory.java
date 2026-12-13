package com.aether.gui.inventory;

import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.inventory.event.InventoryPostUpdateEvent;
import net.momirealms.sparrow.ui.inventory.event.SlotChange;
import net.momirealms.sparrow.ui.inventory.event.UpdateReason;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * Public virtual-inventory facade shielding plugins from relocated Sparrow UI inventory types.
 */
public final class GuiVirtualInventory {

    static final UpdateReason SYNC_REASON = new UpdateReason() {};

    public record AccessContext(boolean isAdd, boolean isSync, @Nullable ItemStack addedItem) {}

    public record SlotDiff(int slot, @Nullable ItemStack before, @Nullable ItemStack after) {}

    public static final class PostUpdateEvent {
        private final InventoryPostUpdateEvent delegate;

        PostUpdateEvent(InventoryPostUpdateEvent delegate) {
            this.delegate = delegate;
        }

        public @Nullable Player player() {
            return delegate.player();
        }

        public boolean isSync() {
            return delegate.reason() == SYNC_REASON;
        }

        public @Nullable SlotDiff changeAt(int slot) {
            SlotChange change = delegate.changeAt(slot);
            if (change == null) return null;
            return new SlotDiff(slot, change.before(), change.after());
        }
    }

    private final VirtualInventory delegate;
    private final int size;

    private GuiVirtualInventory(VirtualInventory delegate, int size) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.size = size;
    }

    public static GuiVirtualInventory create(int size) {
        int safe = Math.max(1, size);
        return new GuiVirtualInventory(new VirtualInventory(safe), safe);
    }

    public int size() {
        return size;
    }

    public void setMaxStackSize(int slot, int maxStack) {
        delegate.setMaxStackSize(slot, maxStack);
    }

    public void setBackgroundItem(@Nullable ItemStack item) {
        delegate.setBackgroundItem(item);
    }

    public void setAccessRule(Predicate<AccessContext> rule) {
        Objects.requireNonNull(rule, "rule");
        delegate.setAccessRule(ctx -> rule.test(new AccessContext(
                ctx.isAdd(),
                ctx.reason() == SYNC_REASON,
                ctx.addedItem()
        )));
    }

    public void setItem(int slot, @Nullable ItemStack item) {
        delegate.setItem(slot, item);
    }

    public void setItemSync(int slot, @Nullable ItemStack item) {
        delegate.setItem(SYNC_REASON, slot, item);
    }

    public @Nullable ItemStack itemAt(int slot) {
        return delegate.itemAt(slot);
    }

    public ItemStack[] snapshot() {
        return delegate.snapshot();
    }

    public void clear() {
        delegate.clear();
    }

    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    public boolean isFrozen() {
        return delegate.frozen();
    }

    /** Internal bridge for {@code com.aether.gui.menu} without exposing Sparrow types in bytecode signatures. */
    public Object rawHandle() {
        return delegate;
    }

    VirtualInventory unwrap() {
        return delegate;
    }
}
