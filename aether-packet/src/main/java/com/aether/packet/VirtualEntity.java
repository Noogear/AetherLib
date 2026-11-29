package com.aether.packet;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure PacketEvents entity representation supporting {@code ARMOR_STAND}, {@code PLAYER},
 * {@code TEXT_DISPLAY}, {@code ITEM_DISPLAY}, {@code BLOCK_DISPLAY}, and {@code INTERACTION}
 * entities with dirty-tracked metadata and equipment.
 */
public final class VirtualEntity {

    private final int entityId;
    private final UUID uuid;
    private final EntityType entityType;
    private final MetadataContainer metadata;

    private final EnumMap<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
    private final EnumSet<EquipmentSlot> pendingClearSlots = EnumSet.noneOf(EquipmentSlot.class);
    private boolean equipmentDirty;
    private @Nullable UserProfile playerProfile;

    public VirtualEntity(int entityId, UUID uuid, EntityType entityType, MetadataSchemaRegistry schema) {
        this.entityId = entityId;
        this.uuid = uuid;
        this.entityType = entityType;
        this.metadata = new MetadataContainer(schema);
    }

    public int entityId() {
        return entityId;
    }

    public UUID uuid() {
        return uuid;
    }

    public EntityType entityType() {
        return entityType;
    }

    public MetadataContainer metadata() {
        return metadata;
    }

    public void setPlayerProfile(@Nullable UserProfile profile) {
        this.playerProfile = profile;
    }

    public @Nullable UserProfile playerProfile() {
        return playerProfile;
    }

    public synchronized void setEquipment(EquipmentSlot slot, @Nullable ItemStack itemStack) {
        if (itemStack == null || itemStack == ItemStack.EMPTY) {
            if (equipment.remove(slot) != null) {
                pendingClearSlots.add(slot);
                equipmentDirty = true;
            }
            return;
        }
        equipment.put(slot, itemStack);
        pendingClearSlots.remove(slot);
        equipmentDirty = true;
    }

    public synchronized void setEquipmentMap(EnumMap<EquipmentSlot, ItemStack> desired) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack next = desired.get(slot);
            if (next == null || next == ItemStack.EMPTY) {
                if (equipment.remove(slot) != null) {
                    pendingClearSlots.add(slot);
                    equipmentDirty = true;
                }
            } else {
                equipment.put(slot, next);
                pendingClearSlots.remove(slot);
                equipmentDirty = true;
            }
        }
    }

    public synchronized void clearEquipment() {
        if (!equipment.isEmpty()) {
            pendingClearSlots.addAll(equipment.keySet());
            equipment.clear();
            equipmentDirty = true;
        }
    }

    public void appendSpawnPackets(double x, double y, double z, float yaw, float pitch, List<PacketWrapper<?>> out) {
        if (entityType.equals(EntityTypes.PLAYER) && playerProfile != null) {
            WrapperPlayServerPlayerInfoUpdate.PlayerInfo info = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                    playerProfile,
                    false,
                    0,
                    GameMode.SURVIVAL,
                    Component.empty(),
                    null
            );
            out.add(new WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(
                            WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED
                    ),
                    info
            ));
        }

        out.add(new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(uuid),
                entityType,
                new Vector3d(x, y, z),
                pitch,
                yaw,
                yaw,
                0,
                Optional.empty()
        ));

        List<EntityData<?>> snapshot = metadata.snapshotAll();
        if (!snapshot.isEmpty()) {
            out.add(new WrapperPlayServerEntityMetadata(entityId, snapshot));
        }

        if (!equipment.isEmpty()) {
            out.add(buildEquipmentPacket());
        }

        if (!isNonRotatableEntity(entityType)) {
            out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
        }
    }

    public void appendRotationPackets(float yaw, float pitch, List<PacketWrapper<?>> out) {
        if (isNonRotatableEntity(entityType)) {
            return;
        }
        out.add(new WrapperPlayServerEntityRotation(entityId, yaw, pitch, false));
        out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
    }

    public void appendDirtyPackets(List<PacketWrapper<?>> out) {
        if (metadata.hasDirty()) {
            List<EntityData<?>> dirty = metadata.drainDirty();
            if (!dirty.isEmpty()) {
                out.add(new WrapperPlayServerEntityMetadata(entityId, dirty));
            }
        }
        if (equipmentDirty) {
            equipmentDirty = false;
            out.add(buildEquipmentPacket());
        }
    }

    public boolean hasPendingDirty() {
        return metadata.hasDirty() || equipmentDirty;
    }

    public @Nullable PacketWrapper<?> buildDelayedPlayerInfoRemove() {
        return entityType.equals(EntityTypes.PLAYER) ? new WrapperPlayServerPlayerInfoRemove(uuid) : null;
    }

    public PacketWrapper<?> buildDestroyPacket() {
        return new WrapperPlayServerDestroyEntities(entityId);
    }

    private static boolean isNonRotatableEntity(EntityType type) {
        return type.equals(EntityTypes.TEXT_DISPLAY)
                || type.equals(EntityTypes.ITEM_DISPLAY)
                || type.equals(EntityTypes.BLOCK_DISPLAY)
                || type.equals(EntityTypes.INTERACTION);
    }

    private synchronized WrapperPlayServerEntityEquipment buildEquipmentPacket() {
        List<Equipment> list = new ArrayList<>(Math.max(1, equipment.size() + pendingClearSlots.size()));
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack item = equipment.get(slot);
            if (item != null) {
                list.add(new Equipment(slot, item));
            } else if (pendingClearSlots.remove(slot)) {
                list.add(new Equipment(slot, ItemStack.EMPTY));
            }
        }
        if (list.isEmpty()) {
            list.add(new Equipment(EquipmentSlot.MAIN_HAND, ItemStack.EMPTY));
        }
        return new WrapperPlayServerEntityEquipment(entityId, list);
    }
}
