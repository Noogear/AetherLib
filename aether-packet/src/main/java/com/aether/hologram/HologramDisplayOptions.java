package com.aether.hologram;

/**
 * Immutable display styling and client-side interpolation parameters for MC 26.3+ Display holograms.
 *
 * <p>Billboard ordinals: {@code 0 = FIXED, 1 = VERTICAL, 2 = HORIZONTAL, 3 = CENTER}.
 * Text alignment ordinals: {@code 0 = CENTER, 1 = LEFT, 2 = RIGHT}.
 */
public record HologramDisplayOptions(
        byte billboard,
        float scaleX,
        float scaleY,
        float scaleZ,
        int lineWidth,
        int backgroundColor,
        byte textOpacity,
        boolean shadow,
        boolean seeThrough,
        boolean defaultBackground,
        byte alignment,
        float viewRange,
        int brightness,
        int interpolationDuration,
        int teleportDuration,
        float yaw,
        float pitch,
        float translationX,
        float translationY,
        float translationZ,
        float leftRotX,
        float leftRotY,
        float leftRotZ,
        float leftRotW,
        float rightRotX,
        float rightRotY,
        float rightRotZ,
        float rightRotW
) {
    public static final int FULL_BRIGHT = (15 << 4) | (15 << 20);
    public static final int DEFAULT_BACKGROUND = 0x40000000;

    public static final HologramDisplayOptions DEFAULT = new HologramDisplayOptions(
            (byte) 3,
            1.0f, 1.0f, 1.0f,
            220,
            DEFAULT_BACKGROUND,
            (byte) -1,
            true,
            false,
            false,
            (byte) 0,
            1.0f,
            FULL_BRIGHT,
            0,
            0,
            0.0f,
            0.0f,
            0.0f, 0.0f, 0.0f,
            0.0f, 0.0f, 0.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 1.0f
    );

    public HologramDisplayOptions(
            byte billboard, float scaleX, float scaleY, float scaleZ,
            int lineWidth, int backgroundColor, byte textOpacity,
            boolean shadow, boolean seeThrough, boolean defaultBackground,
            byte alignment, float viewRange, int brightness,
            int interpolationDuration, int teleportDuration, float yaw, float pitch
    ) {
        this(billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor, textOpacity,
                shadow, seeThrough, defaultBackground, alignment, viewRange, brightness,
                interpolationDuration, teleportDuration, yaw, pitch,
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 0.0f, 1.0f);
    }

    public HologramDisplayOptions(
            byte billboard,
            float scaleX,
            float scaleY,
            float scaleZ,
            int lineWidth,
            int backgroundColor,
            byte textOpacity,
            boolean shadow,
            boolean seeThrough,
            boolean defaultBackground,
            byte alignment,
            float viewRange,
            int brightness,
            int interpolationDuration,
            int teleportDuration
    ) {
        this(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration,
                0.0f, 0.0f
        );
    }

    public boolean hasTranslation() {
        return translationX != 0.0f || translationY != 0.0f || translationZ != 0.0f;
    }

    public boolean hasLeftRotation() {
        return leftRotX != 0.0f || leftRotY != 0.0f || leftRotZ != 0.0f || leftRotW != 1.0f;
    }

    public boolean hasRightRotation() {
        return rightRotX != 0.0f || rightRotY != 0.0f || rightRotZ != 0.0f || rightRotW != 1.0f;
    }

    public byte textStyleFlags() {
        byte flags = 0;
        if (shadow) flags |= 0x01;
        if (seeThrough) flags |= 0x02;
        if (defaultBackground) flags |= 0x04;
        if (alignment == 1) flags |= 0x08;
        else if (alignment == 2) flags |= 0x10;
        return flags;
    }

    public HologramDisplayOptions withScale(float uniform) {
        return withScale(uniform, uniform, uniform);
    }

    public HologramDisplayOptions withScale(float sx, float sy, float sz) {
        return new HologramDisplayOptions(
                billboard, sx, sy, sz, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withBillboard(byte newBillboard) {
        return new HologramDisplayOptions(
                newBillboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withBackground(int argb) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, argb,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withBrightness(int newBrightness) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, newBrightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withInterpolation(int interpolationTicks, int teleportTicks) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, Math.max(0, interpolationTicks), Math.max(0, teleportTicks), yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withRotation(float newYaw, float newPitch) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, newYaw, newPitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withTranslation(float tx, float ty, float tz) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                tx, ty, tz,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withLeftRotation(float qx, float qy, float qz, float qw) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                qx, qy, qz, qw,
                rightRotX, rightRotY, rightRotZ, rightRotW
        );
    }

    public HologramDisplayOptions withRightRotation(float qx, float qy, float qz, float qw) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration, yaw, pitch,
                translationX, translationY, translationZ,
                leftRotX, leftRotY, leftRotZ, leftRotW,
                qx, qy, qz, qw
        );
    }

    public HologramDisplayOptions withYawSpinRadians(float radians) {
        float half = radians * 0.5f;
        return withLeftRotation(0.0f, (float) Math.sin(half), 0.0f, (float) Math.cos(half));
    }
}
