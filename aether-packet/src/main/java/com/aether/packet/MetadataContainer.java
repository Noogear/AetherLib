package com.aether.packet;

import com.aether.common.math.QuaternionMath;
import com.github.retrooper.packetevents.protocol.entity.armadillo.ArmadilloState;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataType;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.sniffer.SnifferState;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3f;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Dirty-tracked entity DataWatcher container with overlay rollback support for temporary action traits.
 */
public final class MetadataContainer implements MetadataWriter {

    private final MetadataSchemaRegistry schema;
    private final Int2ObjectOpenHashMap<EntityData<?>> baseEntries = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<EntityData<?>> overlayEntries = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<EntityData<?>> pendingResetEntries = new Int2ObjectOpenHashMap<>();
    private final BitSet dirtyIndices = new BitSet(32);
    private boolean overlayMode = false;

    public MetadataContainer(MetadataSchemaRegistry schema) {
        this.schema = schema;
    }

    public MetadataSchemaRegistry schema() {
        return schema;
    }

    public synchronized void beginOverlay() {
        overlayMode = true;
    }

    public synchronized void endOverlay() {
        overlayMode = false;
    }

    public synchronized boolean hasOverlayAt(int index) {
        return overlayEntries.containsKey(index);
    }

    /**
     * Clears all temporary action metadata overlays and marks affected indices dirty so viewers revert cleanly.
     */
    public synchronized void clearOverlays() {
        if (overlayEntries.isEmpty()) {
            overlayMode = false;
            return;
        }
        for (Int2ObjectMap.Entry<EntityData<?>> entry : overlayEntries.int2ObjectEntrySet()) {
            int idx = entry.getIntKey();
            dirtyIndices.set(idx);
            if (!baseEntries.containsKey(idx)) {
                EntityData<?> reset = buildDefaultResetEntry(idx, entry.getValue().getType());
                if (reset != null) {
                    pendingResetEntries.put(idx, reset);
                }
            }
        }
        overlayEntries.clear();
        overlayMode = false;
    }

    public synchronized <T> void set(int index, EntityDataType<T> type, T value) {
        EntityData<T> entry = new EntityData<>(index, type, value);
        pendingResetEntries.remove(index);
        if (overlayMode) {
            EntityData<?> previous = effective(index);
            if (!valuesEqual(previous, entry)) {
                overlayEntries.put(index, entry);
                dirtyIndices.set(index);
            }
        } else {
            EntityData<?> previous = baseEntries.get(index);
            if (!valuesEqual(previous, entry)) {
                baseEntries.put(index, entry);
                if (!overlayEntries.containsKey(index)) {
                    dirtyIndices.set(index);
                }
            }
        }
    }

    public synchronized void setBit(int index, byte bit, boolean enabled) {
        EntityData<?> current = effective(index);
        byte mask = current != null && current.getValue() instanceof Byte b ? b : 0;
        byte updated = enabled ? (byte) (mask | bit) : (byte) (mask & ~bit);
        if (updated != mask || current == null) {
            set(index, EntityDataTypes.BYTE, updated);
        }
    }

    public synchronized boolean hasDirty() {
        return !dirtyIndices.isEmpty();
    }

    public synchronized List<EntityData<?>> drainDirty() {
        if (dirtyIndices.isEmpty()) {
            return List.of();
        }
        List<EntityData<?>> result = new ArrayList<>(dirtyIndices.cardinality());
        for (int idx = dirtyIndices.nextSetBit(0); idx >= 0; idx = dirtyIndices.nextSetBit(idx + 1)) {
            EntityData<?> data = effective(idx);
            if (data != null) {
                pendingResetEntries.remove(idx);
                result.add(data);
            } else {
                EntityData<?> reset = pendingResetEntries.remove(idx);
                if (reset != null) {
                    result.add(reset);
                }
            }
        }
        dirtyIndices.clear();
        return result;
    }

