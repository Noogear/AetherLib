package com.aether.hologram;

import com.aether.packet.PacketDispatcher;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Packet-driven {@code ITEM_DISPLAY} hologram for floating icons, shop previews, and storage units.
 */
public final class ItemHologram extends AetherHologram {

    private static final int IDX_ITEM_STACK = com.aether.packet.MetadataSchemaRegistry.ITEM_DISPLAY_ITEM;
    private static final int IDX_ITEM_TRANSFORM = com.aether.packet.MetadataSchemaRegistry.ITEM_DISPLAY_TRANSFORM;

    private volatile @Nullable ItemStack item;
    private volatile byte transformOrdinal;

    public ItemHologram(
            String id,
            int entityId,
            String worldName,
            double x,
            double y,
            double z,
            HologramDisplayOptions options,
            @Nullable ItemStack item,
            byte transformOrdinal
    ) {
        super(id, entityId, worldName, x, y, z, options);
        this.item = item;
        this.transformOrdinal = transformOrdinal;
    }

    public @Nullable ItemStack item() {
        return item;
    }

    public boolean setItem(@Nullable ItemStack newItem, @Nullable PacketDispatcher dispatcher) {
        ItemStack next = newItem;
        if (Objects.equals(this.item, next)) {
            return false;
        }
        this.item = next;
        invalidateStaticMeta();
        if (dispatcher != null && !destroyed) {
            Collection<User> users = resolveActiveViewerUsers();
            if (!users.isEmpty()) {
                WrapperPlayServerEntityMetadata packet = new WrapperPlayServerEntityMetadata(
                        entityId,
                        List.of(new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, next != null ? next : ItemStack.EMPTY))
                );
                dispatcher.broadcastSharedPacket(users, packet);
            }
        }
        return true;
    }

    public boolean setBukkitItem(@Nullable org.bukkit.inventory.ItemStack bukkitItem, @Nullable PacketDispatcher dispatcher) {
        ItemStack converted = (bukkitItem == null || bukkitItem.getType().isAir())
                ? null
                : io.github.retrooper.packetevents.util.SpigotConversionUtil.fromBukkitItemStack(bukkitItem);
        return setItem(converted, dispatcher);
    }

    public byte displayTransform() {
        return transformOrdinal;
    }

    public boolean setDisplayTransform(byte newTransformOrdinal, @Nullable PacketDispatcher dispatcher) {
        if (this.transformOrdinal == newTransformOrdinal) {
            return false;
        }
        this.transformOrdinal = newTransformOrdinal;
        invalidateStaticMeta();
        if (dispatcher != null && !destroyed) {
            Collection<User> users = resolveActiveViewerUsers();
            if (!users.isEmpty()) {
                WrapperPlayServerEntityMetadata packet = new WrapperPlayServerEntityMetadata(
                        entityId,
                        List.of(new EntityData<>(IDX_ITEM_TRANSFORM, EntityDataTypes.BYTE, newTransformOrdinal))
                );
                dispatcher.broadcastSharedPacket(users, packet);
            }
        }
        return true;
    }

    public void spinYaw(
            HologramDisplayOptions updated,
            com.github.retrooper.packetevents.util.Quaternion4f rotation,
            @Nullable PacketDispatcher dispatcher
    ) {
        if (dispatcher == null || destroyed || updated == null) {
            return;
        }
        Collection<User> users = resolveActiveViewerUsers();
        if (users.isEmpty()) {
            return;
        }
        this.options = updated;
        invalidateStaticMeta();
        com.github.retrooper.packetevents.util.Quaternion4f rot = rotation != null
                ? rotation
                : new com.github.retrooper.packetevents.util.Quaternion4f(
                        updated.leftRotX(), updated.leftRotY(), updated.leftRotZ(), updated.leftRotW());
        WrapperPlayServerEntityMetadata packet = new WrapperPlayServerEntityMetadata(
                entityId,
                List.of(
                        new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0),
                        new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, updated.interpolationDuration()),
                        new EntityData<>(IDX_LEFT_ROTATION, EntityDataTypes.QUATERNION, rot)
                )
        );
        dispatcher.broadcastSharedPacket(users, packet);
    }

    @Override
    protected EntityType entityType() {
        return EntityTypes.ITEM_DISPLAY;
    }

    @Override
    protected List<EntityData<?>> buildFullMetadata(@Nullable Player viewer) {
        List<EntityData<?>> meta = buildCommonDisplayMetadata();
        meta.add(new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, item != null ? item : ItemStack.EMPTY));
        meta.add(new EntityData<>(IDX_ITEM_TRANSFORM, EntityDataTypes.BYTE, transformOrdinal));
        return meta;
    }
}
