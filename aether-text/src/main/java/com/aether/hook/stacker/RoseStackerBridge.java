package com.aether.hook.stacker;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

/**
 * Zero-hard-dependency {@link MethodHandle} ({@code invokeExact}) bridge for {@code RoseStacker}.
 * Caches the API singleton bound to the live {@link Plugin} instance so reloads self-invalidate.
 */
public final class RoseStackerBridge {

    private static volatile @Nullable Handles cachedHandles;
    private static volatile @Nullable Plugin failedPlugin;

    private RoseStackerBridge() {}

    public static boolean isAvailable() {
        return Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("RoseStacker");
    }

    public static void invalidateCache() {
        cachedHandles = null;
        failedPlugin = null;
    }

    public static int getItemAmount(@Nullable Item item) {
        if (item == null) return 0;
        Handles h = resolveHandles();
        if (h != null && h.getStackedItem != null && h.itemGetStackSize != null) {
            try {
                Object stacked = (Object) h.getStackedItem.invokeExact(h.api, item);
                if (stacked != null) {
                    int size = (int) h.itemGetStackSize.invokeExact(stacked);
                    if (size > 0) return size;
                }
            } catch (Throwable ignored) {}
        }
        return item.getItemStack().getAmount();
    }

    public static void setItemAmount(@Nullable Item item, int amount) {
        if (item == null) return;
        if (amount <= 0) {
            removeItem(item);
            return;
        }
        Handles h = resolveHandles();
        if (h != null && h.getStackedItem != null && h.itemSetStackSize != null) {
            try {
                Object stacked = (Object) h.getStackedItem.invokeExact(h.api, item);
                if (stacked != null) {
                    h.itemSetStackSize.invokeExact(stacked, amount);
                    return;
                }
            } catch (Throwable ignored) {}
        }
        ItemStack stack = item.getItemStack().clone();
        stack.setAmount(Math.min(stack.getMaxStackSize(), amount));
        item.setItemStack(stack);
    }

    public static void removeItem(@Nullable Item item) {
        if (item == null) return;
        Handles h = resolveHandles();
        if (h != null && h.getStackedItem != null && h.removeItemStack != null) {
            try {
                Object stacked = (Object) h.getStackedItem.invokeExact(h.api, item);
                if (stacked != null) {
                    h.removeItemStack.invokeExact(h.api, stacked);
                    return;
                }
            } catch (Throwable ignored) {}
        }
        item.remove();
    }

