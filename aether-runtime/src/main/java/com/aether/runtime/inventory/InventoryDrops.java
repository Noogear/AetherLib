package com.aether.runtime.inventory;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

/**
 * Paper/Folia-native inventory insertion, stack splitting, and frame-paced world-drop helpers.
 */
public final class InventoryDrops {

    public static final int DEFAULT_MAX_RAW_STACKS_PER_TICK = 256;

    private InventoryDrops() {
    }

    public static boolean isEmpty(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty();
    }

    public static List<ItemStack> splitToStacks(ItemStack template, int totalAmount) {
        if (isEmpty(template) || totalAmount <= 0) {
            return List.of();
        }
        int maxStack = Math.max(1, template.getMaxStackSize());
        if (totalAmount <= maxStack) {
            ItemStack single = template.clone();
            single.setAmount(totalAmount);
            return List.of(single);
        }

        int fullStacks = totalAmount / maxStack;
        int remainder = totalAmount % maxStack;
        List<ItemStack> result = new ArrayList<>(fullStacks + (remainder > 0 ? 1 : 0));
        for (int i = 0; i < fullStacks; i++) {
            ItemStack stack = template.clone();
            stack.setAmount(maxStack);
            result.add(stack);
        }
        if (remainder > 0) {
            ItemStack stack = template.clone();
            stack.setAmount(remainder);
            result.add(stack);
        }
        return result;
    }

    public static List<ItemStack> giveOrKeepRemainder(Player player, Collection<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<ItemStack> nonEmpty = new ArrayList<>(items.size());
        for (ItemStack item : items) {
            if (!isEmpty(item)) {
                nonEmpty.add(item);
            }
        }
        if (nonEmpty.isEmpty()) {
            return List.of();
        }
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(nonEmpty.toArray(ItemStack[]::new));
        if (leftovers.isEmpty()) {
            return List.of();
        }
        return List.copyOf(leftovers.values());
    }

    public static void giveOrDropAtPlayer(Player player, List<ItemStack> items) {
        giveOrDropAtLocation(player, items, true, player.getLocation(), null);
    }

    public static void giveOrDropAtLocation(
            @Nullable Player player,
            Collection<ItemStack> items,
            boolean autoCollect,
            Location location
    ) {
        giveOrDropAtLocation(player, items, autoCollect, location, null);
    }

    /**
     * Inserts items into {@code player}'s inventory when {@code autoCollect} is enabled, then
     * drops any overflow at {@code location}. If {@code customDropper} is provided and returns
     * {@code true} for a stack, native raw stack splitting is skipped for that stack.
     */
    public static void giveOrDropAtLocation(
            @Nullable Player player,
            Collection<ItemStack> items,
            boolean autoCollect,
            Location location,
            @Nullable BiPredicate<Location, ItemStack> customDropper
    ) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Collection<ItemStack> toDrop = items;
        if (autoCollect && player != null) {
            List<ItemStack> leftovers = giveOrKeepRemainder(player, items);
            if (leftovers.isEmpty()) {
                return;
            }
            toDrop = leftovers;
        }

