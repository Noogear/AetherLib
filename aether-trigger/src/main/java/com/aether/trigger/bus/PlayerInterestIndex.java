package com.aether.trigger.bus;

import java.util.UUID;

/**
 * Optional O(1) per-player subscription interest filter indexed by dense trigger slot
 * (obtained from {@link TriggerBus#slotOf(String)}).
 */
@FunctionalInterface
public interface PlayerInterestIndex {
    boolean isInterested(UUID playerId, int triggerSlot);
}