    public static boolean dropStackedItem(@Nullable Location location, @Nullable ItemStack itemStack, int amount) {
        if (location == null || location.getWorld() == null || itemStack == null || itemStack.getType().isAir() || amount <= 0) {
            return false;
        }
        Handles h = resolveHandles();
        if (h == null || h.dropItemStack == null) return false;
        try {
            ItemStack single = itemStack.clone();
            single.setAmount(1);
            Object dropped = switch (h.dropItemStackArity) {
                case 4 -> (Object) h.dropItemStack.invokeExact(h.api, single, amount, location, true);
                case 3 -> (Object) h.dropItemStack.invokeExact(h.api, single, amount, location);
                default -> null;
            };
            return dropped != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int getEntityStackSize(@Nullable LivingEntity entity) {
        if (entity == null) return 0;
        Handles h = resolveHandles();
        if (h != null && h.getStackedEntity != null && h.entityGetStackSize != null) {
            try {
                Object stacked = (Object) h.getStackedEntity.invokeExact(h.api, entity);
                if (stacked != null) {
                    int size = (int) h.entityGetStackSize.invokeExact(stacked);
                    if (size > 0) return size;
                }
            } catch (Throwable ignored) {}
        }
        return 1;
    }

    public static boolean isEntityStacked(@Nullable LivingEntity entity) {
        return getEntityStackSize(entity) > 1;
    }

    public static int decreaseEntityStack(@Nullable LivingEntity entity, int count) {
        if (entity == null || count <= 0) return 0;
        Handles h = resolveHandles();
        if (h == null || h.getStackedEntity == null || h.entityGetStackSize == null) return 0;
        try {
            Object stacked = (Object) h.getStackedEntity.invokeExact(h.api, entity);
            if (stacked == null) return 0;
            int current = (int) h.entityGetStackSize.invokeExact(stacked);
            if (current <= 1) return 0;
            int removed = Math.min(count, current);
            int remaining = current - removed;
            if (remaining <= 0 && h.removeEntityStack != null) {
                h.removeEntityStack.invokeExact(h.api, stacked);
                return removed;
            }
            if (h.entityIncreaseStackSize != null) {
                h.entityIncreaseStackSize.invokeExact(stacked, -removed, true);
                return removed;
            }
            if (remaining > 0 && h.entitySetStackSize != null) {
                h.entitySetStackSize.invokeExact(stacked, remaining);
                return removed;
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private static @Nullable Handles resolveHandles() {
        Handles current = cachedHandles;
        if (current != null) {
            if (current.plugin.isEnabled()) return current;
            cachedHandles = null;
        }
        if (Bukkit.getServer() == null) return null;
        Plugin plugin = Bukkit.getPluginManager().getPlugin("RoseStacker");
        if (plugin == null || !plugin.isEnabled() || plugin == failedPlugin) return null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Class<?> apiClass = Class.forName("dev.rosewood.rosestacker.api.RoseStackerAPI");
            Object api = lookup.findStatic(apiClass, "getInstance", MethodType.methodType(apiClass)).invoke();
            if (api == null) return null;

            MethodHandle getStackedItem = null, itemGetStackSize = null, itemSetStackSize = null, removeItemStack = null, dropItemStack = null;
            int dropArity = 0;
            try {
                Class<?> itemCls = Class.forName("dev.rosewood.rosestacker.stack.StackedItem");
                getStackedItem = lookup.findVirtual(apiClass, "getStackedItem", MethodType.methodType(itemCls, Item.class))
                        .asType(MethodType.methodType(Object.class, Object.class, Item.class));
                itemGetStackSize = lookup.findVirtual(itemCls, "getStackSize", MethodType.methodType(int.class))
                        .asType(MethodType.methodType(int.class, Object.class));
                itemSetStackSize = lookup.findVirtual(itemCls, "setStackSize", MethodType.methodType(void.class, int.class))
                        .asType(MethodType.methodType(void.class, Object.class, int.class));
                removeItemStack = lookup.findVirtual(apiClass, "removeItemStack", MethodType.methodType(void.class, itemCls))
                        .asType(MethodType.methodType(void.class, Object.class, Object.class));
                for (Method m : apiClass.getMethods()) {
                    if (!"dropItemStack".equals(m.getName())) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 4 && p[0] == ItemStack.class && p[1] == int.class && p[2] == Location.class && p[3] == boolean.class) {
                        dropItemStack = lookup.unreflect(m).asType(MethodType.methodType(Object.class, Object.class, ItemStack.class, int.class, Location.class, boolean.class));
                        dropArity = 4;
                        break;
                    }
                    if (p.length == 3 && p[0] == ItemStack.class && p[1] == int.class && p[2] == Location.class) {
                        dropItemStack = lookup.unreflect(m).asType(MethodType.methodType(Object.class, Object.class, ItemStack.class, int.class, Location.class));
                        dropArity = 3;
                    }
                }
            } catch (Throwable ignored) {}

            MethodHandle getStackedEntity = null, entityGetStackSize = null, entityIncreaseStackSize = null, entitySetStackSize = null, removeEntityStack = null;
            try {
                Class<?> entCls = Class.forName("dev.rosewood.rosestacker.stack.StackedEntity");
                getStackedEntity = lookup.findVirtual(apiClass, "getStackedEntity", MethodType.methodType(entCls, LivingEntity.class))
                        .asType(MethodType.methodType(Object.class, Object.class, LivingEntity.class));
                entityGetStackSize = lookup.findVirtual(entCls, "getStackSize", MethodType.methodType(int.class))
                        .asType(MethodType.methodType(int.class, Object.class));
                entityIncreaseStackSize = findOptional(lookup, entCls, "increaseStackSize",
                        MethodType.methodType(void.class, int.class, boolean.class),
                        MethodType.methodType(void.class, Object.class, int.class, boolean.class));
                entitySetStackSize = findOptional(lookup, entCls, "setStackSize",
                        MethodType.methodType(void.class, int.class),
                        MethodType.methodType(void.class, Object.class, int.class));
                removeEntityStack = findOptional(lookup, apiClass, "removeEntityStack",
                        MethodType.methodType(void.class, entCls),
                        MethodType.methodType(void.class, Object.class, Object.class));
            } catch (Throwable ignored) {}

            Handles resolved = new Handles(plugin, api, getStackedItem, itemGetStackSize, itemSetStackSize,
                    removeItemStack, dropItemStack, dropArity, getStackedEntity, entityGetStackSize,
                    entityIncreaseStackSize, entitySetStackSize, removeEntityStack);
            cachedHandles = resolved;
            return resolved;
        } catch (Throwable ignored) {
            failedPlugin = plugin;
            return null;
        }
    }

    private static @Nullable MethodHandle findOptional(MethodHandles.Lookup lookup, Class<?> owner,
                                                       String name, MethodType target, MethodType erased) {
        try {
            return lookup.findVirtual(owner, name, target).asType(erased);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private record Handles(
            Plugin plugin,
            Object api,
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
    ) {}
}
