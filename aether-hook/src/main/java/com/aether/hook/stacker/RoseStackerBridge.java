package com.aether.hook.stacker;

import org.bukkit.Bukkit;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Zero-hard-dependency {@link MethodHandle} bridge for {@code RoseStacker} supporting both
 * {@code StackedItem} and {@code StackedEntity} APIs without requiring RoseStacker at compile time.
 */
public final class RoseStackerBridge {

    private static volatile @Nullable Handles cachedHandles;
    private static volatile boolean lookupFailed;

    private RoseStackerBridge() {
    }

    public static boolean isAvailable() {
        return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("RoseStacker");
    }

    public static void invalidateCache() {
        cachedHandles = null;
        lookupFailed = false;
    }

    public static int getItemAmount(@Nullable Item item) {
        if (item == null) {
            return 0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getStackedItem == null || h.itemGetStackSize == null) {
            return item.getItemStack().getAmount();
        }
        try {
            Object api = h.getInstance.invoke();
            if (api != null) {
                Object stacked = h.getStackedItem.invoke(api, item);
                if (stacked != null) {
                    int size = (int) h.itemGetStackSize.invoke(stacked);
                    if (size > 0) {
                        return size;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return item.getItemStack().getAmount();
    }

    public static void setItemAmount(@Nullable Item item, int amount) {
        if (item == null) {
            return;
        }
        if (amount <= 0) {
            removeItem(item);
            return;
        }
        Handles h = resolveHandles();
        if (h != null && h.getStackedItem != null && h.itemSetStackSize != null) {
            try {
                Object api = h.getInstance.invoke();
                if (api != null) {
                    Object stacked = h.getStackedItem.invoke(api, item);
                    if (stacked != null) {
                        h.itemSetStackSize.invoke(stacked, amount);
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        ItemStack stack = item.getItemStack().clone();
        stack.setAmount(Math.min(stack.getMaxStackSize(), amount));
        item.setItemStack(stack);
    }

    public static void removeItem(@Nullable Item item) {
        if (item == null) {
            return;
        }
        Handles h = resolveHandles();
        if (h != null && h.getStackedItem != null && h.removeItemStack != null) {
            try {
                Object api = h.getInstance.invoke();
                if (api != null) {
                    Object stacked = h.getStackedItem.invoke(api, item);
                    if (stacked != null) {
                        h.removeItemStack.invoke(api, stacked);
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        item.remove();
    }

    public static int getEntityStackSize(@Nullable LivingEntity entity) {
        if (entity == null) {
            return 0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getStackedEntity == null || h.entityGetStackSize == null) {
            return 1;
        }
        try {
            Object api = h.getInstance.invoke();
            if (api != null) {
                Object stacked = h.getStackedEntity.invoke(api, entity);
                if (stacked != null) {
                    int size = (int) h.entityGetStackSize.invoke(stacked);
                    if (size > 0) {
                        return size;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 1;
    }

    private static @Nullable Handles resolveHandles() {
        if (!isAvailable()) {
            return null;
        }
        Handles current = cachedHandles;
        if (current != null) {
            return current;
        }
        if (lookupFailed) {
            return null;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> apiClass = Class.forName("dev.rosewood.rosestacker.api.RoseStackerAPI");
            MethodHandle getInstance = lookup.findStatic(apiClass, "getInstance", MethodType.methodType(apiClass));

            MethodHandle getStackedItem = null;
            MethodHandle itemGetStackSize = null;
            MethodHandle itemSetStackSize = null;
            MethodHandle removeItemStack = null;
            try {
                Class<?> stackedItemClass = Class.forName("dev.rosewood.rosestacker.stack.StackedItem");
                getStackedItem = lookup.findVirtual(apiClass, "getStackedItem", MethodType.methodType(stackedItemClass, Item.class));
                itemGetStackSize = lookup.findVirtual(stackedItemClass, "getStackSize", MethodType.methodType(int.class));
                itemSetStackSize = lookup.findVirtual(stackedItemClass, "setStackSize", MethodType.methodType(void.class, int.class));
                removeItemStack = lookup.findVirtual(apiClass, "removeItemStack", MethodType.methodType(void.class, stackedItemClass));
            } catch (Throwable ignored) {
            }

            MethodHandle getStackedEntity = null;
            MethodHandle entityGetStackSize = null;
            try {
                Class<?> stackedEntityClass = Class.forName("dev.rosewood.rosestacker.stack.StackedEntity");
                getStackedEntity = lookup.findVirtual(apiClass, "getStackedEntity", MethodType.methodType(stackedEntityClass, LivingEntity.class));
                entityGetStackSize = lookup.findVirtual(stackedEntityClass, "getStackSize", MethodType.methodType(int.class));
            } catch (Throwable ignored) {
            }

            Handles resolved = new Handles(
                    getInstance,
                    getStackedItem,
                    itemGetStackSize,
                    itemSetStackSize,
                    removeItemStack,
                    getStackedEntity,
                    entityGetStackSize
            );
            cachedHandles = resolved;
            return resolved;
        } catch (Throwable ignored) {
            lookupFailed = true;
            return null;
        }
    }

    private record Handles(
            MethodHandle getInstance,
            @Nullable MethodHandle getStackedItem,
            @Nullable MethodHandle itemGetStackSize,
            @Nullable MethodHandle itemSetStackSize,
            @Nullable MethodHandle removeItemStack,
            @Nullable MethodHandle getStackedEntity,
            @Nullable MethodHandle entityGetStackSize
    ) {
    }
}
