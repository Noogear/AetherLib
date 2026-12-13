package com.aether.item;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * Atomic, storage-slot-only inventory accounting & transfer helpers.
 * Excludes player armor and offhand slots to prevent accidental selling of equipped gear,
 * supports optional recursive ShulkerBox scanning via Paper 26.3 {@link DataComponentTypes#CONTAINER},
 * and provides exact rollback on transaction failure.
 */
@SuppressWarnings("UnstableApiUsage")
public final class InventoryOps {

    private static final EnumSet<Material> SHULKER_MATERIALS = buildShulkerSet();

    private static EnumSet<Material> buildShulkerSet() {
        EnumSet<Material> set = EnumSet.noneOf(Material.class);
        for (Material m : Material.values()) {
            if (m.name().endsWith("SHULKER_BOX")) set.add(m);
        }
        return set;
    }

    private InventoryOps() {}

    public record TakenSlot(int slot, int shulkerSlot, ItemStack beforeSnapshot) {}

    public record TakeReceipt(boolean success, int taken, List<TakenSlot> changes) {
        public TakeReceipt {
            changes = List.copyOf(changes);
        }

        /** Restores every mutated slot to its exact pre-take state. */
        public void rollback(Inventory inventory) {
            if (changes.isEmpty()) return;
            ItemStack[] storage = storageArray(inventory);
            for (int i = changes.size() - 1; i >= 0; i--) {
                TakenSlot delta = changes.get(i);
                if (delta.slot() >= 0 && delta.slot() < storage.length) {
                    storage[delta.slot()] = delta.beforeSnapshot() != null ? delta.beforeSnapshot().clone() : null;
                }
            }
            writeStorageArray(inventory, storage);
        }
    }

    public static int countMatching(Inventory inventory, ItemSignature signature, boolean includeShulkers) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(signature, "signature");
        ItemStack[] contents = storageArray(inventory);
        int total = 0;
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir()) continue;
            if (signature.matches(stack)) {
                total = Math.addExact(total, stack.getAmount());
            } else if (includeShulkers && isShulker(stack)) {
                total = Math.addExact(total, countInShulker(stack, signature));
            }
        }
        return total;
    }

    public static int countSpaceFor(Inventory inventory, ItemStack prototype) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(prototype, "prototype");
        if (prototype.getType().isAir()) return 0;
        int maxStack = Math.max(1, prototype.getMaxStackSize());
        ItemStack[] contents = storageArray(inventory);
        int space = 0;
        for (ItemStack stack : contents) {
            if (stack == null || stack.getType().isAir()) {
                space += maxStack;
            } else if (stack.getAmount() < maxStack && stack.isSimilar(prototype)) {
                space += (maxStack - stack.getAmount());
            }
        }
        return space;
    }

    /**
     * Atomically removes {@code exactAmount} matching items from storage slots (and optionally inside shulkers).
     * If fewer than {@code exactAmount} exist, leaves the inventory completely untouched and returns {@code success=false}.
     */
    public static TakeReceipt takeMatching(Inventory inventory, ItemSignature signature, int exactAmount, boolean includeShulkers) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(signature, "signature");
        if (exactAmount <= 0) {
            return new TakeReceipt(true, 0, List.of());
        }
        ItemStack[] contents = storageArray(inventory);
        int remaining = exactAmount;
        List<TakenSlot> changes = new ArrayList<>(4);

        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack stack = contents[i];
            if (stack == null || stack.getType().isAir()) continue;
            if (signature.matches(stack)) {
                changes.add(new TakenSlot(i, -1, stack.clone()));
                int take = Math.min(remaining, stack.getAmount());
                if (take >= stack.getAmount()) {
                    contents[i] = null;
                } else {
                    ItemStack updated = stack.clone();
                    updated.setAmount(stack.getAmount() - take);
                    contents[i] = updated;
                }
                remaining -= take;
            }
        }

        if (remaining > 0 && includeShulkers) {
            for (int i = 0; i < contents.length && remaining > 0; i++) {
                ItemStack stack = contents[i];
                if (!isShulker(stack)) continue;
                ItemContainerContents container = stack.getData(DataComponentTypes.CONTAINER);
                if (container == null) continue;
                List<ItemStack> innerList = container.contents();
                if (innerList.isEmpty()) continue;
                List<ItemStack> updatedList = null;
                for (int s = 0, n = innerList.size(); s < n && remaining > 0; s++) {
                    ItemStack inner = innerList.get(s);
                    if (inner == null || inner.getType().isAir() || !signature.matches(inner)) continue;
                    if (updatedList == null) {
                        updatedList = new ArrayList<>(innerList);
                    }
                    int take = Math.min(remaining, inner.getAmount());
                    updatedList.set(s, take >= inner.getAmount()
                            ? ItemStack.empty()
                            : inner.asQuantity(inner.getAmount() - take));
                    remaining -= take;
                }
                if (updatedList != null) {
                    changes.add(new TakenSlot(i, 0, stack.clone()));
                    ItemStack copy = stack.clone();
                    copy.setData(DataComponentTypes.CONTAINER, ItemContainerContents.containerContents(updatedList));
                    contents[i] = copy;
                }
            }
        }

        if (remaining > 0) {
            return new TakeReceipt(false, 0, List.of());
        }
        writeStorageArray(inventory, contents);
        return new TakeReceipt(true, exactAmount, changes);
    }

    /**
     * Inserts up to {@code totalAmount} items split properly into {@code <= maxStackSize} stacks
     * into storage slots only. Returns exact overflow remainder that did not fit (never drops items).
     */
    public static int giveOrOverflow(Inventory inventory, ItemStack prototype, int totalAmount) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(prototype, "prototype");
        if (totalAmount <= 0 || prototype.getType().isAir()) {
            return Math.max(0, totalAmount);
        }
        int maxStack = Math.max(1, prototype.getMaxStackSize());
        ItemStack[] contents = storageArray(inventory);
        int remaining = totalAmount;

        // First merge into partial matching stacks
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack existing = contents[i];
            if (existing != null && !existing.getType().isAir()
                    && existing.getAmount() < maxStack && existing.isSimilar(prototype)) {
                int add = Math.min(remaining, maxStack - existing.getAmount());
                ItemStack updated = existing.clone();
                updated.setAmount(existing.getAmount() + add);
                contents[i] = updated;
                remaining -= add;
            }
        }
        // Then fill empty slots
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            if (contents[i] == null || contents[i].getType().isAir()) {
                int add = Math.min(remaining, maxStack);
                ItemStack placed = prototype.asQuantity(add);
                contents[i] = placed;
                remaining -= add;
            }
        }
        if (remaining < totalAmount) {
            writeStorageArray(inventory, contents);
        }
        return remaining;
    }

    private static ItemStack[] storageArray(Inventory inventory) {
        if (inventory instanceof PlayerInventory pi) {
            return pi.getStorageContents();
        }
        return inventory.getContents();
    }

    private static void writeStorageArray(Inventory inventory, ItemStack[] contents) {
        if (inventory instanceof PlayerInventory pi) {
            pi.setStorageContents(contents);
        } else {
            inventory.setContents(contents);
        }
    }

    private static boolean isShulker(@Nullable ItemStack stack) {
        return stack != null && SHULKER_MATERIALS.contains(stack.getType());
    }

    private static int countInShulker(ItemStack stack, ItemSignature signature) {
        ItemContainerContents container = stack.getData(DataComponentTypes.CONTAINER);
        if (container == null) {
            return 0;
        }
        int sum = 0;
        for (ItemStack inner : container.contents()) {
            if (inner != null && !inner.getType().isAir() && signature.matches(inner)) {
                sum = Math.addExact(sum, inner.getAmount());
            }
        }
        return sum;
    }

    public static int count(Inventory inventory, ItemMatcher matcher, int limit) {
        if (limit <= 0) return 0;
        int total = 0;
        for (ItemStack stack : storageArray(inventory)) {
            if (matcher.matches(stack)) {
                int amount = stack.getAmount();
                if (amount >= limit - total) return limit;
                total += amount;
            }
        }
        return total;
    }

    public static boolean take(Inventory inventory, ItemMatcher matcher, int amount) {
        if (amount <= 0) return false;
        ItemStack[] contents = storageArray(inventory);
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            if (!matcher.matches(stack)) continue;
            int taken = Math.min(amount, stack.getAmount());
            amount -= taken;
            contents[slot] = stack.getAmount() == taken ? null : stack.asQuantity(stack.getAmount() - taken);
            if (amount == 0) {
                writeStorageArray(inventory, contents);
                return true;
            }
        }
        return false;
    }

    public static boolean fits(ItemStack[] storage, int inventoryLimit, List<ItemStack> items) {
        if (items == null || items.isEmpty()) return true;
        if (storage == null || inventoryLimit <= 0) {
            for (ItemStack item : items) {
                if (item != null && !item.isEmpty()) return false;
            }
            return true;
        }
        int[] count = new int[storage.length];
        ItemStack[] slots = storage.clone();
        for (int slot = 0; slot < storage.length; slot++) {
            ItemStack existing = storage[slot];
            if (existing != null && !existing.isEmpty()) count[slot] = existing.getAmount();
        }
        for (ItemStack item : items) {
            if (item == null || item.isEmpty()) continue;
            int remaining = item.getAmount();
            int limit = Math.min(inventoryLimit, item.getMaxStackSize());
            if (limit <= 0) return false;
            for (int slot = 0; slot < slots.length && remaining > 0; slot++) {
                if (count[slot] == 0 || !item.isSimilar(slots[slot])) continue;
                int added = Math.min(remaining, Math.max(0, limit - count[slot]));
                count[slot] += added;
                remaining -= added;
            }
            for (int slot = 0; slot < slots.length && remaining > 0; slot++) {
                if (count[slot] != 0) continue;
                slots[slot] = item;
                int added = Math.min(remaining, limit);
                count[slot] = added;
                remaining -= added;
            }
            if (remaining > 0) return false;
        }
        return true;
    }

    public static int maxFit(ItemStack[] storage, int inventoryLimit, ItemStack prototype) {
        if (prototype == null || prototype.isEmpty()) return 0;
        int limit = Math.min(inventoryLimit, prototype.getMaxStackSize());
        if (limit <= 0) return 0;
        long total = 0;
        for (ItemStack slot : storage) {
            if (slot == null || slot.isEmpty()) {
                total += limit;
            } else if (prototype.isSimilar(slot)) {
                total += Math.max(0, limit - slot.getAmount());
            }
            if (total >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) total;
    }
}
