package com.aether.world;

/**
 * Options controlling cuboid schematic capture.
 */
public record SchematicCaptureOptions(
        int offsetX,
        int offsetY,
        int offsetZ,
        boolean saveAir,
        boolean captureBlockEntities,
        boolean captureEntities,
        boolean captureBiomes,
        float yaw,
        float pitch
) {
    public static final SchematicCaptureOptions DEFAULT = new SchematicCaptureOptions(
            0, 0, 0, false, true, true, true, 0.0f, 0.0f
    );
}