    private static @Nullable EntityData<?> buildDefaultResetEntry(int index, EntityDataType<?> type) {
        if (type == EntityDataTypes.BOOLEAN) {
            return new EntityData<>(index, EntityDataTypes.BOOLEAN, Boolean.FALSE);
        }
        if (type == EntityDataTypes.BYTE) {
            return new EntityData<>(index, EntityDataTypes.BYTE, (byte) 0);
        }
        if (type == EntityDataTypes.INT) {
            return new EntityData<>(index, EntityDataTypes.INT, 0);
        }
        if (type == EntityDataTypes.FLOAT) {
            return new EntityData<>(index, EntityDataTypes.FLOAT, 0.0f);
        }
        if (type == EntityDataTypes.ENTITY_POSE) {
            return new EntityData<>(index, EntityDataTypes.ENTITY_POSE, EntityPose.STANDING);
        }
        if (type == EntityDataTypes.ARMADILLO_STATE) {
            return new EntityData<>(index, EntityDataTypes.ARMADILLO_STATE, ArmadilloState.IDLE);
        }
        if (type == EntityDataTypes.SNIFFER_STATE) {
            return new EntityData<>(index, EntityDataTypes.SNIFFER_STATE, SnifferState.IDLING);
        }
        if (type == EntityDataTypes.QUATERNION) {
            return new EntityData<>(index, EntityDataTypes.QUATERNION, new Quaternion4f(0.0f, 0.0f, 0.0f, 1.0f));
        }
        if (type == EntityDataTypes.ROTATION) {
            return new EntityData<>(index, EntityDataTypes.ROTATION, new Vector3f(0.0f, 0.0f, 0.0f));
        }
        if (type == EntityDataTypes.VECTOR3F) {
            return new EntityData<>(index, EntityDataTypes.VECTOR3F, new Vector3f(0.0f, 0.0f, 0.0f));
        }
        return null;
    }

    public synchronized List<EntityData<?>> snapshotAll() {
        Int2ObjectOpenHashMap<EntityData<?>> merged = new Int2ObjectOpenHashMap<>(baseEntries);
        merged.putAll(overlayEntries);
        return new ArrayList<>(merged.values());
    }

    public synchronized @Nullable Object getRawValue(int index) {
        EntityData<?> data = effective(index);
        return data != null ? data.getValue() : null;
    }

    private @Nullable EntityData<?> effective(int index) {
        EntityData<?> overlay = overlayEntries.get(index);
        return overlay != null ? overlay : baseEntries.get(index);
    }

    private static boolean valuesEqual(@Nullable EntityData<?> a, EntityData<?> b) {
        if (a == null) {
            return false;
        }
        return a.getType().equals(b.getType()) && java.util.Objects.equals(a.getValue(), b.getValue());
    }

