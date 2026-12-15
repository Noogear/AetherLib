package com.aether.item;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * Zero-Bukkit-conversion protocol-level custom item identifier for Netty packet overlays
 * (e.g., {@code AetherShop/WorthPacketOverlay}). Inspects PacketEvents {@code CUSTOM_DATA}
 * NBT tags across CraftEngine, ItemsAdder, Nexo, Oraxen, AetherChests, and Bukkit
 * {@code PublicBukkitValues} directly on the packet {@link ItemStack}.
 */
public final class PacketCustomItemIdentifier {

    private static final String[] PROVIDER_KEYS = {
            "craftengine:id", "nexo:id", "oraxen:id", "itemsadder:id",
            "aetherchests:chest_id", "aetherchests:profile", "aetherchests:chest_profile"
    };

    /**
     * Result of a single {@code CUSTOM_DATA} scan, retaining the raw root compound so callers can
     * perform additional lookups without re-reading the component.
     */
    public record IdentifiedCustomItem(String provider, String id, @Nullable String rawKey, @Nullable NBTCompound rawCompound) {
        public String canonicalKey() {
            return provider + ":" + id;
        }
    }

    private PacketCustomItemIdentifier() {
    }

    /**
     * Resolves a canonical lower-cased {@code provider:id} custom item key from a PacketEvents item stack,
     * or {@code null} if the item is a vanilla stack.
     */
    public static @Nullable String identify(@Nullable ItemStack packetStack) {
        if (packetStack == null || packetStack.isEmpty()) {
            return null;
        }
        Optional<NBTCompound> customDataOpt = packetStack.getComponent(ComponentTypes.CUSTOM_DATA);
        if (customDataOpt.isEmpty()) {
            return null;
        }
        IdentifiedCustomItem item = identifyCompound(customDataOpt.get());
        return item != null ? item.canonicalKey() : null;
    }

    /** Resolves the canonical key from an already-fetched {@code CUSTOM_DATA} root. */
    public static @Nullable String identify(@Nullable NBTCompound root) {
        IdentifiedCustomItem item = identifyCompound(root);
        return item != null ? item.canonicalKey() : null;
    }

    /**
     * Performs a single-pass identification over a {@code CUSTOM_DATA} root compound.
     */
    public static @Nullable IdentifiedCustomItem identifyCompound(@Nullable NBTCompound root) {
        if (root == null) {
            return null;
        }
        // 1. Root-level provider keys (CraftEngine, Nexo, Oraxen, AetherChests, ...)
        for (String key : PROVIDER_KEYS) {
            String value = readString(root, key);
            if (value != null) {
                return found(key, value, root);
            }
        }
        // 2. CraftEngine nested compound
        NBTCompound ceCompound = root.getCompoundTagOrNull("craftengine");
        if (ceCompound != null) {
            String nested = readString(ceCompound, "id");
            if (nested != null) {
                return new IdentifiedCustomItem("craftengine", normalize(nested), "craftengine:id", root);
            }
        }
        // 3. PublicBukkitValues (ItemsAdder / Nexo / Oraxen / Aether custom items)
        NBTCompound pbv = root.getCompoundTagOrNull("PublicBukkitValues");
        if (pbv != null) {
            for (String key : PROVIDER_KEYS) {
                String value = readString(pbv, key);
                if (value != null) {
                    return found(key, value, root);
                }
            }
        }
        // 4. ItemsAdder legacy/modern compound
        NBTCompound ia = root.getCompoundTagOrNull("itemsadder");
        if (ia != null) {
            String ns = readString(ia, "namespace");
            String id = readString(ia, "id");
            if (ns != null && id != null) {
                return new IdentifiedCustomItem(
                        "itemsadder", normalize(ns) + ":" + normalize(id), "itemsadder", root);
            }
        }
        return null;
    }

    private static IdentifiedCustomItem found(String rawKey, String value, NBTCompound root) {
        int colon = rawKey.indexOf(':');
        String provider = colon > 0 ? rawKey.substring(0, colon) : "custom";
        return new IdentifiedCustomItem(provider, normalize(value), rawKey, root);
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static @Nullable String readString(NBTCompound compound, String key) {
        var tag = compound.getTagOrNull(key);
        if (tag instanceof NBTString str) {
            String val = str.getValue();
            return (val != null && !val.isBlank()) ? val.trim() : null;
        }
        return null;
    }
}
