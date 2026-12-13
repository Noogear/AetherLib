package com.aether.math.spatial;

/** Immutable 3D position + orientation pair. */
public record Transform(Vec3 position, Rotation rotation) {
    public static final Transform IDENTITY = new Transform(Vec3.ZERO, Rotation.ZERO);

    public Transform lerp(Transform target, double posAlpha, float rotAlpha) {
        return new Transform(position.lerp(target.position, posAlpha), rotation.lerp(target.rotation, rotAlpha));
    }
}
