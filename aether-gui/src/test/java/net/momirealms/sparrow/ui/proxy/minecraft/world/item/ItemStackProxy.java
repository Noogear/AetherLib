package net.momirealms.sparrow.ui.proxy.minecraft.world.item;

import org.bukkit.inventory.ItemStack;

public interface ItemStackProxy {
    ItemStackProxy INSTANCE = item -> ((ItemStack) item).isEmpty();

    boolean isEmpty(Object item);
}