    @Override
    public void setInvisible(boolean invisible) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_INVISIBLE, invisible);
    }

    @Override
    public void setSilent(boolean silent) {
        set(MetadataSchemaRegistry.ENTITY_SILENT, EntityDataTypes.BOOLEAN, silent);
    }

    @Override
    public void setNoGravity(boolean noGravity) {
        set(MetadataSchemaRegistry.ENTITY_NO_GRAVITY, EntityDataTypes.BOOLEAN, noGravity);
    }

    @Override
    public void setGlowing(boolean glowing) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_GLOWING, glowing);
    }

    @Override
    public void setOnFire(boolean onFire) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_ON_FIRE, onFire);
    }

    @Override
    public void setPose(EntityPose pose) {
        set(MetadataSchemaRegistry.ENTITY_POSE, EntityDataTypes.ENTITY_POSE, pose);
    }

    @Override
    public void setCustomName(@Nullable Component name) {
        set(MetadataSchemaRegistry.ENTITY_CUSTOM_NAME, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.ofNullable(name));
    }

    @Override
    public void setCustomNameVisible(boolean visible) {
        set(MetadataSchemaRegistry.ENTITY_CUSTOM_NAME_VISIBLE, EntityDataTypes.BOOLEAN, visible);
    }

    @Override
    public void setBaby(boolean baby) {
        set(MetadataSchemaRegistry.AGEABLE_IS_BABY, EntityDataTypes.BOOLEAN, baby);
    }

    @Override
    public void setElytraFlying(boolean flying) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_ELYTRA, flying);
    }

    @Override
    public void setTamed(boolean tamed) {
        setBit(MetadataSchemaRegistry.TAMEABLE_FLAGS, MetadataSchemaRegistry.TAMEABLE_TAMED, tamed);
    }

    @Override
    public void setSitting(boolean sitting) {
        setBit(MetadataSchemaRegistry.TAMEABLE_FLAGS, MetadataSchemaRegistry.TAMEABLE_SITTING, sitting);
    }

    @Override
    public void setAggressive(boolean aggressive) {
        setBit(MetadataSchemaRegistry.MOB_FLAGS, MetadataSchemaRegistry.MOB_FLAG_AGGRESSIVE, aggressive);
    }

    @Override
    public void setArmorStandFlags(boolean small, boolean arms, boolean noBasePlate, boolean marker) {
        byte mask = 0;
        if (small) mask |= MetadataSchemaRegistry.ARMOR_STAND_SMALL;
        if (arms) mask |= MetadataSchemaRegistry.ARMOR_STAND_ARMS;
        if (noBasePlate) mask |= MetadataSchemaRegistry.ARMOR_STAND_NO_BASE_PLATE;
        if (marker) mask |= MetadataSchemaRegistry.ARMOR_STAND_MARKER;
        set(MetadataSchemaRegistry.ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, mask);
    }

    @Override
    public void setArmorStandHeadRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_HEAD_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setArmorStandBodyRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_BODY_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setArmorStandLeftArmRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_LEFT_ARM_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setArmorStandRightArmRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_ARM_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setArmorStandLeftLegRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_LEFT_LEG_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setArmorStandRightLegRotation(float x, float y, float z) {
        set(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_LEG_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    @Override
    public void setPlayerSkinParts(byte mask) {
        set(schema.playerSkinPartsIndex(), EntityDataTypes.BYTE, mask);
    }

    @Override
    public void setDisplayScale(float x, float y, float z) {
        set(MetadataSchemaRegistry.DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(x, y, z));
    }

    @Override
    public void setDisplayLeftRotation(float x, float y, float z, float w) {
        set(MetadataSchemaRegistry.DISPLAY_LEFT_ROTATION, EntityDataTypes.QUATERNION, new Quaternion4f(x, y, z, w));
    }

    @Override
    public void setDisplayLeftRotationEulerDeg(float pitch, float yaw, float roll) {
        float[] rotation = new float[4];
        QuaternionMath.fromEulerDeg(pitch, yaw, roll, rotation);
        setDisplayLeftRotation(rotation[0], rotation[1], rotation[2], rotation[3]);
    }

    @Override
    public void setDisplayRightRotation(float x, float y, float z, float w) {
        set(MetadataSchemaRegistry.DISPLAY_RIGHT_ROTATION, EntityDataTypes.QUATERNION, new Quaternion4f(x, y, z, w));
    }

    @Override
    public void setDisplayInterpolation(int delayTicks, int transformDurationTicks, int posRotDurationTicks) {
        set(MetadataSchemaRegistry.DISPLAY_INTERPOLATION_DELAY, EntityDataTypes.INT, delayTicks);
        set(MetadataSchemaRegistry.DISPLAY_TRANSFORM_INTERP_DURATION, EntityDataTypes.INT, transformDurationTicks);
        set(MetadataSchemaRegistry.DISPLAY_POS_ROT_INTERP_DURATION, EntityDataTypes.INT, posRotDurationTicks);
    }

    @Override
    public void setDisplayBlockState(int globalBlockStateId) {
        set(MetadataSchemaRegistry.BLOCK_DISPLAY_STATE, EntityDataTypes.BLOCK_STATE, globalBlockStateId);
    }

    @Override
    public void setDisplayTranslation(float x, float y, float z) {
        set(MetadataSchemaRegistry.DISPLAY_TRANSLATION, EntityDataTypes.VECTOR3F, new Vector3f(x, y, z));
    }

    @Override
    public void setTextDisplayText(Component text) {
        set(MetadataSchemaRegistry.TEXT_DISPLAY_TEXT, EntityDataTypes.ADV_COMPONENT, text);
    }

    @Override
    public void setTextDisplayStyle(int lineWidth, int backgroundColor, byte opacity, boolean shadow, boolean seeThrough) {
        set(MetadataSchemaRegistry.TEXT_DISPLAY_LINE_WIDTH, EntityDataTypes.INT, lineWidth);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_BACKGROUND_COLOR, EntityDataTypes.INT, backgroundColor);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_OPACITY, EntityDataTypes.BYTE, opacity);
        byte flags = 0;
        if (shadow) flags |= MetadataSchemaRegistry.TEXT_SHADOW;
        if (seeThrough) flags |= MetadataSchemaRegistry.TEXT_SEE_THROUGH;
        set(MetadataSchemaRegistry.TEXT_DISPLAY_FLAGS, EntityDataTypes.BYTE, flags);
    }

    @Override
    public void setInteractionSize(float width, float height, boolean responsive) {
        set(MetadataSchemaRegistry.INTERACTION_WIDTH, EntityDataTypes.FLOAT, width);
        set(MetadataSchemaRegistry.INTERACTION_HEIGHT, EntityDataTypes.FLOAT, height);
        set(MetadataSchemaRegistry.INTERACTION_RESPONSIVE, EntityDataTypes.BOOLEAN, responsive);
    }

    @Override
    public void setSlimeSize(int size) {
        set(MetadataSchemaRegistry.SLIME_SIZE, EntityDataTypes.INT, size);
    }

    @Override
    public void setArmadilloState(String stateName) {
        ArmadilloState state = ArmadilloState.valueOf(stateName.toUpperCase(Locale.ROOT));
        set(MetadataSchemaRegistry.ARMADILLO_STATE, EntityDataTypes.ARMADILLO_STATE, state);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void setCustomRaw(int index, EntityDataType<?> type, Object value) {
        set(index, (EntityDataType<Object>) type, value);
    }

    public void setCrouching(boolean crouching) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, (byte) 0x02, crouching);
    }

    @Override
    public void setDisplayBillboard(byte billboardOrdinal) {
        set(MetadataSchemaRegistry.DISPLAY_BILLBOARD, EntityDataTypes.BYTE, billboardOrdinal);
    }

    @Override
    public void setDisplayBrightness(int packedBrightness) {
        set(MetadataSchemaRegistry.DISPLAY_BRIGHTNESS, EntityDataTypes.INT, packedBrightness);
    }

    @Override
    public void setDisplayViewRange(float viewRange) {
        set(MetadataSchemaRegistry.DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, viewRange);
    }

    @Override
    public void setDisplayShadow(float shadowRadius, float shadowStrength) {
        set(MetadataSchemaRegistry.DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, shadowRadius);
        set(MetadataSchemaRegistry.DISPLAY_SHADOW_STRENGTH, EntityDataTypes.FLOAT, shadowStrength);
    }

    @Override
    public void setDisplayItem(com.github.retrooper.packetevents.protocol.item.ItemStack item, byte transformOrdinal) {
        set(MetadataSchemaRegistry.ITEM_DISPLAY_ITEM, EntityDataTypes.ITEMSTACK, item);
        set(MetadataSchemaRegistry.ITEM_DISPLAY_TRANSFORM, EntityDataTypes.BYTE, transformOrdinal);
    }

    public void setTextDisplayStyle(
            int lineWidth,
            int backgroundColor,
            byte textOpacity,
            boolean shadow,
            boolean seeThrough,
            boolean defaultBackground,
            byte alignmentOrdinal
    ) {
        set(MetadataSchemaRegistry.TEXT_DISPLAY_LINE_WIDTH, EntityDataTypes.INT, lineWidth);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_BACKGROUND_COLOR, EntityDataTypes.INT, backgroundColor);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_OPACITY, EntityDataTypes.BYTE, textOpacity);
        byte flags = 0;
        if (shadow) flags |= 0x01;
        if (seeThrough) flags |= 0x02;
        if (defaultBackground) flags |= 0x04;
        flags |= (byte) ((alignmentOrdinal & 0x03) << 3);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_FLAGS, EntityDataTypes.BYTE, flags);
    }
}
