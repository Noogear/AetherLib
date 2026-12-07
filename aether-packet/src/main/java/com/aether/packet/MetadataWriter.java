package com.aether.packet;

import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Dirty-tracked entity metadata mutator abstraction. Implementations map logical fields to
 * version-appropriate PacketEvents DataWatcher indices without exposing raw byte indices.
 */
public interface MetadataWriter {

    void setInvisible(boolean invisible);

    void setSilent(boolean silent);

    void setNoGravity(boolean noGravity);

    void setGlowing(boolean glowing);

    void setOnFire(boolean onFire);

    void setPose(EntityPose pose);

    void setCustomName(@Nullable Component name);

    void setCustomNameVisible(boolean visible);

    void setBaby(boolean baby);

    default void setElytraFlying(boolean flying) {
    }

    void setTamed(boolean tamed);

    void setSitting(boolean sitting);

    void setAggressive(boolean aggressive);

    void setArmorStandFlags(boolean small, boolean arms, boolean noBasePlate, boolean marker);

    void setArmorStandHeadRotation(float x, float y, float z);

    void setArmorStandBodyRotation(float x, float y, float z);

    void setArmorStandLeftArmRotation(float x, float y, float z);

    void setArmorStandRightArmRotation(float x, float y, float z);

    void setArmorStandLeftLegRotation(float x, float y, float z);

    void setArmorStandRightLegRotation(float x, float y, float z);

    void setPlayerSkinParts(byte mask);

    void setDisplayScale(float x, float y, float z);

    void setDisplayTranslation(float x, float y, float z);

    default void setDisplayLeftRotation(float x, float y, float z, float w) {
    }

    default void setDisplayLeftRotationEulerDeg(float pitch, float yaw, float roll) {
        float[] q = com.aether.common.math.QuaternionMath.fromEulerDeg(pitch, yaw, roll);
        setDisplayLeftRotation(q[0], q[1], q[2], q[3]);
    }

    default void setDisplayRightRotation(float x, float y, float z, float w) {
    }

    default void setDisplayInterpolation(int delayTicks, int transformDurationTicks, int posRotDurationTicks) {
    }

    default void setDisplayBillboard(byte ordinal) {
    }

    default void setDisplayBrightness(int packedBrightness) {
    }

    default void setDisplayShadow(float radius, float strength) {
    }

    default void setDisplayViewRange(float range) {
    }

    default void setDisplayItem(ItemStack packetItem, byte transformOrdinal) {
    }

    default void setDisplayBlockState(int globalBlockStateId) {
    }

    void setTextDisplayText(Component text);

    void setTextDisplayStyle(int lineWidth, int backgroundColor, byte opacity, boolean shadow, boolean seeThrough);

    void setInteractionSize(float width, float height, boolean responsive);

    void setSlimeSize(int size);

    void setArmadilloState(String stateName);

    void setCustomRaw(int index, com.github.retrooper.packetevents.protocol.entity.data.EntityDataType<?> type, Object value);
}
