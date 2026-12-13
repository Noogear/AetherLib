package com.aether.item;

import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/**
 * Zero-Bukkit-conversion protocol-level custom item identifier for Netty packet overlays
 * (e.g., {@code AetherShop/WorthPacketOverlay}). Inspects PacketEvents {@code CUSTOM_DATA}
 * NBT tags across CraftEngine, ItemsAdder, Nexo, Oraxen, and Bukkit {@code PublicBukkitValues}
 * directly on the packet {@link ItemStack}.
 */
public final class PacketCustomItemIdentifier {

    private PacketCustomItemIdentifier() {
    }

    /**
     * Resolves a canonical {@code provider:id} custom item key from a PacketEvents item stack,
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
        NBTCompound root = customDataOpt.get();

        // 1. CraftEngine: craftengine:id
        String ceId = readString(root, "craftengine:id");
        if (ceId != null) {
            return "craftengine:" + ceId;
        }
        NBTCompound ceCompound = root.getCompoundTagOrNull("craftengine");
        if (ceCompound != null) {
            String nested = readString(ceCompound, "id");
            if (nested != null) {
                return "craftengine:" + nested;
            }
        }

        // 2. PublicBukkitValues (ItemsAdder / Nexo / Oraxen / Aether custom items)
        NBTCompound pbv = root.getCompoundTagOrNull("PublicBukkitValues");
        if (pbv != null) {
            String nexo = readString(pbv, "nexo:id");
            if (nexo != null) return "nexo:" + nexo;
            String oraxen = readString(pbv, "oraxen:id");
            if (oraxen != null) return "oraxen:" + oraxen;
            String cePbv = readString(pbv, "craftengine:id");
            if (cePbv != null) return "craftengine:" + cePbv;
        }

        // 3. ItemsAdder legacy/modern compound
        NBTCompound ia = root.getCompoundTagOrNull("itemsadder");
        if (ia != null) {
            String ns = readString(ia, "namespace");
            String id = readString(ia, "id");
            if (ns != null && id != null) {
                return "itemsadder:" + ns + ":" + id;
            }
        }
        return null;
    }

    private static @Nullable String readString(NBTCompound compound, String key) {
        var tag = compound.getTagOrNull(key);
        if (tag instanceof NBTString str) {
            String val = str.getValue();
            return (val != null && !val.isBlank()) ? val : null;
        }
        return null;
    }
}
