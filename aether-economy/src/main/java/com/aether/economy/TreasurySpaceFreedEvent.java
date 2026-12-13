package com.aether.economy;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Domain-neutral event fired when a shared treasury (e.g., island bank) frees balance capacity.
 */
public class TreasurySpaceFreedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID treasuryId;

    public TreasurySpaceFreedEvent(UUID treasuryId) {
        super(true);
        this.treasuryId = treasuryId;
    }

    public UUID treasuryId() { return treasuryId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
