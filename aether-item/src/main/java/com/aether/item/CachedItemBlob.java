package com.aether.item;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

public final class CachedItemBlob {
    private final ItemStack prototype;
    private volatile Boolean customized;
    private volatile byte[] serialized;

    private CachedItemBlob(ItemStack prototype, @Nullable byte[] knownBytes) {
        this.prototype = prototype.clone();
        this.prototype.setAmount(1);
        this.serialized = knownBytes == null || knownBytes.length == 0 ? null : knownBytes.clone();
    }

    public static CachedItemBlob of(ItemStack prototype, @Nullable byte[] knownBytes) {
        return new CachedItemBlob(prototype, knownBytes);
    }

    public static CachedItemBlob of(ItemStack prototype) {
        return of(prototype, null);
    }

    public ItemStack prototypeCopy() {
        return prototype.clone();
    }

    public Material material() {
        return prototype.getType();
    }

    public boolean hasComponentOverrides() {
        Boolean previous = customized;
        if (previous == null) {
            previous = ItemComponents.hasComponentOverrides(prototype);
            customized = previous;
        }
        return previous;
    }

    public boolean isSimilarTo(@Nullable ItemStack other) {
        return other != null && prototype.isSimilar(other);
    }

    public byte[] serializedBytes() {
        return serializedBytesReadOnly().clone();
    }

    /** The caller must treat the returned array as immutable. */
    public byte[] serializedBytesReadOnly() {
        byte[] bytes = serialized;
        if (bytes != null) {
            return bytes;
        }
        synchronized (this) {
            if (serialized == null) {
                serialized = prototype.serializeAsBytes();
            }
            return serialized;
        }
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof CachedItemBlob blob && prototype.equals(blob.prototype);
    }

    @Override
    public int hashCode() {
        return prototype.hashCode();
    }
}
