package com.aether.packet;

public record DisplayTransformSpec(
        float scaleX, float scaleY, float scaleZ,
        float translationX, float translationY, float translationZ,
        float pitchDeg, float yawDeg, float rollDeg,
        byte billboardOrdinal, byte itemTransformOrdinal,
        int interpolationTicks, float viewRange, boolean fullBright
) {
    public void applyTo(MetadataContainer writer, double scaleMultiplier) {
        float scale = (float) scaleMultiplier;
        writer.setDisplayScale(scaleX * scale, scaleY * scale, scaleZ * scale);
        writer.setDisplayTranslation(translationX, translationY, translationZ);
        writer.setDisplayLeftRotationEulerDeg(pitchDeg, yawDeg, rollDeg);
        writer.setDisplayBillboard(billboardOrdinal);
        writer.setDisplayInterpolation(0, interpolationTicks, 0);
        writer.setDisplayViewRange(viewRange);
        writer.setDisplayBrightness(fullBright ? MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE : -1);
    }
}
