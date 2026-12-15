package com.aether.packet;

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
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Dirty-tracked entity DataWatcher container with inline 32-slot array + {@code int} dirty mask
 * (lazy overflow map for indices &ge; 32) and overlay rollback support.
 */
public final class MetadataContainer {

    private static final int INLINE_SLOTS = 32;

    private final MetadataSchemaRegistry schema;
    private final EntityData<?>[] base = new EntityData<?>[INLINE_SLOTS];
    private @Nullable EntityData<?>[] overlay;
    private @Nullable EntityData<?>[] pendingReset;
    private int baseMask;
    private int overlayMask;
    private int dirtyMask;
    private @Nullable Int2ObjectOpenHashMap<EntityData<?>> baseOverflow;
    private @Nullable Int2ObjectOpenHashMap<EntityData<?>> overlayOverflow;
    private @Nullable Int2ObjectOpenHashMap<EntityData<?>> resetOverflow;
    private @Nullable BitSet dirtyOverflow;
    private boolean overlayMode;
    private int overlayDepth;

    public MetadataContainer(MetadataSchemaRegistry schema) {
        this.schema = schema;
    }

    public MetadataSchemaRegistry schema() {
        return schema;
    }

    public synchronized void beginOverlay() {
        overlayDepth++;
        overlayMode = true;
    }

    public synchronized void endOverlay() {
        if (overlayDepth > 0) {
            overlayDepth--;
        }
        if (overlayDepth == 0) {
            overlayMode = false;
        }
    }

    public synchronized boolean hasOverlayAt(int index) {
        if ((index & ~31) == 0) return (overlayMask & (1 << index)) != 0;
        return overlayOverflow != null && overlayOverflow.containsKey(index);
    }

    /**
     * Clears all temporary action metadata overlays and marks affected indices dirty so viewers revert cleanly.
     */
    public synchronized void clearOverlays() {
        int mask = overlayMask;
        if (mask != 0 && overlay != null) {
            while (mask != 0) {
                int idx = Integer.numberOfTrailingZeros(mask);
                int bit = 1 << idx;
                mask &= ~bit;
                EntityData<?> ov = overlay[idx];
                overlay[idx] = null;
                dirtyMask |= bit;
                if ((baseMask & bit) == 0 && ov != null) {
                    EntityData<?> reset = buildDefaultResetEntry(idx, ov.getType());
                    if (reset != null) {
                        if (pendingReset == null) pendingReset = new EntityData<?>[INLINE_SLOTS];
                        pendingReset[idx] = reset;
                    }
                }
            }
            overlayMask = 0;
        }
        if (overlayOverflow != null && !overlayOverflow.isEmpty()) {
            for (Int2ObjectMap.Entry<EntityData<?>> entry : overlayOverflow.int2ObjectEntrySet()) {
                int idx = entry.getIntKey();
                markDirtyOverflow(idx);
                if (baseOverflow == null || !baseOverflow.containsKey(idx)) {
                    EntityData<?> reset = buildDefaultResetEntry(idx, entry.getValue().getType());
                    if (reset != null) {
                        if (resetOverflow == null) resetOverflow = new Int2ObjectOpenHashMap<>(4);
                        resetOverflow.put(idx, reset);
                    }
                }
            }
            overlayOverflow.clear();
        }
        overlayMode = false;
        overlayDepth = 0;
    }

