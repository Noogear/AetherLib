package com.aether.trigger.builtin;

import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.InventoryOps;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.TriggerChannelRegistrar;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.SmithItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.aether.trigger.builtin.VanillaTriggerChannels.*;
import static com.aether.trigger.builtin.VanillaTriggerExtractors.*;

/** Crafting, smelting, enchanting, brewing, and item-lifecycle vanilla trigger channels. */
final class InventoryChannels {

    private static final Set<String> ENCHANT_KEYS = Set.of(
            "item", "exp_cost", "enchants", "enchant_levels", "max_level", "world", "x", "y", "z");

    private static final FactExtractor<InventoryClickEvent> CLICK_RESULT_EXTRACTOR = itemExtractor(InventoryClickEvent::getCurrentItem);
    private static final FactExtractor<EntityPickupItemEvent> PICKUP_EXTRACTOR = itemExtractor(e -> e.getItem().getItemStack());
    private static final FactExtractor<PlayerDropItemEvent> DROP_EXTRACTOR = itemExtractor(e -> e.getItemDrop().getItemStack());
    private static final FactExtractor<PlayerItemBreakEvent> ITEM_BREAK_EXTRACTOR = itemExtractor(PlayerItemBreakEvent::getBrokenItem);
    private static final FactExtractor<PlayerItemMendEvent> ITEM_MEND_EXTRACTOR = itemExtractor(PlayerItemMendEvent::getItem);

    private static final FactExtractor<FurnaceExtractEvent> SMELT_EXTRACTOR =
            MapFactExtractor.<FurnaceExtractEvent>builder(ITEM_KEYS)
                    .actorLoc(FurnaceExtractEvent::getPlayer)
                    .item((e, s) -> s.hasCachedItem() ? s.cachedItem() : s.cacheItem(e.getItemStack()))
                    .raw("item", (e, s) -> itemFact(s.hasCachedItem() ? s.cachedItem() : s.cacheItem(e.getItemStack())))
                    .intFact("amount", (e, _) -> e.getItemAmount())
                    .build();

    private static final FactExtractor<EnchantItemEvent> ENCHANT_EXTRACTOR =
            MapFactExtractor.<EnchantItemEvent>builder(ENCHANT_KEYS)
                    .actorLoc(EnchantItemEvent::getEnchanter)
                    .item((e, _) -> e.getItem())
                    .raw("item", (e, _) -> itemFact(e.getItem()))
                    .intFact("exp_cost", (e, _) -> e.getExpLevelCost())
                    .raw("enchants", (e, _) -> e.getEnchantsToAdd())
                    .str("enchants", (e, _) -> formatEnchantKeys(e.getEnchantsToAdd()))
                    .raw("enchant_levels", (e, _) -> e.getEnchantsToAdd())
                    .str("enchant_levels", (e, _) -> formatEnchantLevels(e.getEnchantsToAdd()))
                    .intFact("max_level", (e, _) -> maxEnchantLevel(e.getEnchantsToAdd()))
                    .build();

    private static final FactExtractor<PlayerItemConsumeEvent> CONSUME_EXTRACTOR =
            potionExtractor((e, _) -> e.getItem(), PlayerItemConsumeEvent::getPlayer, null);

    private static final FactExtractor<BrewEvent> BREW_EXTRACTOR = potionExtractor(
            (e, s) -> {
                int idx = s.slotIndex();
                List<ItemStack> results = e.getResults();
                return idx >= 0 && idx < results.size() ? results.get(idx) : null;
            },
            null,
            BrewEvent::getBlock
    );

    private InventoryChannels() {}

