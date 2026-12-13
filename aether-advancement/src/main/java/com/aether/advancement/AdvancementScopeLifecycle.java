package com.aether.advancement;

import com.aether.advancement.event.AdvancementResetEvent;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.MemberLeavePolicy;
import com.aether.advancement.model.ResetOptions;
import com.aether.advancement.model.TeamDisbandPolicy;
import com.aether.advancement.storage.AdvancementStorage;
import com.aether.advancement.storage.AdvancementStorage.Claim;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.runtime.PaperRuntime;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Handles scope resets, claim resets, and team/island membership lifecycle policies
 * extracted from {@link AdvancementEngine}.
 */
final class AdvancementScopeLifecycle {

    private final AdvancementEngine engine;
    private final Plugin host;
    private final AdvancementStorage storage;
    private final ScopeRegistry scopes;
    private final AetherScheduler scheduler;

    AdvancementScopeLifecycle(
            AdvancementEngine engine,
            Plugin host,
            AdvancementStorage storage,
            ScopeRegistry scopes,
            AetherScheduler scheduler
    ) {
        this.engine = engine;
        this.host = host;
        this.storage = storage;
        this.scopes = scopes;
        this.scheduler = scheduler;
    }

    CompletableFuture<Void> resetScope(ScopeType scope, Object scopeKey, ResetOptions options) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeKey, "scopeKey");
        Objects.requireNonNull(options, "options");
        Object normalized = ScopedStateStore.normalizeScopeKey(scope, scopeKey);
        var owner = new Owner(scope, normalized);
        var future = new CompletableFuture<Void>();
        engine.runAsyncOrInline(() -> {
            try {
                synchronized (engine.lock(owner)) {
                    storage.reset(owner, options);
                }
                PaperRuntime.callEvent(new AdvancementResetEvent(scope, normalized, options,
                        PaperRuntime.isCurrentThreadAsync()));
                refreshScopeMembers(scope, normalized);
                future.complete(null);
            } catch (SQLException | RuntimeException error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    CompletableFuture<Void> resetClaims(String claimScope, Object claimerKey, @Nullable String nodeId) {
        Objects.requireNonNull(claimScope, "claimScope");
        Objects.requireNonNull(claimerKey, "claimerKey");
        Object normalized = Claim.normalizeClaimerKey(claimScope, claimerKey);
        var future = new CompletableFuture<Void>();
        engine.runAsyncOrInline(() -> {
            try {
                storage.clearClaims(claimScope, normalized, nodeId);
                if (Bukkit.getServer() != null) {
                    if ("PLAYER".equals(claimScope) || "MILESTONE".equals(claimScope)) {
                        if (normalized instanceof UUID uuid) {
                            Player online = Bukkit.getPlayer(uuid);
                            if (online != null) engine.requestRefresh(online, false, false);
                        }
                    } else if ("ISLAND".equals(claimScope)) {
                        refreshScopeMembers(ScopeType.ISLAND, normalized);
                    } else if ("TEAM".equals(claimScope)) {
                        refreshScopeMembers(ScopeType.TEAM, normalized);
                    }
                }
                future.complete(null);
            } catch (SQLException | RuntimeException error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    void onScopeEvent(ScopeRegistry.ScopeEvent event) {
        if (engine.isClosed()) return;
        switch (event.change()) {
            case JOINED -> {
                if (event.playerId() != null) memberChanged(event.playerId());
            }
            case LEFT -> {
                UUID leavingPlayer = event.playerId();
                var affectedNodes = new ArrayList<AdvancementNodeDef>();
                for (var node : engine.catalog().nodes().values()) {
                    if (node.scope() == event.scope() && node.leavePolicy() != MemberLeavePolicy.KEEP) {
                        affectedNodes.add(node);
                    }
                }
                if (!affectedNodes.isEmpty()) {
                    var owner = new Owner(event.scope(), event.scopeKey());
                    engine.runAsyncOrInline(() -> {
                        try {
                            for (var node : affectedNodes) {
                                boolean shouldReset = switch (node.leavePolicy()) {
                                    case KEEP -> false;
                                    case RESET_ALWAYS -> true;
                                    case RESET_IF_INCOMPLETE -> {
                                        var prog = storage.progress(owner, node.id());
                                        yield prog != null && !prog.done();
                                    }
                                };
                                if (shouldReset) {
                                    synchronized (engine.lock(owner)) {
                                        storage.reset(owner, ResetOptions.node(node.id(), false));
                                    }
                                    PaperRuntime.callEvent(new AdvancementResetEvent(
                                            owner.type(), owner.scopeKey(), ResetOptions.node(node.id(), false),
                                            PaperRuntime.isCurrentThreadAsync()));
                                }
                            }
                            refreshScopeMembers(event.scope(), event.scopeKey());
                        } catch (SQLException | RuntimeException error) {
                            host.getSLF4JLogger().warn("Failed to apply leave policy for {}", event, error);
                        }
                    });
                }
                if (leavingPlayer != null) memberChanged(leavingPlayer);
            }
            case RESET, DELETED -> {
                var nodesToReset = new ArrayList<AdvancementNodeDef>();
                boolean hasKeepNode = false;
                for (var node : engine.catalog().nodes().values()) {
                    if (node.scope() != event.scope()) continue;
                    if (node.disbandPolicy() == TeamDisbandPolicy.KEEP) {
                        hasKeepNode = true;
                    } else {
                        nodesToReset.add(node);
                    }
                }
                if (!hasKeepNode) {
                    resetScope(event.scope(), event.scopeKey(), ResetOptions.all());
                } else {
                    var owner = new Owner(event.scope(), event.scopeKey());
                    engine.runAsyncOrInline(() -> {
                        try {
                            for (var node : nodesToReset) {
                                var opts = ResetOptions.node(node.id(), false);
                                synchronized (engine.lock(owner)) {
                                    storage.reset(owner, opts);
                                }
                                PaperRuntime.callEvent(new AdvancementResetEvent(
                                        owner.type(), owner.scopeKey(), opts, PaperRuntime.isCurrentThreadAsync()));
                            }
                            refreshScopeMembers(event.scope(), event.scopeKey());
                        } catch (SQLException | RuntimeException error) {
                            host.getSLF4JLogger().warn("Failed to apply disband policy for {}", event, error);
                        }
                    });
                }
            }
        }
    }

    void refreshScopeMembers(ScopeType scope, Object scopeKey) {
        if (Bukkit.getServer() == null) return;
        for (UUID memberId : scopes.onlineMembers(scope, scopeKey)) {
            engine.clearPlayerInterest(memberId);
            memberChanged(memberId);
        }
    }

    void memberChanged(UUID playerId) {
        engine.clearPlayerInterest(playerId);
        if (Bukkit.getServer() == null) return;
        var online = Bukkit.getPlayer(playerId);
        if (online != null) {
            scheduler.runForEntity(online, () -> {
                if (engine.isClosed() || !online.isOnline()) return;
                engine.scan(online);
                engine.refresh(online, false, false);
                engine.autoClaim(online, false, false, false);
            }, null);
        }
    }
}
