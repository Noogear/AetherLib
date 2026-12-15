package com.aether.runtime.sandbox;

import org.bukkit.entity.Player;

/**
 * Optional shared capability bridge for sending single-viewer private block highlights.
 */
public interface BlockHighlightBridge {
    void highlightBlock(Player viewer, int blockX, int blockY, int blockZ, long durationTicks);
}
