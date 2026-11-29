package com.aether.protection;

/**
 * Semantic protection action evaluated by {@link ProtectionService} and {@link ProtectionProvider}.
 */
public enum ProtectionAction {

    /** Placing a block or entity/carrier at a target location. */
    PLACE,

    /** Breaking or modifying an existing block. */
    BREAK,

    /** Opening or accessing a container block (chest, barrel, hopper, custom carrier, etc.). */
    OPEN_CONTAINER,

    /** Interacting with a block or interactive object at a target location. */
    INTERACT
}
