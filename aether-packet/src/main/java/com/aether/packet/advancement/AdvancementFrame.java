package com.aether.packet.advancement;

import com.github.retrooper.packetevents.protocol.advancements.AdvancementType;

/**
 * Visual frame shape rendered by the vanilla Minecraft advancement screen and toast popup.
 */
public enum AdvancementFrame {
    /** Standard square frame. */
    TASK(AdvancementType.TASK),
    /** Rounded goal frame. */
    GOAL(AdvancementType.GOAL),
    /** Ornate jagged challenge frame. */
    CHALLENGE(AdvancementType.CHALLENGE);

    private final AdvancementType packetType;

    AdvancementFrame(AdvancementType packetType) {
        this.packetType = packetType;
    }

    public AdvancementType toPacketType() {
        return packetType;
    }

    public static AdvancementFrame parseOrDefault(String raw, AdvancementFrame fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "TASK" -> TASK;
            case "GOAL" -> GOAL;
            case "CHALLENGE" -> CHALLENGE;
            default -> fallback;
        };
    }
}
