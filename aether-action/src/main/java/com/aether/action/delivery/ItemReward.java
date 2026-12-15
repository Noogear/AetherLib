package com.aether.action.delivery;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Map;

@FunctionalInterface
public interface ItemReward extends Action {
    ItemStack resolve(EvalContext context);

    @Override
    default ActionResult execute(EvalContext context) {
        Player player = context.player();
        if (player == null) return ActionResult.fail("PLAYER_REQUIRED", null);
        try {
            ItemStack stack = resolve(context);
            if (stack == null || stack.isEmpty() || stack.getAmount() <= 0) {
                return ActionResult.fail("INVALID_REWARD_ITEM", null);
            }
            giveOrDrop(player, stack);
            return ActionResult.CONTINUE;
        } catch (IllegalArgumentException invalid) {
            return ActionResult.fail("INVALID_REWARD_ITEM", null);
        }
    }

    static void giveOrDrop(Player player, ItemStack stack) {
        Inventory inventory = player.getInventory();
        ItemStack remaining = stack.clone();
        Map<Integer, ItemStack> overflow = inventory.addItem(remaining);
        if (overflow.isEmpty() || player.getWorld() == null) return;
        for (ItemStack leftover : overflow.values()) {
            if (leftover == null || leftover.isEmpty() || leftover.getAmount() <= 0) continue;
            player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
    }
}