    static void register(TriggerChannelRegistrar registrar, @Nullable BrewingOwnerTracker brewing) {
        ParamSpec items = ParamSpec.list("items", false, ParamType.ITEM_SPEC);

        registrar.register(vt(CRAFT_ITEM, "crafting", List.of(items)), CraftItemEvent.class, (event, sink) -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty() || event.getAction() == InventoryAction.NOTHING) return;
            int amount = computeMatrixResultAmount(player, result, event.getInventory().getMatrix(), event.isShiftClick());
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(SMELT_ITEM, "crafting", List.of(items)), FurnaceExtractEvent.class, (event, sink) -> {
            if (event.getItemAmount() > 0) sink.emit(event.getPlayer(), null, event.getItemAmount());
        }, SMELT_EXTRACTOR);
        registrar.register(vt(ENCHANT_ITEM, "crafting", List.of(items)), EnchantItemEvent.class,
                (event, sink) -> sink.emit(event.getEnchanter(), null, 1.0), ENCHANT_EXTRACTOR);
        registrar.register(vt(ITEM_CONSUME, "items", List.of(items)), PlayerItemConsumeEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), CONSUME_EXTRACTOR);
        registrar.register(vt(BREW, "crafting", List.of(items)), BrewEvent.class, (event, sink) -> {
            if (brewing == null || Bukkit.getServer() == null) return;
            UUID ownerId = brewing.ownerOf(event.getBlock());
            if (ownerId == null) return;
            Player owner = Bukkit.getPlayer(ownerId);
            if (owner == null) return;
            List<ItemStack> results = event.getResults();
            for (int i = 0, n = results.size(); i < n; i++) {
                ItemStack stack = results.get(i);
                if (stack != null && !stack.isEmpty()) sink.emit(owner, null, stack.getAmount(), i);
            }
        }, BREW_EXTRACTOR);
        registrar.register(vt(SMITH_ITEM, "crafting", List.of(items)), SmithItemEvent.class, (event, sink) -> {
            if (!(event.getWhoClicked() instanceof Player player)) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty() || !isResultTakeAction(event.getAction())) return;
            int amount = computeMatrixResultAmount(player, result, new ItemStack[]{
                    event.getInventory().getInputTemplate(),
                    event.getInventory().getInputMineral(),
                    event.getInventory().getInputEquipment()
            }, event.isShiftClick());
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(ANVIL_USE, "crafting", List.of(items)), InventoryClickEvent.class, (event, sink) -> {
            if (event.getInventory().getType() != InventoryType.ANVIL
                    || event.getSlotType() != InventoryType.SlotType.RESULT
                    || !(event.getWhoClicked() instanceof Player player)
                    || !isResultTakeAction(event.getAction())) return;
            ItemStack result = event.getCurrentItem();
            if (result != null && !result.isEmpty()) sink.emit(player, null, result.getAmount());
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(STONECUT, "crafting", List.of(items)), InventoryClickEvent.class, (event, sink) -> {
            if (event.getInventory().getType() != InventoryType.STONECUTTER
                    || event.getSlotType() != InventoryType.SlotType.RESULT
                    || !(event.getWhoClicked() instanceof Player player)
                    || !isResultTakeAction(event.getAction())) return;
            ItemStack result = event.getCurrentItem();
            if (result == null || result.isEmpty()) return;
            int amount = result.getAmount();
            if (event.isShiftClick()) {
                ItemStack input = event.getInventory().getItem(0);
                int crafts = input == null || input.isEmpty() ? 1 : input.getAmount();
                var inv = player.getInventory();
                int fit = InventoryOps.maxFit(inv.getStorageContents(), inv.getMaxStackSize(), result);
                amount = (int) Math.min((long) crafts * amount, fit);
            }
            if (amount > 0) sink.emit(player, null, amount);
        }, CLICK_RESULT_EXTRACTOR);
        registrar.register(vt(PICKUP_ITEM, "items", List.of(items)), EntityPickupItemEvent.class, (event, sink) -> {
            if (event.getEntity() instanceof Player player) {
                int amount = event.getItem().getItemStack().getAmount();
                if (amount > 0) sink.emit(player, null, amount);
            }
        }, PICKUP_EXTRACTOR);
        registrar.register(vt(DROP_ITEM, "items", List.of(items)), PlayerDropItemEvent.class, (event, sink) -> {
            int amount = event.getItemDrop().getItemStack().getAmount();
            if (amount > 0) sink.emit(event.getPlayer(), null, amount);
        }, DROP_EXTRACTOR);
        registrar.register(vt(ITEM_BREAK, "items", List.of(items)), PlayerItemBreakEvent.class,
                (event, sink) -> sink.emit(event.getPlayer(), null, 1.0), ITEM_BREAK_EXTRACTOR);
        registrar.register(vt(ITEM_MEND, "items", List.of(items)), PlayerItemMendEvent.class, (event, sink) -> {
            if (event.getRepairAmount() > 0) sink.emit(event.getPlayer(), null, event.getRepairAmount());
        }, ITEM_MEND_EXTRACTOR);
    }

    private static int computeMatrixResultAmount(Player player, ItemStack result, ItemStack[] matrix, boolean shiftClick) {
        int amount = result.getAmount();
        if (!shiftClick) return amount;
        int crafts = Integer.MAX_VALUE;
        for (ItemStack ingredient : matrix) {
            if (ingredient != null && !ingredient.isEmpty()) crafts = Math.min(crafts, ingredient.getAmount());
        }
        if (crafts != Integer.MAX_VALUE && crafts > 0) {
            var inventory = player.getInventory();
            int fit = InventoryOps.maxFit(inventory.getStorageContents(), inventory.getMaxStackSize(), result);
            amount = (int) Math.min((long) crafts * amount, fit);
        }
        return amount;
    }

    private static boolean isResultTakeAction(InventoryAction action) {
        return switch (action) {
            case PICKUP_ALL, PICKUP_HALF, PICKUP_SOME, PICKUP_ONE,
                    MOVE_TO_OTHER_INVENTORY, HOTBAR_SWAP,
                    DROP_ONE_SLOT, DROP_ALL_SLOT -> true;
            default -> false;
        };
    }
}
