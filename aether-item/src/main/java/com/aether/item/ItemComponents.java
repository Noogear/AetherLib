package com.aether.item;

import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import com.destroystokyo.paper.profile.PlayerProfile;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.HashSet;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReferenceArray;

@SuppressWarnings("UnstableApiUsage")
public final class ItemComponents {
    private static final AtomicReferenceArray<ItemStack> DEFAULT_ITEMS =
            new AtomicReferenceArray<>(Material.values().length);

    private ItemComponents() {
    }

    public static ItemStack createStack(Material material, int amount) {
        return ItemStack.of(material, amount);
    }

    public static void setCustomName(ItemStack stack, Component name) {
        stack.setData(DataComponentTypes.CUSTOM_NAME, name);
    }

    public static @Nullable Component displayName(@Nullable ItemStack stack) {
        if (stack == null || isAir(stack.getType())) return null;
        Component custom = stack.getData(DataComponentTypes.CUSTOM_NAME);
        if (custom != null) return custom;
        return stack.isDataOverridden(DataComponentTypes.ITEM_NAME)
                ? stack.getData(DataComponentTypes.ITEM_NAME)
                : null;
    }

    public static @Nullable Key itemModel(@Nullable ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.isDataOverridden(DataComponentTypes.ITEM_MODEL)) {
            return null;
        }
        return stack.getData(DataComponentTypes.ITEM_MODEL);
    }

    public static @Nullable Key tooltipStyle(@Nullable ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasData(DataComponentTypes.TOOLTIP_STYLE)) {
            return null;
        }
        return stack.getData(DataComponentTypes.TOOLTIP_STYLE);
    }

    public static @Nullable CustomModelData customModelData(@Nullable ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasData(DataComponentTypes.CUSTOM_MODEL_DATA)) {
            return null;
        }
        return stack.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
    }

    public static List<Component> lore(ItemStack stack) {
        ItemLore lore = stack.getData(DataComponentTypes.LORE);
        return lore == null ? List.of() : lore.lines();
    }

    public static void setLore(ItemStack stack, List<Component> lines) {
        stack.setData(DataComponentTypes.LORE, ItemLore.lore(lines));
    }

    public static void appendLore(ItemStack stack, List<Component> extra) {
        var lines = new ArrayList<>(lore(stack));
        lines.addAll(extra);
        setLore(stack, lines);
    }

    public static void setProfile(ItemStack stack, PlayerProfile profile) {
        if (stack.getType() == Material.PLAYER_HEAD) {
            stack.setData(DataComponentTypes.PROFILE, ResolvableProfile.resolvableProfile(profile));
        }
    }

    public static void setGlintOverride(ItemStack stack, boolean glow) {
        stack.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, glow);
    }

    public static void setItemModel(ItemStack stack, NamespacedKey model) {
        stack.setData(DataComponentTypes.ITEM_MODEL, model);
    }

    public static void applyTooltip(ItemStack stack, boolean hideTooltip, List<String> flags) {
        if (!hideTooltip && flags.isEmpty()) {
            return;
        }
        TooltipDisplay previous = stack.getData(DataComponentTypes.TOOLTIP_DISPLAY);
        Set<DataComponentType> hidden = new HashSet<>();
        if (previous != null) {
            hidden.addAll(previous.hiddenComponents());
            hideTooltip |= previous.hideTooltip();
        }
        for (String flag : flags) {
            switch (flag) {
                case "HIDE_ENCHANTS" -> hidden.add(DataComponentTypes.ENCHANTMENTS);
                case "HIDE_ATTRIBUTES" -> hidden.add(DataComponentTypes.ATTRIBUTE_MODIFIERS);
                case "HIDE_UNBREAKABLE" -> hidden.add(DataComponentTypes.UNBREAKABLE);
                case "HIDE_DESTROYS" -> hidden.add(DataComponentTypes.CAN_BREAK);
                case "HIDE_PLACED_ON" -> hidden.add(DataComponentTypes.CAN_PLACE_ON);
                case "HIDE_DYE" -> hidden.add(DataComponentTypes.DYED_COLOR);
                case "HIDE_ARMOR_TRIM" -> hidden.add(DataComponentTypes.TRIM);
                case "HIDE_STORED_ENCHANTS" -> hidden.add(DataComponentTypes.STORED_ENCHANTMENTS);
                case "HIDE_ADDITIONAL_TOOLTIP", "HIDE_ITEM_SPECIFICS" -> {
                    hidden.add(DataComponentTypes.POTION_CONTENTS);
                    hidden.add(DataComponentTypes.BANNER_PATTERNS);
                    hidden.add(DataComponentTypes.FIREWORKS);
                    hidden.add(DataComponentTypes.FIREWORK_EXPLOSION);
                    hidden.add(DataComponentTypes.CHARGED_PROJECTILES);
                    hidden.add(DataComponentTypes.BUNDLE_CONTENTS);
                    hidden.add(DataComponentTypes.CONTAINER);
                    hidden.add(DataComponentTypes.WRITTEN_BOOK_CONTENT);
                    hidden.add(DataComponentTypes.STORED_ENCHANTMENTS);
                }
                default -> { }
            }
        }
        if (!hideTooltip && hidden.isEmpty() && previous == null) {
            return;
        }
        stack.setData(DataComponentTypes.TOOLTIP_DISPLAY,
                TooltipDisplay.tooltipDisplay().hideTooltip(hideTooltip).hiddenComponents(hidden));
    }

    public static void setUnbreakable(ItemStack stack) {
        stack.setData(DataComponentTypes.UNBREAKABLE);
    }

    public static boolean hasPdcKey(ItemStack stack, NamespacedKey key) {
        return stack.getPersistentDataContainer().has(key);
    }

    public static boolean isAir(@Nullable Material material) {
        return material == null || material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    public static boolean hasComponentOverrides(ItemStack stack) {
        Material type = stack.getType();
        if (isAir(type)) {
            return false;
        }
        int ord = type.ordinal();
        ItemStack prototype = DEFAULT_ITEMS.get(ord);
        if (prototype == null) {
            ItemStack created = ItemStack.of(type);
            prototype = DEFAULT_ITEMS.compareAndSet(ord, null, created) ? created : DEFAULT_ITEMS.get(ord);
        }
        return !stack.isSimilar(prototype);
    }

    public static boolean hasCustomName(@Nullable ItemStack stack) {
        return stack != null && !isAir(stack.getType()) && !passesSafetyGuards(stack, true, false, false, false);
    }

    public static boolean hasEnchantments(@Nullable ItemStack stack) {
        return stack != null && !isAir(stack.getType()) && !passesSafetyGuards(stack, false, true, false, false);
    }

    public static boolean hasLore(@Nullable ItemStack stack) {
        return stack != null && !isAir(stack.getType()) && !passesSafetyGuards(stack, false, false, true, false);
    }

    public static boolean hasCustomData(@Nullable ItemStack stack) {
        return stack != null && !isAir(stack.getType()) && !passesSafetyGuards(stack, false, false, false, true);
    }

    public static boolean passesSafetyGuards(@Nullable ItemStack stack, boolean skipNamed, boolean skipEnchanted,
                                             boolean skipLore, boolean skipCustom) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        if (!skipNamed && !skipEnchanted && !skipLore && !skipCustom) {
            return true;
        }
        return passesComponentSafetyGuards(
                stack, skipNamed, skipEnchanted, skipLore, skipCustom,
                DataComponentTypes.CUSTOM_NAME, DataComponentTypes.ITEM_NAME,
                DataComponentTypes.ENCHANTMENTS, DataComponentTypes.STORED_ENCHANTMENTS,
                DataComponentTypes.LORE, DataComponentTypes.ITEM_MODEL, DataComponentTypes.CUSTOM_MODEL_DATA
        );
    }

    static boolean passesComponentSafetyGuards(
            ItemStack stack,
            boolean skipNamed,
            boolean skipEnchanted,
            boolean skipLore,
            boolean skipCustom,
            DataComponentType customNameType,
            DataComponentType itemNameType,
            DataComponentType.Valued<ItemEnchantments> enchantmentsType,
            DataComponentType.Valued<ItemEnchantments> storedEnchantmentsType,
            DataComponentType.Valued<ItemLore> loreType,
            DataComponentType itemModelType,
            DataComponentType.Valued<CustomModelData> customModelDataType
    ) {
        return (!skipNamed || !(stack.hasData(customNameType) || stack.isDataOverridden(itemNameType)))
                && (!skipEnchanted || !(hasEnchants(stack.getData(enchantmentsType))
                                      || hasEnchants(stack.getData(storedEnchantmentsType))))
                && (!skipLore || !hasLoreComponents(stack.getData(loreType)))
                && (!skipCustom || !hasCustomDataComponents(stack, itemModelType, customModelDataType));
    }

    private static boolean hasEnchants(@Nullable ItemEnchantments enchantments) {
        return enchantments != null && !enchantments.enchantments().isEmpty();
    }

    static boolean hasLoreComponents(@Nullable ItemLore lore) {
        return lore != null && !lore.lines().isEmpty();
    }

    private static boolean hasCustomDataComponents(
            ItemStack stack,
            DataComponentType itemModelType,
            DataComponentType.Valued<CustomModelData> customModelDataType
    ) {
        if (stack.isDataOverridden(itemModelType)) {
            return true;
        }
        CustomModelData cmd = stack.getData(customModelDataType);
        if (cmd != null && (!cmd.floats().isEmpty() || !cmd.flags().isEmpty()
                || !cmd.strings().isEmpty() || !cmd.colors().isEmpty())) {
            return true;
        }
        var pdc = stack.getPersistentDataContainer();
        return pdc != null && !pdc.isEmpty();
    }

    public static boolean hasPdcNamespace(@Nullable ItemStack stack, String expectedNamespace) {
        if (stack == null) {
            return false;
        }
        var pdc = stack.getPersistentDataContainer();
        return !pdc.isEmpty() && containsNamespace(pdc.getKeys(), expectedNamespace);
    }

    private static boolean containsNamespace(Set<NamespacedKey> keys, String namespace) {
        for (NamespacedKey key : keys) {
            if (namespace.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasFloatCustomModelData(@Nullable ItemStack stack, float expectedCmd) {
        return customModelFloats(stack).contains(expectedCmd);
    }

    static List<Float> customModelFloats(@Nullable ItemStack stack) {
        CustomModelData data = stack == null ? null : stack.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        return data == null ? List.of() : data.floats();
    }
}
