package com.aether.math.spatial;

/** Immutable yaw/pitch orientation in degrees. */
public record Rotation(float yaw, float pitch) {
    public static final Rotation ZERO = new Rotation(0.0f, 0.0f);

    public static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360.0f;
        if (wrapped >= 180.0f) wrapped -= 360.0f;
        if (wrapped < -180.0f) wrapped += 360.0f;
        return wrapped;
    }

    public static float normalizeAngle(float angle) {
        return wrapDegrees(angle);
    }

    public static float angleDifference(float from, float to) {
        return wrapDegrees(to - from);
    }

    public Rotation lerp(Rotation target, float alpha) {
        float dy = wrapDegrees(target.yaw - yaw);
        float dp = target.pitch - pitch;
        return new Rotation(wrapDegrees(yaw + dy * alpha), pitch + dp * alpha);
    }
}
