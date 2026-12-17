package com.aether.kernel;

/**
 * Second-phase atomic commit handle produced during Stage 1 ({@link Reloadable#prepareReload()})
 * of {@link ReloadCoordinator}. Supports optional {@link #rollback()} if a later participant fails
 * during Stage 2 commit.
 */
@FunctionalInterface
public interface ReloadPrepared {
    ReloadPrepared NOOP = () -> {};

    /** Atomically swaps prepared state into live memory after all participants pass Stage 1 validation. */
    void commit();

    /** Optional rollback invoked in reverse order if a subsequent participant fails during {@link #commit()}. */
    default void rollback() {}

    /** Optional post-commit hook (e.g., cache invalidation, hook refresh, UI/hologram sync). */
    default void afterCommit() {}

    static ReloadPrepared of(Runnable commit, Runnable afterCommit) {
        return of(commit, () -> {}, afterCommit);
    }

    static ReloadPrepared of(Runnable commit, Runnable rollback, Runnable afterCommit) {
        return new ReloadPrepared() {
            @Override public void commit() { commit.run(); }
            @Override public void rollback() { rollback.run(); }
            @Override public void afterCommit() { afterCommit.run(); }
        };
    }
}
