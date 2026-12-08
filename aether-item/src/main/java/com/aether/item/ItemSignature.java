package com.aether.item;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.PotionContents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Canonical 64-bit structural fingerprint + key for Paper 26.3 items and custom item providers.
 * Enables O(1) reverse-index lookups for QuickSell, BuyOrders, AuctionHouse, and PlayerShops
 * without touching {@code ItemMeta#toString()}.
 */
@SuppressWarnings("UnstableApiUsage")
public record ItemSignature(long fastHash64, String canonicalKey, MatchPolicy policy) {

    public enum MatchPolicy {
        /** Exact DataComponent match (ignores stack quantity only). */
        EXACT,
        /** Matches everything except item damage/durability. */
        IGNORE_DURABILITY,
        /** Matches material/custom-id/enchants/potion/model/PDC while ignoring custom lore & durability. */
        IGNORE_LORE,
        /** Matches solely by custom item provider ID (or vanilla material if non-custom). */
        CUSTOM_ID
    }

    public ItemSignature {
        Objects.requireNonNull(canonicalKey, "canonicalKey");
        Objects.requireNonNull(policy, "policy");
    }

    public static ItemSignature forMaterial(Material material) {
        Objects.requireNonNull(material, "material");
        String key = "m:" + material.key().asString();
        return new ItemSignature(fnv1a64(key), key, MatchPolicy.CUSTOM_ID);
    }

    public static ItemSignature forCustomId(String normalizedCustomId) {
        Objects.requireNonNull(normalizedCustomId, "normalizedCustomId");
        String key = "c:" + normalizedCustomId;
        return new ItemSignature(fnv1a64(key), key, MatchPolicy.CUSTOM_ID);
    }

    public static ItemSignature of(ItemStack stack, MatchPolicy policy) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(policy, "policy");
        if (stack.getType().isAir()) {
            return new ItemSignature(0L, "air", policy);
        }
        String customId = CustomItemRegistry.identify(stack);
        if (policy == MatchPolicy.CUSTOM_ID) {
            return customId != null ? forCustomId(customId) : forMaterial(stack.getType());
        }
        if (policy == MatchPolicy.EXACT) {
            // Fast path for plain vanilla stacks with no component overrides
            if (customId == null && !ItemComponents.hasComponentOverrides(stack)) {
                String key = "v:" + stack.getType().key().asString();
                return new ItemSignature(fnv1a64(key), key, MatchPolicy.EXACT);
            }
            ItemStack single = stack.asOne();
            byte[] raw = single.serializeAsBytes();
            long h = fnv1a64(raw);
            String key = (customId != null ? "x:" + customId + ":" : "x:")
                    + Long.toUnsignedString(h, 16) + ":" + raw.length + ":" + Base64.getEncoder().encodeToString(raw);
            return new ItemSignature(h, key, MatchPolicy.EXACT);
        }
        // Structural key for IGNORE_DURABILITY / IGNORE_LORE directly from Paper 26.3 DataComponents
        StringBuilder sb = new StringBuilder(96);
        sb.append(policy == MatchPolicy.IGNORE_DURABILITY ? "d:" : "l:");
        if (customId != null) {
            sb.append("cid=").append(customId).append(';');
        }
        sb.append("mat=").append(stack.getType().key().asString());

        Component customName = stack.getData(DataComponentTypes.CUSTOM_NAME);
        if (customName != null) {
            sb.append(";cn=").append(PlainTextComponentSerializer.plainText().serialize(customName));
        }
        Component itemName = stack.getData(DataComponentTypes.ITEM_NAME);
        if (itemName != null) {
            sb.append(";in=").append(PlainTextComponentSerializer.plainText().serialize(itemName));
        }
        if (policy == MatchPolicy.IGNORE_DURABILITY) {
            ItemLore lore = stack.getData(DataComponentTypes.LORE);
            if (lore != null && !lore.lines().isEmpty()) {
                sb.append(";lr=");
                for (Component line : lore.lines()) {
                    sb.append(PlainTextComponentSerializer.plainText().serialize(line)).append('\n');
                }
            }
        }
        net.kyori.adventure.key.Key itemModel = stack.getData(DataComponentTypes.ITEM_MODEL);
        if (itemModel != null) {
            sb.append(";mdl=").append(itemModel.asString());
        }
        CustomModelData cmd = stack.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
        if (cmd != null) {
            sb.append(";cmd=").append(cmd.floats()).append(cmd.strings()).append(cmd.flags());
        }
        appendEnchantments(sb, ";en=", stack.getData(DataComponentTypes.ENCHANTMENTS));
        appendEnchantments(sb, ";se=", stack.getData(DataComponentTypes.STORED_ENCHANTMENTS));
        PotionContents potion = stack.getData(DataComponentTypes.POTION_CONTENTS);
        if (potion != null) {
            sb.append(";pot=").append(potion.potion()).append(':').append(potion.customEffects());
        }
        var pdcKeys = stack.getPersistentDataContainer().getKeys();
        if (!pdcKeys.isEmpty()) {
            sb.append(";pdc=");
            pdcKeys.stream().map(NamespacedKey::asString).sorted().forEach(k -> sb.append(k).append(','));
        }
        String key = sb.toString();
        return new ItemSignature(fnv1a64(key), key, policy);
    }

    public boolean matches(@Nullable ItemStack candidate) {
        if (candidate == null || candidate.getType().isAir()) {
            return false;
        }
        ItemSignature other = of(candidate, policy);
        return other.fastHash64 == this.fastHash64 && other.canonicalKey.equals(this.canonicalKey);
    }

    private static void appendEnchantments(StringBuilder sb, String tag, @Nullable ItemEnchantments enchants) {
        if (enchants == null || enchants.enchantments().isEmpty()) {
            return;
        }
        sb.append(tag);
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> e : enchants.enchantments().entrySet()) {
            sorted.put(e.getKey().key().asString(), e.getValue());
        }
        for (Map.Entry<String, Integer> e : sorted.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append(',');
        }
    }

    public static long fnv1a64(String text) {
        return fnv1a64(text.getBytes(StandardCharsets.UTF_8));
    }

    public static long fnv1a64(byte[] bytes) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
