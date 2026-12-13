package com.aether.protection;

/**
 * Machine-readable denial reason carried by a denied {@link Verdict}.
 */
public enum VerdictReason {
    NULL_ARGUMENT,
    NULL_ACTION,
    WORLD_NULL,
    CHUNK_NOT_LOADED,
    FOREIGN_REGION,
    TARGET_INVULNERABLE,
    TARGET_GAMEMODE,
    WORLD_PVP_DISABLED,
    ALLY_FRIENDLY_FIRE,
    ALLY_PROTECTED,
    PROVIDER_DENIED,
    PROVIDER_OFFLINE_DENIED,
    EVENT_CANCELLED,
    INTERACT_BLOCK_DENIED
}
