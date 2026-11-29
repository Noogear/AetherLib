package com.aether.protection;

/**
 * Which synthetic event a container access check is derived from.
 */
public enum ProbeMode {

    /** Probe with {@code BlockBreakEvent}. Matches "can this player modify this position". */
    BREAK,

    /** Probe with {@code PlayerInteractEvent}. Semantically closest to opening a container. */
    INTERACT,

    /** Probe with both events and merge the results using {@link ProbePolicy}. */
    BOTH
}
