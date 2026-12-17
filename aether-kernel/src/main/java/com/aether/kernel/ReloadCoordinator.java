package com.aether.kernel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Re-entrancy-guarded, two-phase atomic hot-reload coordinator shared by every {@link AetherPlugin}.
 * <p>
 * Stage 1 invokes {@link Reloadable#prepareReload()} for every registered participant in module
 * topological order. If ANY participant throws, zero commits run and live state stays untouched.
 * Only when every participant succeeds does Stage 2 invoke {@link ReloadPrepared#commit()} followed
 * by Stage 3 {@link ReloadPrepared#afterCommit()}.
 */
public final class ReloadCoordinator {

    private record Entry(String moduleId, Reloadable reloadable) {}

    private final List<Entry> entries = new CopyOnWriteArrayList<>();
    private final AtomicBoolean reloading = new AtomicBoolean();
    private final AtomicLong reloadCount = new AtomicLong();
    private final AtomicReference<ReloadReport> lastReport = new AtomicReference<>();

    public AutoCloseable register(String moduleId, Reloadable reloadable) {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(reloadable, "reloadable");
        Entry entry = new Entry(moduleId, reloadable);
        entries.add(entry);
        return () -> entries.remove(entry);
    }

    public boolean isReloading() {
        return reloading.get();
    }

    public long reloadCount() {
        return reloadCount.get();
    }

    public ReloadReport lastReport() {
        return lastReport.get();
    }

    public ReloadReport reloadSync() {
        if (!reloading.compareAndSet(false, true)) {
            return new ReloadReport.AlreadyRunning();
        }
        long startNanos = System.nanoTime();
        try {
            List<Entry> snapshot = List.copyOf(entries);
            List<ReloadPrepared> prepared = new ArrayList<>(snapshot.size());
            List<String> names = new ArrayList<>(snapshot.size());

            // Stage 1: Prepare & validate all participants (zero live state mutation)
            for (Entry entry : snapshot) {
                try {
                    ReloadPrepared prep = entry.reloadable().prepareReload();
                    prepared.add(prep != null ? prep : ReloadPrepared.NOOP);
                    names.add(entry.moduleId());
                } catch (Throwable ex) {
                    long elapsed = (System.nanoTime() - startNanos) / 1_000_000L;
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    ReloadReport report = new ReloadReport.Failure(entry.moduleId(), msg, ex, elapsed);
                    lastReport.set(report);
                    return report;
                }
            }

            // Stage 2: Atomic reference swaps with reverse rollback on failure
            for (int i = 0; i < prepared.size(); i++) {
                try {
                    prepared.get(i).commit();
                } catch (Throwable ex) {
                    for (int r = i - 1; r >= 0; r--) {
                        try {
                            prepared.get(r).rollback();
                        } catch (Throwable ignored) {
                        }
                    }
                    long elapsed = (System.nanoTime() - startNanos) / 1_000_000L;
                    String msg = "Commit failed: " + (ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                    ReloadReport report = new ReloadReport.Failure(names.get(i), msg, ex, elapsed);
                    lastReport.set(report);
                    return report;
                }
            }

            // Stage 3: Post-commit notifications & cache refreshes
            for (ReloadPrepared prep : prepared) {
                try {
                    prep.afterCommit();
                } catch (Throwable ignored) {
                }
            }

            reloadCount.incrementAndGet();
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000L;
            ReloadReport report = new ReloadReport.Success(elapsed, names);
            lastReport.set(report);
            return report;
        } finally {
            reloading.set(false);
        }
    }

    public CompletableFuture<ReloadReport> reloadAsync(Executor ioExecutor) {
        Objects.requireNonNull(ioExecutor, "ioExecutor");
        return CompletableFuture.supplyAsync(this::reloadSync, ioExecutor);
    }

    public void clear() {
        entries.clear();
    }
}