    public synchronized <T> void set(int index, EntityDataType<T> type, T value) {
        if ((index & ~31) == 0) {
            int bit = 1 << index;
            if (pendingReset != null) pendingReset[index] = null;
            if (overlayMode) {
                EntityData<?> prev = effectiveInline(index);
                if (matches(prev, type, value)) return;
                if (overlay == null) overlay = new EntityData<?>[INLINE_SLOTS];
                overlay[index] = new EntityData<>(index, type, value);
                overlayMask |= bit;
                dirtyMask |= bit;
            } else {
                EntityData<?> prev = base[index];
                if (matches(prev, type, value)) return;
                base[index] = new EntityData<>(index, type, value);
                baseMask |= bit;
                if ((overlayMask & bit) == 0) dirtyMask |= bit;
            }
            return;
        }
        if (resetOverflow != null) resetOverflow.remove(index);
        if (overlayMode) {
            EntityData<?> prev = effectiveOverflow(index);
            if (matches(prev, type, value)) return;
            if (overlayOverflow == null) overlayOverflow = new Int2ObjectOpenHashMap<>(4);
            overlayOverflow.put(index, new EntityData<>(index, type, value));
            markDirtyOverflow(index);
        } else {
            EntityData<?> prev = baseOverflow != null ? baseOverflow.get(index) : null;
            if (matches(prev, type, value)) return;
            if (baseOverflow == null) baseOverflow = new Int2ObjectOpenHashMap<>(4);
            baseOverflow.put(index, new EntityData<>(index, type, value));
            if (overlayOverflow == null || !overlayOverflow.containsKey(index)) markDirtyOverflow(index);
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
        return dirtyMask != 0 || (dirtyOverflow != null && !dirtyOverflow.isEmpty());
    }

    public synchronized List<EntityData<?>> drainDirty() {
        int mask = dirtyMask;
        boolean hasOv = dirtyOverflow != null && !dirtyOverflow.isEmpty();
        if (mask == 0 && !hasOv) return List.of();
        int cap = Integer.bitCount(mask) + (hasOv ? dirtyOverflow.cardinality() : 0);
        List<EntityData<?>> result = new ArrayList<>(cap);
        while (mask != 0) {
            int idx = Integer.numberOfTrailingZeros(mask);
            mask &= ~(1 << idx);
            EntityData<?> data = effectiveInline(idx);
            if (data != null) {
                if (pendingReset != null) pendingReset[idx] = null;
                result.add(data);
            } else if (pendingReset != null && pendingReset[idx] != null) {
                result.add(pendingReset[idx]);
                pendingReset[idx] = null;
            }
        }
        dirtyMask = 0;
        if (hasOv) {
            for (int idx = dirtyOverflow.nextSetBit(0); idx >= 0; idx = dirtyOverflow.nextSetBit(idx + 1)) {
                EntityData<?> data = effectiveOverflow(idx);
                if (data != null) {
                    if (resetOverflow != null) resetOverflow.remove(idx);
                    result.add(data);
                } else if (resetOverflow != null) {
                    EntityData<?> reset = resetOverflow.remove(idx);
                    if (reset != null) result.add(reset);
                }
            }
            dirtyOverflow.clear();
        }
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
        int combined = baseMask | overlayMask;
        int ovSize = (baseOverflow != null ? baseOverflow.size() : 0) + (overlayOverflow != null ? overlayOverflow.size() : 0);
        if (combined == 0 && ovSize == 0) return List.of();
        List<EntityData<?>> out = new ArrayList<>(Integer.bitCount(combined) + ovSize);
        while (combined != 0) {
            int idx = Integer.numberOfTrailingZeros(combined);
            combined &= ~(1 << idx);
            out.add(effectiveInline(idx));
        }
        if (ovSize > 0) {
            Int2ObjectOpenHashMap<EntityData<?>> merged = new Int2ObjectOpenHashMap<>(ovSize);
            if (baseOverflow != null) merged.putAll(baseOverflow);
            if (overlayOverflow != null) merged.putAll(overlayOverflow);
            out.addAll(merged.values());
        }
        return out;
    }

    public synchronized @Nullable Object getRawValue(int index) {
        EntityData<?> data = effective(index);
        return data != null ? data.getValue() : null;
    }

    private @Nullable EntityData<?> effectiveInline(int index) {
        EntityData<?> ov = overlay != null ? overlay[index] : null;
        return ov != null ? ov : base[index];
    }

    private @Nullable EntityData<?> effectiveOverflow(int index) {
        EntityData<?> ov = overlayOverflow != null ? overlayOverflow.get(index) : null;
        return ov != null ? ov : (baseOverflow != null ? baseOverflow.get(index) : null);
    }

    private @Nullable EntityData<?> effective(int index) {
        return (index & ~31) == 0 ? effectiveInline(index) : effectiveOverflow(index);
    }

    private void markDirtyOverflow(int index) {
        if (dirtyOverflow == null) dirtyOverflow = new BitSet();
        dirtyOverflow.set(index);
    }

    private static boolean matches(@Nullable EntityData<?> existing, EntityDataType<?> type, @Nullable Object value) {
        return existing != null && existing.getType().equals(type) && Objects.equals(existing.getValue(), value);
    }

    public void setInvisible(boolean invisible) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_INVISIBLE, invisible);
    }

    public void setSilent(boolean silent) {
        set(MetadataSchemaRegistry.ENTITY_SILENT, EntityDataTypes.BOOLEAN, silent);
    }

    public void setNoGravity(boolean noGravity) {
        set(MetadataSchemaRegistry.ENTITY_NO_GRAVITY, EntityDataTypes.BOOLEAN, noGravity);
    }

    public void setGlowing(boolean glowing) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_GLOWING, glowing);
    }

    public void setOnFire(boolean onFire) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_ON_FIRE, onFire);
    }

    public void setPose(EntityPose pose) {
        set(MetadataSchemaRegistry.ENTITY_POSE, EntityDataTypes.ENTITY_POSE, pose);
    }

    public void setCustomName(@Nullable Component name) {
        set(MetadataSchemaRegistry.ENTITY_CUSTOM_NAME, EntityDataTypes.OPTIONAL_ADV_COMPONENT, Optional.ofNullable(name));
    }

    public void setCustomNameVisible(boolean visible) {
        set(MetadataSchemaRegistry.ENTITY_CUSTOM_NAME_VISIBLE, EntityDataTypes.BOOLEAN, visible);
    }

    public void setBaby(boolean baby) {
        set(MetadataSchemaRegistry.AGEABLE_IS_BABY, EntityDataTypes.BOOLEAN, baby);
    }

    public void setElytraFlying(boolean flying) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, MetadataSchemaRegistry.FLAG_ELYTRA, flying);
    }

    public void setTamed(boolean tamed) {
        setBit(MetadataSchemaRegistry.TAMEABLE_FLAGS, MetadataSchemaRegistry.TAMEABLE_TAMED, tamed);
    }

    public void setSitting(boolean sitting) {
        setBit(MetadataSchemaRegistry.TAMEABLE_FLAGS, MetadataSchemaRegistry.TAMEABLE_SITTING, sitting);
    }

    public void setAggressive(boolean aggressive) {
        setBit(MetadataSchemaRegistry.MOB_FLAGS, MetadataSchemaRegistry.MOB_FLAG_AGGRESSIVE, aggressive);
    }

    public void setArmorStandFlags(boolean small, boolean arms, boolean noBasePlate, boolean marker) {
        byte mask = 0;
        if (small) mask |= MetadataSchemaRegistry.ARMOR_STAND_SMALL;
        if (arms) mask |= MetadataSchemaRegistry.ARMOR_STAND_ARMS;
        if (noBasePlate) mask |= MetadataSchemaRegistry.ARMOR_STAND_NO_BASE_PLATE;
        if (marker) mask |= MetadataSchemaRegistry.ARMOR_STAND_MARKER;
        set(MetadataSchemaRegistry.ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, mask);
    }

    public synchronized void setArmorStandHeadRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_HEAD_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_HEAD_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    public synchronized void setArmorStandBodyRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_BODY_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_BODY_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    public synchronized void setArmorStandLeftArmRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_LEFT_ARM_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_LEFT_ARM_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    public synchronized void setArmorStandRightArmRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_ARM_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_ARM_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    public synchronized void setArmorStandLeftLegRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_LEFT_LEG_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_LEFT_LEG_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    public synchronized void setArmorStandRightLegRotation(float x, float y, float z) {
        if (sameRotation(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_LEG_ROT, x, y, z)) return;
        set(MetadataSchemaRegistry.ARMOR_STAND_RIGHT_LEG_ROT, EntityDataTypes.ROTATION, new Vector3f(x, y, z));
    }

    private boolean sameRotation(int index, float x, float y, float z) {
        EntityData<?> existing = effective(index);
        if (existing == null || !(existing.getValue() instanceof Vector3f v)) return false;
        return Float.compare(v.x, x) == 0 && Float.compare(v.y, y) == 0 && Float.compare(v.z, z) == 0;
    }

    public void setPlayerSkinParts(byte mask) {
        set(schema.playerSkinPartsIndex(), EntityDataTypes.BYTE, mask);
    }

    public synchronized void setDisplayScale(float x, float y, float z) {
        if (sameVector3f(MetadataSchemaRegistry.DISPLAY_SCALE, x, y, z)) return;
        set(MetadataSchemaRegistry.DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(x, y, z));
    }

    public synchronized void setDisplayLeftRotation(float x, float y, float z, float w) {
        if (sameQuaternion(MetadataSchemaRegistry.DISPLAY_LEFT_ROTATION, x, y, z, w)) return;
        set(MetadataSchemaRegistry.DISPLAY_LEFT_ROTATION, EntityDataTypes.QUATERNION, new Quaternion4f(x, y, z, w));
    }

    private boolean sameQuaternion(int index, float x, float y, float z, float w) {
        EntityData<?> existing = effective(index);
        if (existing == null || !(existing.getValue() instanceof Quaternion4f q)) return false;
        return Float.compare(q.getX(), x) == 0 && Float.compare(q.getY(), y) == 0
                && Float.compare(q.getZ(), z) == 0 && Float.compare(q.getW(), w) == 0;
    }

    public synchronized void setDisplayLeftRotationEulerDeg(float pitch, float yaw, float roll) {
        Quaternionf q = new Quaternionf().rotationYXZ(
                (float) Math.toRadians(yaw), (float) Math.toRadians(pitch), (float) Math.toRadians(roll));
        setDisplayLeftRotation(q.x, q.y, q.z, q.w);
    }

    public synchronized void setDisplayRightRotation(float x, float y, float z, float w) {
        if (sameQuaternion(MetadataSchemaRegistry.DISPLAY_RIGHT_ROTATION, x, y, z, w)) return;
        set(MetadataSchemaRegistry.DISPLAY_RIGHT_ROTATION, EntityDataTypes.QUATERNION, new Quaternion4f(x, y, z, w));
    }

    public synchronized void setDisplayInterpolation(int delayTicks, int transformDurationTicks, int posRotDurationTicks) {
        set(MetadataSchemaRegistry.DISPLAY_INTERPOLATION_DELAY, EntityDataTypes.INT, delayTicks);
        set(MetadataSchemaRegistry.DISPLAY_TRANSFORM_INTERP_DURATION, EntityDataTypes.INT, transformDurationTicks);
        set(MetadataSchemaRegistry.DISPLAY_POS_ROT_INTERP_DURATION, EntityDataTypes.INT, posRotDurationTicks);
    }

    public void setDisplayBlockState(int globalBlockStateId) {
        set(MetadataSchemaRegistry.BLOCK_DISPLAY_STATE, EntityDataTypes.BLOCK_STATE, globalBlockStateId);
    }

    public synchronized void setDisplayTranslation(float x, float y, float z) {
        if (sameVector3f(MetadataSchemaRegistry.DISPLAY_TRANSLATION, x, y, z)) return;
        set(MetadataSchemaRegistry.DISPLAY_TRANSLATION, EntityDataTypes.VECTOR3F, new Vector3f(x, y, z));
    }

    private boolean sameVector3f(int index, float x, float y, float z) {
        EntityData<?> existing = effective(index);
        if (existing == null || !(existing.getValue() instanceof Vector3f v)) return false;
        return Float.compare(v.x, x) == 0 && Float.compare(v.y, y) == 0 && Float.compare(v.z, z) == 0;
    }

    public void setTextDisplayText(Component text) {
        set(MetadataSchemaRegistry.TEXT_DISPLAY_TEXT, EntityDataTypes.ADV_COMPONENT, text);
    }

    public synchronized void setTextDisplayStyle(int lineWidth, int backgroundColor, byte opacity, boolean shadow, boolean seeThrough) {
        set(MetadataSchemaRegistry.TEXT_DISPLAY_LINE_WIDTH, EntityDataTypes.INT, lineWidth);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_BACKGROUND_COLOR, EntityDataTypes.INT, backgroundColor);
        set(MetadataSchemaRegistry.TEXT_DISPLAY_OPACITY, EntityDataTypes.BYTE, opacity);
        byte flags = 0;
        if (shadow) flags |= MetadataSchemaRegistry.TEXT_SHADOW;
        if (seeThrough) flags |= MetadataSchemaRegistry.TEXT_SEE_THROUGH;
        set(MetadataSchemaRegistry.TEXT_DISPLAY_FLAGS, EntityDataTypes.BYTE, flags);
    }

    public synchronized void setInteractionSize(float width, float height, boolean responsive) {
        set(MetadataSchemaRegistry.INTERACTION_WIDTH, EntityDataTypes.FLOAT, width);
        set(MetadataSchemaRegistry.INTERACTION_HEIGHT, EntityDataTypes.FLOAT, height);
        set(MetadataSchemaRegistry.INTERACTION_RESPONSIVE, EntityDataTypes.BOOLEAN, responsive);
    }

    public void setSlimeSize(int size) {
        set(MetadataSchemaRegistry.SLIME_SIZE, EntityDataTypes.INT, size);
    }

    public void setArmadilloState(String stateName) {
        ArmadilloState state = ArmadilloState.valueOf(stateName.toUpperCase(Locale.ROOT));
        set(MetadataSchemaRegistry.ARMADILLO_STATE, EntityDataTypes.ARMADILLO_STATE, state);
    }

    @SuppressWarnings("unchecked")
    public void setCustomRaw(int index, EntityDataType<?> type, Object value) {
        set(index, (EntityDataType<Object>) type, value);
    }

    public void setCrouching(boolean crouching) {
        setBit(MetadataSchemaRegistry.ENTITY_FLAGS, (byte) 0x02, crouching);
    }

    public void setDisplayBillboard(byte billboardOrdinal) {
        set(MetadataSchemaRegistry.DISPLAY_BILLBOARD, EntityDataTypes.BYTE, billboardOrdinal);
    }

    public void setDisplayBrightness(int packedBrightness) {
        set(MetadataSchemaRegistry.DISPLAY_BRIGHTNESS, EntityDataTypes.INT, packedBrightness);
    }

    public void setDisplayViewRange(float viewRange) {
        set(MetadataSchemaRegistry.DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, viewRange);
    }

    public void setDisplayShadow(float shadowRadius, float shadowStrength) {
        set(MetadataSchemaRegistry.DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, shadowRadius);
        set(MetadataSchemaRegistry.DISPLAY_SHADOW_STRENGTH, EntityDataTypes.FLOAT, shadowStrength);
    }

    public void setDisplayItem(com.github.retrooper.packetevents.protocol.item.ItemStack item, byte transformOrdinal) {
        set(MetadataSchemaRegistry.ITEM_DISPLAY_ITEM, EntityDataTypes.ITEMSTACK, item);
        set(MetadataSchemaRegistry.ITEM_DISPLAY_TRANSFORM, EntityDataTypes.BYTE, transformOrdinal);
    }

    public synchronized void setTextDisplayStyle(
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
