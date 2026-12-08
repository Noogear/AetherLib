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
public final class ItemSignature {

    private static final ItemSignature[] MATERIAL_SIGS = new ItemSignature[Material.values().length];
    private static final ItemSignature[] PLAIN_EXACT_SIGS = new ItemSignature[Material.values().length];

    private final long fastHash64;
    private final String canonicalKey;
    private final MatchPolicy policy;
    private final @Nullable ItemStack exactPrototype;
    private final @Nullable Material plainMaterial;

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

    public ItemSignature(long fastHash64, String canonicalKey, MatchPolicy policy) {
        this(fastHash64, canonicalKey, policy, null, null);
    }

    private ItemSignature(
            long fastHash64,
            String canonicalKey,
            MatchPolicy policy,
            @Nullable ItemStack exactPrototype,
            @Nullable Material plainMaterial
    ) {
        this.fastHash64 = fastHash64;
        this.canonicalKey = Objects.requireNonNull(canonicalKey, "canonicalKey");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.exactPrototype = exactPrototype;
        this.plainMaterial = plainMaterial;
    }

    public long fastHash64() { return fastHash64; }
    public String canonicalKey() { return canonicalKey; }
    public MatchPolicy policy() { return policy; }

    public static ItemSignature forMaterial(Material material) {
        Objects.requireNonNull(material, "material");
        int ord = material.ordinal();
        ItemSignature cached = MATERIAL_SIGS[ord];
        if (cached != null) return cached;
        String key = "m:" + material.key().asString();
        ItemSignature sig = new ItemSignature(fnv1a64(key), key, MatchPolicy.CUSTOM_ID, null, material);
        MATERIAL_SIGS[ord] = sig;
        return sig;
    }

    public static ItemSignature forCustomId(String normalizedCustomId) {
        Objects.requireNonNull(normalizedCustomId, "normalizedCustomId");
        String key = "c:" + normalizedCustomId;
        return new ItemSignature(fnv1a64(key), key, MatchPolicy.CUSTOM_ID);
    }

    public static ItemSignature of(ItemStack stack, MatchPolicy policy) {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(policy, "policy");
        Material type = stack.getType();
        if (type.isAir()) {
            return new ItemSignature(0L, "air", policy);
        }
        String customId = CustomItemRegistry.identify(stack);
        if (policy == MatchPolicy.CUSTOM_ID) {
            return customId != null ? forCustomId(customId) : forMaterial(type);
        }
        if (policy == MatchPolicy.EXACT) {
            if (customId == null && !ItemComponents.hasComponentOverrides(stack)) {
                int ord = type.ordinal();
                ItemSignature cached = PLAIN_EXACT_SIGS[ord];
                if (cached != null) return cached;
                String key = "v:" + type.key().asString();
                ItemSignature sig = new ItemSignature(fnv1a64(key), key, MatchPolicy.EXACT, null, type);
                PLAIN_EXACT_SIGS[ord] = sig;
                return sig;
            }
            ItemStack single = stack.asOne();
            byte[] raw = single.serializeAsBytes();
            long h = fnv1a64(raw);
            String key = (customId != null ? "x:" + customId + ":" : "x:")
                    + Long.toUnsignedString(h, 16) + ":" + raw.length + ":" + Base64.getEncoder().encodeToString(raw);
            return new ItemSignature(h, key, MatchPolicy.EXACT, single, null);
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
        var pdc = stack.getPersistentDataContainer();
        var pdcKeys = pdc.getKeys();
        if (!pdcKeys.isEmpty()) {
            sb.append(";pdc=");
            try {
                byte[] pdcBytes = pdc.serializeToBytes();
                sb.append(Long.toUnsignedString(fnv1a64(pdcBytes), 16))
                        .append(':').append(pdcBytes.length)
                        .append(':').append(Base64.getEncoder().encodeToString(pdcBytes));
            } catch (Exception ex) {
                pdcKeys.stream().map(NamespacedKey::asString).sorted().forEach(k -> sb.append(k).append(','));
            }
        }
        String key = sb.toString();
        return new ItemSignature(fnv1a64(key), key, policy);
    }

    public boolean matches(@Nullable ItemStack candidate) {
        if (candidate == null || candidate.getType().isAir()) {
            return false;
        }
        if (policy == MatchPolicy.EXACT) {
            if (plainMaterial != null) {
                return candidate.getType() == plainMaterial
                        && !ItemComponents.hasComponentOverrides(candidate)
                        && CustomItemRegistry.identify(candidate) == null;
            }
            if (exactPrototype != null) {
                return exactPrototype.isSimilar(candidate);
            }
        } else if (policy == MatchPolicy.CUSTOM_ID && plainMaterial != null) {
            return candidate.getType() == plainMaterial && CustomItemRegistry.identify(candidate) == null;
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
        long hash = 0xcbf29ce484222325L;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                hash = (hash ^ c) * 0x100000001b3L;
            } else if (c < 0x800) {
                hash = (hash ^ (0xC0 | (c >>> 6))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | (c & 0x3F))) * 0x100000001b3L;
            } else if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(text.charAt(i + 1))) {
                int cp = Character.toCodePoint(c, text.charAt(++i));
                hash = (hash ^ (0xF0 | (cp >>> 18))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | ((cp >>> 12) & 0x3F))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | ((cp >>> 6) & 0x3F))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | (cp & 0x3F))) * 0x100000001b3L;
            } else if (Character.isSurrogate(c)) {
                hash = (hash ^ '?') * 0x100000001b3L;
            } else {
                hash = (hash ^ (0xE0 | (c >>> 12))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | ((c >>> 6) & 0x3F))) * 0x100000001b3L;
                hash = (hash ^ (0x80 | (c & 0x3F))) * 0x100000001b3L;
            }
        }
        return hash;
    }

    public static long fnv1a64(byte[] bytes) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof ItemSignature other
                && fastHash64 == other.fastHash64
                && policy == other.policy
                && canonicalKey.equals(other.canonicalKey));
    }

    @Override
    public int hashCode() {
        return Objects.hash(fastHash64, canonicalKey, policy);
    }

    @Override
    public String toString() {
        return "ItemSignature[fastHash64=" + fastHash64 + ", canonicalKey=" + canonicalKey + ", policy=" + policy + ']';
    }
}
