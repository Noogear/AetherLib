package com.aether.packet.advancement;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Client-reported advancement screen tab event decoded from {@code ServerboundSeenAdvancementsPacket}.
 */
public record AdvancementTabEvent(
        UUID playerId,
        Action action,
        @Nullable String tabId
) {
    public enum Action {
        OPENED_TAB,
        CLOSED_SCREEN
    }
}
