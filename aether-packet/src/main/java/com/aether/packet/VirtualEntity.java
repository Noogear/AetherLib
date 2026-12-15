package com.aether.packet;

import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemProfile;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * Pure PacketEvents representation of a single virtual entity writing packets directly into caller
 * scratch lists with dirty-tracked metadata, equipment overlay rollback, quantized relative moves,
 * and periodic teleport resync.
 */
public final class VirtualEntity {

    private static final double RELATIVE_MOVE_LIMIT = 7.5;
    private static final EquipmentSlot[] EQUIPMENT_SLOTS = EquipmentSlot.values();

    private final int entityId;
    private final UUID uuid;
    private final EntityType entityType;
    private final boolean hasHeadLook;
    private final MetadataContainer metadata;

    private final double moveEpsilonSq;
    private final float rotationEpsilon;
    private final int forceTeleportInterval;

    private final EnumMap<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
    private final EnumMap<EquipmentSlot, ItemStack> equipmentOverlay = new EnumMap<>(EquipmentSlot.class);
    private final EnumSet<EquipmentSlot> pendingClearSlots = EnumSet.noneOf(EquipmentSlot.class);
    private final EnumSet<EquipmentSlot> dirtyEquipmentSlots = EnumSet.noneOf(EquipmentSlot.class);
    private final Map<Attribute, Double> attributes = new LinkedHashMap<>();
    private int[] passengerIds = new int[0];

    private volatile boolean equipmentDirty;
    private volatile boolean attributesDirty;
    private volatile boolean passengersDirty;


    private double lastSentX;
    private double lastSentY;
    private double lastSentZ;
    private float lastSentYaw;
    private float lastSentPitch;
    private int ticksSinceTeleport;
    private boolean initializedPosition;

    public VirtualEntity(int entityId, UUID uuid, EntityType entityType, MetadataSchemaRegistry schema) {
        this(entityId, uuid, entityType, schema, 0.002 * 0.002, 1.0f, 40);
    }

    public VirtualEntity(
        int entityId,
        UUID uuid,
        EntityType entityType,
        MetadataSchemaRegistry schema,
        double moveEpsilonSq,
        float rotationEpsilon,
        int forceTeleportInterval
    ) {
        this.entityId = entityId;
        this.uuid = uuid;
        this.entityType = entityType;
        this.hasHeadLook = !entityType.equals(EntityTypes.INTERACTION)
                && !entityType.equals(EntityTypes.TEXT_DISPLAY)
                && !entityType.equals(EntityTypes.ITEM_DISPLAY)
                && !entityType.equals(EntityTypes.BLOCK_DISPLAY)
                && !entityType.equals(EntityTypes.ARMOR_STAND);
        this.metadata = new MetadataContainer(schema);
        this.moveEpsilonSq = moveEpsilonSq;
        this.rotationEpsilon = rotationEpsilon;
        this.forceTeleportInterval = forceTeleportInterval;
        if (entityType.equals(EntityTypes.MANNEQUIN)) {
            metadata.set(MetadataSchemaRegistry.MANNEQUIN_IMMOVABLE, EntityDataTypes.BOOLEAN, true);
            metadata.set(MetadataSchemaRegistry.MANNEQUIN_DESCRIPTION, EntityDataTypes.OPTIONAL_ADV_COMPONENT,
                    Optional.empty());
        }
    }

