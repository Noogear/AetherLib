package com.aether.hologram;

/**
 * Controls which online players are eligible to receive packets for an {@link AetherHologram}.
 */
public enum RenderMode {
    /** Visible to players in the same world within {@code viewDistance} who satisfy {@code viewCondition}. */
    NEARBY,
    /** Visible only to players explicitly added via {@link AetherHologram#addExplicitViewer(java.util.UUID)}. */
    VIEWER_LIST,
    /** Visible to all online players in the same world who satisfy {@code viewCondition}. */
    ALL,
    /** Hidden from all viewers without unregistering. */
    NONE
}
