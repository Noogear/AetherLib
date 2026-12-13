package com.aether.math.spatial;

/** Immutable zero-overhead 3D vector shared across Aether entity, pet, minion, and skill engines. */
public record Vec3(double x, double y, double z) {
    public static final Vec3 ZERO = new Vec3(0.0, 0.0, 0.0);

    public Vec3 add(double dx, double dy, double dz) { return new Vec3(x + dx, y + dy, z + dz); }
    public Vec3 add(Vec3 other) { return new Vec3(x + other.x, y + other.y, z + other.z); }
    public Vec3 subtract(Vec3 other) { return new Vec3(x - other.x, y - other.y, z - other.z); }
    public Vec3 scale(double factor) { return new Vec3(x * factor, y * factor, z * factor); }
    public double lengthSquared() { return x * x + y * y + z * z; }
    public double length() { return Math.sqrt(lengthSquared()); }
    public double distanceSquared(Vec3 other) {
        double dx = x - other.x, dy = y - other.y, dz = z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }
    public Vec3 lerp(Vec3 target, double alpha) {
        return new Vec3(x + (target.x - x) * alpha, y + (target.y - y) * alpha, z + (target.z - z) * alpha);
    }
}
