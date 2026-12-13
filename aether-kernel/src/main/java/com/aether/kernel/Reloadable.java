package com.aether.kernel;

/**
 * Participant in {@link ReloadCoordinator}'s two-phase atomic hot reload.
 */
@FunctionalInterface
public interface Reloadable {
    /**
     * Stage 1: Parse and validate updated configuration/content off-thread with ZERO mutation of
     * live runtime state. Returning normally approves commit; throwing aborts the entire reload.
     */
    ReloadPrepared prepareReload() throws Exception;
}
