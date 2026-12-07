package com.aether.world.dispatch;

import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

public final class RegionChunkDispatcher {
    private final @Nullable AetherScheduler scheduler;

    public RegionChunkDispatcher(@Nullable AetherScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public CompletableFuture<Void> dispatch(World world, Collection<Long> keys, int rate, int budgetMillis,
                                             boolean onlyLoaded, boolean generate,
                                             Function<Chunk, CompletableFuture<Void>> operation) {
        var result = new CompletableFuture<Void>();
        batch(world, new ArrayDeque<>(keys), Math.max(1, rate), budgetMillis, onlyLoaded, generate, operation, result);
        return result;
    }

    private void batch(World world, Deque<Long> queue, int rate, int budgetMillis, boolean onlyLoaded,
                       boolean generate, Function<Chunk, CompletableFuture<Void>> operation,
                       CompletableFuture<Void> result) {
        long started = System.nanoTime();
        List<CompletableFuture<Void>> work = new ArrayList<>(Math.min(rate, queue.size()));
        try {
            while (!queue.isEmpty() && work.size() < rate) {
                long key = queue.removeFirst();
                int x = BlockPos.unpackChunkX(key);
                int z = BlockPos.unpackChunkZ(key);
                if (onlyLoaded) {
                    work.add(onRegion(world, x, z, () -> world.isChunkLoaded(x, z)
                            ? operation.apply(world.getChunkAt(x, z)) : CompletableFuture.completedFuture(null)));
                } else {
                    work.add(world.getChunkAtAsync(x, z, generate).thenCompose(chunk -> chunk == null
                            ? CompletableFuture.completedFuture(null)
                            : onRegion(world, x, z, () -> operation.apply(chunk))));
                }
                if (budgetMillis > 0 && System.nanoTime() - started >= budgetMillis * 1_000_000L) {
                    break;
                }
            }
        } catch (Throwable error) {
            work.add(CompletableFuture.failedFuture(error));
        }
        CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).whenComplete((ignored, error) -> {
            try {
                if (error != null) {
                    result.completeExceptionally(error);
                } else if (queue.isEmpty()) {
                    result.complete(null);
                } else if (scheduler != null) {
                    scheduler.runGlobalLater(() -> batch(world, queue, rate, budgetMillis, onlyLoaded, generate,
                            operation, result), 1L);
                } else {
                    CompletableFuture.runAsync(() -> batch(world, queue, rate, budgetMillis, onlyLoaded, generate,
                            operation, result));
                }
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
    }

    private CompletableFuture<Void> onRegion(World world, int x, int z,
                                             java.util.function.Supplier<CompletableFuture<Void>> operation) {
        if (scheduler == null) {
            return operation.get();
        }
        CompletableFuture<Void> applied = new CompletableFuture<>();
        scheduler.runHereOrAtChunk(world, x, z, () -> {
            try {
                operation.get().whenComplete((ignored, error) -> {
                    if (error == null) {
                        applied.complete(null);
                    } else {
                        applied.completeExceptionally(error);
                    }
                });
            } catch (Throwable error) {
                applied.completeExceptionally(error);
            }
        });
        return applied;
    }
}