    public static VirtualEntity humanoid(int entityId, UUID uuid, MetadataSchemaRegistry schema) {
        return new VirtualEntity(entityId, uuid, EntityTypes.MANNEQUIN, schema);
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

    public double moveEpsilonSq() {
        return moveEpsilonSq;
    }

    public int forceTeleportInterval() {
        return forceTeleportInterval;
    }

    public boolean hasPendingDirty() {
        return metadata.hasDirty() || equipmentDirty || attributesDirty || passengersDirty;
    }

    public void setPlayerProfile(@Nullable UserProfile profile) {
        if (entityType.equals(EntityTypes.MANNEQUIN)) {
            var properties = profile == null ? List.<ItemProfile.Property>of()
                    : profile.getTextureProperties().stream()
                            .map(prop -> new ItemProfile.Property(prop.getName(), prop.getValue(), prop.getSignature())).toList();
            var resolved = new ItemProfile(profile == null ? null : profile.getName(),
                    profile == null ? null : profile.getUUID(), properties);
            metadata.set(MetadataSchemaRegistry.MANNEQUIN_PROFILE, EntityDataTypes.RESOLVABLE_PROFILE, resolved);
        }
    }

    public synchronized void setEquipment(EquipmentSlot slot, ItemStack itemStack) {
        if (itemStack == null || itemStack == ItemStack.EMPTY) {
            if (equipment.remove(slot) != null && !equipmentOverlay.containsKey(slot)) {
                pendingClearSlots.add(slot);
                dirtyEquipmentSlots.add(slot);
                equipmentDirty = true;
            }
            return;
        }
        equipment.put(slot, itemStack);
        pendingClearSlots.remove(slot);
        if (!equipmentOverlay.containsKey(slot)) {
            dirtyEquipmentSlots.add(slot);
            equipmentDirty = true;
        }
    }

    public synchronized void setEquipmentOverlay(EquipmentSlot slot, ItemStack itemStack) {
        equipmentOverlay.put(slot, itemStack != null ? itemStack : ItemStack.EMPTY);
        pendingClearSlots.remove(slot);
        dirtyEquipmentSlots.add(slot);
        equipmentDirty = true;
    }

    public synchronized void clearEquipmentOverlays() {
        if (equipmentOverlay.isEmpty()) {
            return;
        }
        for (EquipmentSlot slot : equipmentOverlay.keySet()) {
            if (!equipment.containsKey(slot)) {
                pendingClearSlots.add(slot);
            }
            dirtyEquipmentSlots.add(slot);
        }
        equipmentOverlay.clear();
        equipmentDirty = true;
    }

    public synchronized ItemStack effectiveEquipment(EquipmentSlot slot) {
        ItemStack over = equipmentOverlay.get(slot);
        if (over != null) {
            return over;
        }
        return equipment.getOrDefault(slot, ItemStack.EMPTY);
    }

    public synchronized void clearEquipment() {
        if (!equipment.isEmpty()) {
            boolean changed = false;
            for (EquipmentSlot slot : equipment.keySet()) {
                if (!equipmentOverlay.containsKey(slot)) {
                    pendingClearSlots.add(slot);
                    dirtyEquipmentSlots.add(slot);
                    changed = true;
                }
            }
            equipment.clear();
            if (changed) {
                equipmentDirty = true;
            }
        }
    }

    public synchronized void setAttribute(Attribute attribute, double value) {
        Double prev = attributes.put(attribute, value);
        if (prev == null || Double.compare(prev, value) != 0) {
            attributesDirty = true;
        }
    }

    public synchronized void setPassengers(int... ids) {
        int[] next = ids == null ? new int[0] : ids.clone();
        if (!Arrays.equals(this.passengerIds, next)) {
            this.passengerIds = next;
            this.passengersDirty = true;
        }
    }


    public void resetPositionTracking(double x, double y, double z, float yaw, float pitch) {
        this.lastSentX = x;
        this.lastSentY = y;
        this.lastSentZ = z;
        this.lastSentYaw = yaw;
        this.lastSentPitch = pitch;
        this.ticksSinceTeleport = 0;
        this.initializedPosition = true;
    }

    public void appendSpawnPackets(double x, double y, double z, float yaw, float pitch, List<PacketWrapper<?>> out) {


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

        List<EntityData<?>> metaSnapshot = metadata.snapshotAll();
        if (!metaSnapshot.isEmpty()) {
            out.add(new WrapperPlayServerEntityMetadata(entityId, metaSnapshot));
        }

        synchronized (this) {
            if (!attributes.isEmpty()) {
                out.add(buildAttributesPacket());
            }

            if (!equipment.isEmpty() || !equipmentOverlay.isEmpty()) {
                out.add(buildEquipmentPacket());
            }

            if (hasHeadLook) {
                out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            }

            if (passengerIds.length > 0) {
                out.add(new WrapperPlayServerSetPassengers(entityId, passengerIds.clone()));
            }
        }

        if (!initializedPosition) {
            resetPositionTracking(x, y, z, yaw, pitch);
        }
    }

    public void appendMovePackets(double targetX, double targetY, double targetZ, float yaw, float pitch, List<PacketWrapper<?>> out) {
        if (!initializedPosition) {
            resetPositionTracking(targetX, targetY, targetZ, yaw, pitch);
            out.add(new WrapperPlayServerEntityTeleport(
                entityId,
                new Vector3d(targetX, targetY, targetZ),
                yaw,
                pitch,
                false
            ));
            if (hasHeadLook) {
                out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            }
            return;
        }

        double dx = targetX - lastSentX;
        double dy = targetY - lastSentY;
        double dz = targetZ - lastSentZ;
        double distSq = dx * dx + dy * dy + dz * dz;
        float yawDelta = Math.abs(angleDifference(lastSentYaw, yaw));
        float pitchDelta = Math.abs(pitch - lastSentPitch);
        boolean rotated = yawDelta >= rotationEpsilon || pitchDelta >= rotationEpsilon;
        boolean sendHeadLook = hasHeadLook;

        if (distSq < moveEpsilonSq) {
            if (!rotated) {
                return;
            }
            out.add(new WrapperPlayServerEntityRotation(entityId, yaw, pitch, false));
            if (sendHeadLook) {
                out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            }
            lastSentYaw = yaw;
            lastSentPitch = pitch;
            return;
        }

        // Quantized tracking accumulates exact client delta, so periodic teleports during gentle hover bobbing are unnecessary.
        boolean canRelative = Math.abs(dx) < RELATIVE_MOVE_LIMIT
            && Math.abs(dy) < RELATIVE_MOVE_LIMIT
            && Math.abs(dz) < RELATIVE_MOVE_LIMIT;

        if (canRelative) {
            double qdx = Math.round(dx * 4096.0) / 4096.0;
            double qdy = Math.round(dy * 4096.0) / 4096.0;
            double qdz = Math.round(dz * 4096.0) / 4096.0;
            if (rotated) {
                out.add(new WrapperPlayServerEntityRelativeMoveAndRotation(
                    entityId, qdx, qdy, qdz, yaw, pitch, false
                ));
                if (sendHeadLook) {
                    out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
                }
                lastSentYaw = yaw;
                lastSentPitch = pitch;
            } else {
                out.add(new WrapperPlayServerEntityRelativeMove(
                    entityId, qdx, qdy, qdz, false
                ));
            }
            lastSentX += qdx;
            lastSentY += qdy;
            lastSentZ += qdz;
        } else {
            out.add(new WrapperPlayServerEntityTeleport(
                entityId,
                new Vector3d(targetX, targetY, targetZ),
                yaw,
                pitch,
                false
            ));
            if (sendHeadLook) {
                out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            }
            lastSentX = targetX;
            lastSentY = targetY;
            lastSentZ = targetZ;
            lastSentYaw = yaw;
            lastSentPitch = pitch;
            ticksSinceTeleport = 0;
        }
    }

    public void appendDirtyPackets(List<PacketWrapper<?>> out) {
        if (metadata.hasDirty()) {
            List<EntityData<?>> dirty = metadata.drainDirty();
            if (!dirty.isEmpty()) {
                out.add(new WrapperPlayServerEntityMetadata(entityId, dirty));
            }
        }
        if (equipmentDirty || attributesDirty || passengersDirty) {
            synchronized (this) {
                if (equipmentDirty) {
                    WrapperPlayServerEntityEquipment equipmentPacket = buildDirtyEquipmentPacket();
                    equipmentDirty = false;
                    if (equipmentPacket != null) {
                        out.add(equipmentPacket);
                    }
                }
                if (attributesDirty) {
                    attributesDirty = false;
                    if (!attributes.isEmpty()) {
                        out.add(buildAttributesPacket());
                    }
                }
                if (passengersDirty) {
                    passengersDirty = false;
                    out.add(new WrapperPlayServerSetPassengers(entityId, passengerIds.clone()));
                }
            }
        }
    }

    public synchronized void clearDirtyFlags() {
        if (metadata.hasDirty()) {
            metadata.drainDirty();
        }
        dirtyEquipmentSlots.clear();
        equipmentDirty = false;
        attributesDirty = false;
        passengersDirty = false;
    }

    private WrapperPlayServerEntityEquipment buildEquipmentPacket() {
        List<Equipment> list = new ArrayList<>(Math.max(1, equipment.size() + equipmentOverlay.size() + pendingClearSlots.size()));
        for (EquipmentSlot slot : EQUIPMENT_SLOTS) {
            ItemStack overlay = equipmentOverlay.get(slot);
            if (overlay != null) {
                list.add(new Equipment(slot, overlay));
            } else {
                ItemStack base = equipment.get(slot);
                if (base != null) {
                    list.add(new Equipment(slot, base));
                } else if (pendingClearSlots.remove(slot)) {
                    // Explicitly clear only slots that were previously populated and then removed
                    list.add(new Equipment(slot, ItemStack.EMPTY));
                }
            }
        }
        if (list.isEmpty()) {
            list.add(new Equipment(EquipmentSlot.MAIN_HAND, ItemStack.EMPTY));
        }
        return new WrapperPlayServerEntityEquipment(entityId, list);
    }

    /** Encodes only slots touched since the last flush instead of re-serializing all armor/hand slots. */
    private @Nullable WrapperPlayServerEntityEquipment buildDirtyEquipmentPacket() {
        if (dirtyEquipmentSlots.isEmpty()) {
            return null;
        }
        List<Equipment> list = new ArrayList<>(dirtyEquipmentSlots.size());
        for (EquipmentSlot slot : dirtyEquipmentSlots) {
            ItemStack overlay = equipmentOverlay.get(slot);
            if (overlay != null) {
                list.add(new Equipment(slot, overlay));
            } else {
                ItemStack base = equipment.get(slot);
                if (base != null) {
                    list.add(new Equipment(slot, base));
                } else if (pendingClearSlots.remove(slot)) {
                    list.add(new Equipment(slot, ItemStack.EMPTY));
                }
            }
        }
        dirtyEquipmentSlots.clear();
        equipmentDirty = false;
        if (list.isEmpty()) {
            return null;
        }
        return new WrapperPlayServerEntityEquipment(entityId, list);
    }

    private synchronized WrapperPlayServerUpdateAttributes buildAttributesPacket() {
        List<WrapperPlayServerUpdateAttributes.Property> props = new ArrayList<>(attributes.size());
        for (Map.Entry<Attribute, Double> entry : attributes.entrySet()) {
            props.add(new WrapperPlayServerUpdateAttributes.Property(
                entry.getKey(),
                entry.getValue(),
                List.of()
            ));
        }
        return new WrapperPlayServerUpdateAttributes(entityId, props);
    }

    private static float angleDifference(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg) % 360.0f;
        if (diff > 180.0f) {
            diff -= 360.0f;
        } else if (diff < -180.0f) {
            diff += 360.0f;
        }
        return diff;
    }

