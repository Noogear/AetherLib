package com.aether.protection;

/**
 * Origin of a {@link Verdict}, making both allows and denials diagnosable.
 */
public enum VerdictSource {

    /** Protection checks are disabled globally or for the target world. */
    DISABLED,

    /** Player holds the configured bypass permission. */
    BYPASS,

    /** Decision was made by an explicit {@link ProtectionProvider}. */
    PROVIDER,

    /** Decision was derived from one or more synthetic Bukkit event probes. */
    PROBE,

    /** Blocked by a safety guard (unloaded chunk or foreign Folia region). */
    GUARD,

    /** Caller passed a null player, block, or location. */
    INVALID_ARG
}
