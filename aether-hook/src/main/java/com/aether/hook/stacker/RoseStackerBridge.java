package com.aether.hook.stacker;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

/**
 * Zero-hard-dependency {@link MethodHandle} bridge for {@code RoseStacker} supporting stacked ground items
 * (query, mutate, remove, and pre-stacked drops) and stacked living entities (query and partial stack reduction).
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

    /**
     * Drops a pre-stacked ground item via {@code RoseStackerAPI#dropItemStack} to prevent entity floods
     * when breaking high-capacity storage chests.
     *
     * @return {@code true} if RoseStacker handled the drop; {@code false} to fall back to vanilla drops
     */
    public static boolean dropStackedItem(@Nullable Location location, @Nullable ItemStack itemStack, int amount) {
        if (location == null || location.getWorld() == null || itemStack == null || itemStack.getType().isAir() || amount <= 0) {
            return false;
        }
        Handles h = resolveHandles();
        if (h == null || h.dropItemStack == null) {
            return false;
        }
        try {
            Object api = h.getInstance.invoke();
            if (api == null) {
                return false;
            }
            ItemStack single = itemStack.clone();
            single.setAmount(1);
            Object dropped = switch (h.dropItemStackArity) {
                case 4 -> h.dropItemStack.invoke(api, single, amount, location, true);
                case 3 -> h.dropItemStack.invoke(api, single, amount, location);
                default -> null;
            };
            return dropped != null;
        } catch (Throwable ignored) {
            return false;
        }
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

    public static boolean isEntityStacked(@Nullable LivingEntity entity) {
        return getEntityStackSize(entity) > 1;
    }

    /**
     * Decreases a stacked entity's stack size by {@code count} (up to {@code stackSize - 1} if keeping alive,
     * or removing the entire stack when {@code count >= stackSize}).
     *
     * @return actual stack count removed, or {@code 0} if not stacked or unsupported
     */
    public static int decreaseEntityStack(@Nullable LivingEntity entity, int count) {
        if (entity == null || count <= 0) {
            return 0;
        }
        Handles h = resolveHandles();
        if (h == null || h.getStackedEntity == null || h.entityGetStackSize == null) {
            return 0;
        }
        try {
            Object api = h.getInstance.invoke();
            if (api == null) {
                return 0;
            }
            Object stacked = h.getStackedEntity.invoke(api, entity);
            if (stacked == null) {
                return 0;
            }
            int current = (int) h.entityGetStackSize.invoke(stacked);
            if (current <= 1) {
                return 0;
            }
            int removed = Math.min(count, current);
            int remaining = current - removed;
            if (remaining <= 0) {
                if (h.removeEntityStack != null) {
                    h.removeEntityStack.invoke(api, stacked);
                    return removed;
                }
                if (h.entityIncreaseStackSize != null) {
                    h.entityIncreaseStackSize.invoke(stacked, -removed, true);
                    return removed;
                }
                return 0;
            }
            if (h.entityIncreaseStackSize != null) {
                h.entityIncreaseStackSize.invoke(stacked, -removed, true);
                return removed;
            }
            if (h.entitySetStackSize != null) {
                h.entitySetStackSize.invoke(stacked, remaining);
                return removed;
            }
        } catch (Throwable ignored) {
        }
        return 0;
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
            MethodHandle dropItemStack = null;
            int dropArity = 0;
            try {
                Class<?> stackedItemClass = Class.forName("dev.rosewood.rosestacker.stack.StackedItem");
                getStackedItem = lookup.findVirtual(apiClass, "getStackedItem", MethodType.methodType(stackedItemClass, Item.class));
                itemGetStackSize = lookup.findVirtual(stackedItemClass, "getStackSize", MethodType.methodType(int.class));
                itemSetStackSize = lookup.findVirtual(stackedItemClass, "setStackSize", MethodType.methodType(void.class, int.class));
                removeItemStack = lookup.findVirtual(apiClass, "removeItemStack", MethodType.methodType(void.class, stackedItemClass));
                for (Method m : apiClass.getMethods()) {
                    if (!"dropItemStack".equals(m.getName())) {
                        continue;
                    }
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length == 4
                            && params[0] == ItemStack.class
                            && params[1] == int.class
                            && params[2] == Location.class
                            && params[3] == boolean.class) {
                        dropItemStack = lookup.unreflect(m);
                        dropArity = 4;
                        break;
                    }
                    if (params.length == 3
                            && params[0] == ItemStack.class
                            && params[1] == int.class
                            && params[2] == Location.class) {
                        dropItemStack = lookup.unreflect(m);
                        dropArity = 3;
                    }
                }
            } catch (Throwable ignored) {
            }

            MethodHandle getStackedEntity = null;
            MethodHandle entityGetStackSize = null;
            MethodHandle entityIncreaseStackSize = null;
            MethodHandle entitySetStackSize = null;
            MethodHandle removeEntityStack = null;
            try {
                Class<?> stackedEntityClass = Class.forName("dev.rosewood.rosestacker.stack.StackedEntity");
                getStackedEntity = lookup.findVirtual(apiClass, "getStackedEntity", MethodType.methodType(stackedEntityClass, LivingEntity.class));
                entityGetStackSize = lookup.findVirtual(stackedEntityClass, "getStackSize", MethodType.methodType(int.class));
                try {
                    entityIncreaseStackSize = lookup.findVirtual(stackedEntityClass, "increaseStackSize", MethodType.methodType(void.class, int.class, boolean.class));
                } catch (Throwable ignored) {
                }
                try {
                    entitySetStackSize = lookup.findVirtual(stackedEntityClass, "setStackSize", MethodType.methodType(void.class, int.class));
                } catch (Throwable ignored) {
                }
                try {
                    removeEntityStack = lookup.findVirtual(apiClass, "removeEntityStack", MethodType.methodType(void.class, stackedEntityClass));
                } catch (Throwable ignored) {
                }
            } catch (Throwable ignored) {
            }

            Handles resolved = new Handles(
                    getInstance,
                    getStackedItem,
                    itemGetStackSize,
                    itemSetStackSize,
                    removeItemStack,
                    dropItemStack,
                    dropArity,
                    getStackedEntity,
                    entityGetStackSize,
                    entityIncreaseStackSize,
                    entitySetStackSize,
                    removeEntityStack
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
            @Nullable MethodHandle dropItemStack,
            int dropItemStackArity,
            @Nullable MethodHandle getStackedEntity,
            @Nullable MethodHandle entityGetStackSize,
            @Nullable MethodHandle entityIncreaseStackSize,
            @Nullable MethodHandle entitySetStackSize,
            @Nullable MethodHandle removeEntityStack
    ) {
    }
}