    public synchronized void setEquipmentMap(java.util.Map<EquipmentSlot, ItemStack> items) {
        boolean changed = false;
        for (EquipmentSlot slot : EQUIPMENT_SLOTS) {
            ItemStack old = equipment.get(slot);
            ItemStack next = items != null ? items.get(slot) : null;
            if (old == next || (old != null && old.equals(next))) {
                continue;
            }
            boolean overlay = equipmentOverlay.containsKey(slot);
            if (next == null) {
                equipment.remove(slot);
                if (!overlay) {
                    pendingClearSlots.add(slot);
                    dirtyEquipmentSlots.add(slot);
                    changed = true;
                }
            } else {
                equipment.put(slot, next);
                pendingClearSlots.remove(slot);
                if (!overlay) {
                    dirtyEquipmentSlots.add(slot);
                    changed = true;
                }
            }
        }
        if (changed) {
            equipmentDirty = true;
        }
    }

    public void appendRotationPackets(float yaw, float pitch, List<PacketWrapper<?>> out) {
        out.add(new WrapperPlayServerEntityRotation(entityId, yaw, pitch, false));
        if (hasHeadLook) {
            out.add(new WrapperPlayServerEntityHeadLook(entityId, yaw));
        }
        this.lastSentYaw = yaw;
        this.lastSentPitch = pitch;
    }

    public WrapperPlayServerDestroyEntities buildDestroyPacket() {
        return new WrapperPlayServerDestroyEntities(entityId);
    }
}
