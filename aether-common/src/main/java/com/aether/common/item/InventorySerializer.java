package com.aether.common.item;

import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Paper-native binary {@link ItemStack} serialization helper using {@link ItemStack#serializeAsBytes()}
 * and {@link ItemStack#serializeItemsAsBytes(ItemStack[])}.
 */
public final class InventorySerializer {

    private InventorySerializer() {
    }

    public static byte @Nullable [] serializeItem(@Nullable ItemStack item) {
        if (item == null || item.isEmpty()) {
            return null;
        }
        return item.serializeAsBytes();
    }

    public static @Nullable ItemStack deserializeItem(byte @Nullable [] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        return ItemStack.deserializeBytes(data);
    }

    public static byte[] serializeItems(ItemStack[] items) {
        if (items == null || items.length == 0) {
            return new byte[0];
        }
        return ItemStack.serializeItemsAsBytes(items);
    }

    public static ItemStack[] deserializeItems(byte @Nullable [] data) {
        if (data == null || data.length == 0) {
            return new ItemStack[0];
        }
        return ItemStack.deserializeItemsFromBytes(data);
    }

    public static byte[] serializePages(List<ItemStack[]> pages) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(pages.size());
            for (ItemStack[] contents : pages) {
                byte[] bytes = ItemStack.serializeItemsAsBytes(contents);
                out.writeInt(bytes.length);
                out.write(bytes);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to serialize inventory pages", ex);
        }
        return baos.toByteArray();
    }

    public static List<ItemStack[]> deserializePages(byte @Nullable [] data) {
        if (data == null || data.length == 0) {
            return List.of();
        }
        List<ItemStack[]> pages = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                int len = in.readInt();
                byte[] pageBytes = in.readNBytes(len);
                pages.add(ItemStack.deserializeItemsFromBytes(pageBytes));
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to deserialize inventory pages", ex);
        }
        return pages;
    }
}