        World world = location.getWorld();
        if (world == null) {
            return;
        }
        for (ItemStack item : toDrop) {
            if (isEmpty(item)) {
                continue;
            }
            if (customDropper != null && customDropper.test(location, item)) {
                continue;
            }
            for (ItemStack split : splitToStacks(item, item.getAmount())) {
                world.dropItemNaturally(location, split);
            }
        }
    }

    /**
     * Gives as much of {@code totalAmount} of {@code template} to {@code player} as fits,
     * returning the remaining undelivered quantity.
     */
    public static BigInteger giveBigAmountToPlayer(Player player, ItemStack template, BigInteger totalAmount) {
        if (isEmpty(template) || totalAmount.signum() <= 0) {
            return BigInteger.ZERO;
        }
        BigInteger remaining = totalAmount;
        int maxStack = Math.max(1, template.getMaxStackSize());
        BigInteger maxStackBig = BigInteger.valueOf(maxStack);
        while (remaining.signum() > 0) {
            int batch = remaining.min(maxStackBig).intValueExact();
            ItemStack toGive = template.clone();
            toGive.setAmount(batch);
            Map<Integer, ItemStack> overflow = player.getInventory().addItem(toGive);
            if (!overflow.isEmpty()) {
                int unadded = 0;
                for (ItemStack stack : overflow.values()) {
                    unadded += stack.getAmount();
                }
                int added = Math.max(0, batch - unadded);
                remaining = remaining.subtract(BigInteger.valueOf(added));
                break;
            }
            remaining = remaining.subtract(BigInteger.valueOf(batch));
        }
        return remaining;
    }

    /**
     * Drops potentially huge item counts safely across Folia region ticks without stalling a tick.
     */
    public static void dropRawStacksSafely(
            @Nullable Plugin plugin,
            Location location,
            ItemStack template,
            BigInteger remainingItems,
            int initialStacksBudget
    ) {
        dropRawStacksSafely(plugin, location, template, remainingItems, initialStacksBudget, DEFAULT_MAX_RAW_STACKS_PER_TICK);
    }

    public static void dropRawStacksSafely(
            @Nullable Plugin plugin,
            Location location,
            ItemStack template,
            BigInteger remainingItems,
            int initialStacksBudget,
            int maxStacksPerTick
    ) {
        World world = location.getWorld();
        if (world == null || isEmpty(template) || remainingItems.signum() <= 0 || initialStacksBudget <= 0) {
            return;
        }
        int perTick = Math.max(1, maxStacksPerTick);
        int maxStack = Math.max(1, template.getMaxStackSize());
        BigInteger stackSizeBig = BigInteger.valueOf(maxStack);
        BigInteger[] div = remainingItems.divideAndRemainder(stackSizeBig);
        long totalFullStacks = div[0].min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact();
        int remainder = div[1].intValueExact();

        long budget = initialStacksBudget == Integer.MAX_VALUE ? Long.MAX_VALUE : initialStacksBudget;
        long immediateFull = Math.min(totalFullStacks, Math.min(budget, perTick));
        for (long i = 0; i < immediateFull; i++) {
            ItemStack drop = template.clone();
            drop.setAmount(maxStack);
            world.dropItemNaturally(location, drop);
        }

        long leftFull = totalFullStacks - immediateFull;
        long leftBudget = budget == Long.MAX_VALUE ? Long.MAX_VALUE : budget - immediateFull;

        if (leftFull == 0 && remainder > 0 && leftBudget > 0) {
            ItemStack drop = template.clone();
            drop.setAmount(remainder);
            world.dropItemNaturally(location, drop);
            return;
        }

        if (leftFull <= 0 || leftBudget <= 0 || plugin == null || !plugin.isEnabled()) {
            return;
        }

        final long[] state = new long[]{leftFull, leftBudget};
        final int remCount = remainder;
        Bukkit.getRegionScheduler().runAtFixedRate(plugin, location, task -> {
            if (!location.isChunkLoaded()) {
                task.cancel();
                return;
            }
            long batch = Math.min(state[0], Math.min(state[1], perTick));
            for (long i = 0; i < batch; i++) {
                ItemStack drop = template.clone();
                drop.setAmount(maxStack);
                world.dropItemNaturally(location, drop);
            }
            state[0] -= batch;
            if (state[1] != Long.MAX_VALUE) {
                state[1] -= batch;
            }
            if (state[0] <= 0) {
                if (remCount > 0 && state[1] > 0) {
                    ItemStack drop = template.clone();
                    drop.setAmount(remCount);
                    world.dropItemNaturally(location, drop);
                }
                task.cancel();
            } else if (state[1] <= 0) {
                task.cancel();
            }
        }, 1L, 1L);
    }
}
