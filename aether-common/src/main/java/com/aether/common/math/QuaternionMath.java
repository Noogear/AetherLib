package com.aether.common.math;

public final class QuaternionMath {
    private QuaternionMath() {
    }

    public static float[] fromEulerDeg(float pitch, float yaw, float roll) {
        float[] result = new float[4];
        fromEulerDeg(pitch, yaw, roll, result);
        return result;
    }

    public static void fromEulerDeg(float pitch, float yaw, float roll, float[] result) {
        double rx = Math.toRadians(pitch) * 0.5;
        double ry = Math.toRadians(yaw) * 0.5;
        double rz = Math.toRadians(roll) * 0.5;
        double cx = Math.cos(rx), sx = Math.sin(rx);
        double cy = Math.cos(ry), sy = Math.sin(ry);
        double cz = Math.cos(rz), sz = Math.sin(rz);
        result[0] = (float) (cy * sx * cz + sy * cx * sz);
        result[1] = (float) (sy * cx * cz - cy * sx * sz);
        result[2] = (float) (cy * cx * sz - sy * sx * cz);
        result[3] = (float) (cy * cx * cz + sy * sx * sz);
    }
}
