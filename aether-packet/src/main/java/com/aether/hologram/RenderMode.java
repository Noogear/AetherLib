package com.aether.hologram;

/**
 * Controls which online players are eligible to receive packets for an {@link AetherHologram}.
 */
public enum RenderMode {
    /** Visible to players in the same world within {@code viewDistance}. */
    NEARBY,
    /** Visible only to players explicitly added via {@link AetherHologram#addExplicitViewer(java.util.UUID)}. */
    VIEWER_LIST,
    /** Visible to players with the hologram chunk. */
    ALL,
    /** Hidden from all viewers without unregistering. */
    NONE
}
