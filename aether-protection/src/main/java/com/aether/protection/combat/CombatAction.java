package com.aether.protection.combat;

/**
 * Entity-combat and temporary-world-effect protection action evaluated by {@link CombatProtectionProbe}.
 */
public enum CombatAction {
    /** Player-versus-player direct or skill damage. */
    PVP,
    /** Damaging hostile monster entities. */
    DAMAGE_HOSTILE,
    /** Damaging passive, tameable, or neutral creatures / villagers. */
    DAMAGE_PASSIVE,
    /** Applying velocity knockback or pull to another entity. */
    KNOCKBACK,
    /** Placing a reversible temporary world block (e.g. ice/snow). */
    TEMP_BLOCK
}
