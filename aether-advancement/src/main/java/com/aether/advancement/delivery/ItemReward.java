package com.aether.advancement.delivery;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.trigger.action.TriggerActionLibrary;
import org.bukkit.inventory.ItemStack;

@FunctionalInterface
public interface ItemReward extends Action {
    ItemStack resolve(EvalContext context);

    @Override
    default ActionResult execute(EvalContext context) {
        if (context.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
        try {
            ItemStack stack = resolve(context);
            if (stack == null) return ActionResult.fail("INVALID_REWARD_ITEM", null);
            return TriggerActionLibrary.GiveItem.give(context, stack);
        } catch (IllegalArgumentException invalid) {
            return ActionResult.fail("INVALID_REWARD_ITEM", null);
        }
    }
}
