package com.aether.action.delivery;

import com.aether.action.ActionResult;

import java.util.function.Supplier;

public final class DirectDeliveryChannel implements RewardDeliveryChannel {
    @Override
    public DeliveryResult deliver(DeliveryRequest request, Supplier<Boolean> reserve) {
        var player = request.context().player();
        if (player == null || !player.isOnline()) return DeliveryResult.FAILED;
        if (!request.itemPreview().isEmpty()
                && !fits(player.getInventory().getStorageContents(), player.getInventory().getMaxStackSize(),
                request.itemPreview())) return DeliveryResult.OVERFLOW;
        if (!reserve.get()) return DeliveryResult.FAILED;
        return request.reactionPlan().execute(request.context()) instanceof ActionResult.Fail
                ? DeliveryResult.FAILED : DeliveryResult.DELIVERED;
    }

    private static boolean fits(org.bukkit.inventory.ItemStack[] storage, int inventoryLimit,
                                java.util.List<org.bukkit.inventory.ItemStack> incoming) {
        if (incoming == null || incoming.isEmpty()) return true;
        if (storage == null || inventoryLimit <= 0) {
            for (var item : incoming) {
                if (item != null && !item.isEmpty()) return false;
            }
            return true;
        }
        int[] count = new int[storage.length];
        var slots = storage.clone();
        for (int slot = 0; slot < storage.length; slot++) {
            var existing = storage[slot];
            if (existing != null && !existing.isEmpty()) count[slot] = existing.getAmount();
        }
        for (var item : incoming) {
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
}
