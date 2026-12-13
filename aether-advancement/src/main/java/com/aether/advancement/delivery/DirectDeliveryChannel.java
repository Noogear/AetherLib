package com.aether.advancement.delivery;

import com.aether.action.ActionResult;
import com.aether.item.InventoryOps;

import java.util.function.Supplier;

public final class DirectDeliveryChannel implements RewardDeliveryChannel {
    @Override
    public DeliveryResult deliver(DeliveryRequest request, Supplier<Boolean> reserve) {
        var player = request.context().player();
        if (player == null || !player.isOnline()) return DeliveryResult.FAILED;
        if (!request.itemPreview().isEmpty()
                && !InventoryOps.fits(player.getInventory().getStorageContents(), player.getInventory().getMaxStackSize(),
                request.itemPreview())) return DeliveryResult.OVERFLOW;
        if (!reserve.get()) return DeliveryResult.FAILED;
        return request.reactionPlan().execute(request.context()) instanceof ActionResult.Fail
                ? DeliveryResult.FAILED : DeliveryResult.DELIVERED;
    }

}
