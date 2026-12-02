package com.aether.runtime.inventory;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;

/**
 * Safe player inventory insertion helpers with natural world-drop fallback for overflow items.
 */
public final class InventoryDrops {

    private InventoryDrops() {
    }

    public static List<ItemStack> giveOrKeepRemainder(Player player, List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(items.toArray(ItemStack[]::new));
        if (leftovers.isEmpty()) {
            return List.of();
        }
        return List.copyOf(leftovers.values());
    }

    public static void giveOrDropAtPlayer(Player player, List<ItemStack> items) {
        List<ItemStack> rem = giveOrKeepRemainder(player, items);
        if (!rem.isEmpty()) {
            Location loc = player.getLocation();
            World world = loc.getWorld();
            if (world != null) {
                for (ItemStack stack : rem) {
                    world.dropItemNaturally(loc, stack);
                }
            }
        }
    }
}
