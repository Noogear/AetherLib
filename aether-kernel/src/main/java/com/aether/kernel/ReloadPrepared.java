package com.aether.kernel;

/**
 * Second-phase atomic commit handle produced during Stage 1 ({@link Reloadable#prepareReload()})
 * of {@link ReloadCoordinator}. Implementations should perform fast, non-failing reference swaps.
 */
@FunctionalInterface
public interface ReloadPrepared {
    ReloadPrepared NOOP = () -> {};

    /** Atomically swaps prepared state into live memory after all modules pass validation. */
    void commit();

    /** Optional post-commit hook (e.g., cache invalidation, hook refresh, UI/hologram sync). */
    default void afterCommit() {}

    static ReloadPrepared of(Runnable commit, Runnable afterCommit) {
        return new ReloadPrepared() {
            @Override public void commit() { commit.run(); }
            @Override public void afterCommit() { afterCommit.run(); }
        };
    }
}
