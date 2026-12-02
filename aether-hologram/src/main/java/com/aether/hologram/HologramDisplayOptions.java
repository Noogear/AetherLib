package com.aether.hologram;

/**
 * Immutable display styling and client-side interpolation parameters for MC 1.21.4+ Display holograms.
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
        int teleportDuration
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
            0
    );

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
        return new HologramDisplayOptions(
                billboard, uniform, uniform, uniform, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration
        );
    }

    public HologramDisplayOptions withBillboard(byte newBillboard) {
        return new HologramDisplayOptions(
                newBillboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration
        );
    }

    public HologramDisplayOptions withBackground(int argb) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, argb,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, interpolationDuration, teleportDuration
        );
    }

    public HologramDisplayOptions withInterpolation(int interpolationTicks, int teleportTicks) {
        return new HologramDisplayOptions(
                billboard, scaleX, scaleY, scaleZ, lineWidth, backgroundColor,
                textOpacity, shadow, seeThrough, defaultBackground, alignment,
                viewRange, brightness, Math.max(0, interpolationTicks), Math.max(0, teleportTicks)
        );
    }
}
