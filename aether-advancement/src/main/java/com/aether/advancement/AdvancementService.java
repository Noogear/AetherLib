package com.aether.advancement;

import com.aether.advancement.config.AdvancementPack;
import com.aether.advancement.config.AdvancementValidator.Catalog;
import com.aether.advancement.config.AdvancementValidator.ValidationOutcome;
import com.aether.advancement.config.DeclarativeAdvancementLoader.Settings;
import com.aether.advancement.delivery.DeliveryRouter;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.model.ResetOptions;
import com.aether.advancement.objective.NearbyScanHook;
import com.aether.advancement.objective.ObjectiveRegistry;
import com.aether.advancement.runtime.OwnerIndexSnapshot;
import com.aether.advancement.scope.TeamPolicyRegistry;
import com.aether.advancement.storage.AdvancementStorage;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.advancement.storage.AdvancementStorage.TeamEntry;
import com.aether.config.paper.MessageBundle;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderModuleBuilder;
import com.aether.trigger.TriggerService;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface AdvancementService {
    record ClaimOutcome(int claimed, int overflow) {}

    record NodeView(AdvancementNodeDef node, @Nullable Owner owner, @Nullable Progress progress,
                    boolean playerClaim, boolean teamClaim, boolean claimed) {
        public NodeView(AdvancementNodeDef node, @Nullable Owner owner, @Nullable Progress progress,
                        boolean playerClaim, boolean teamClaim) {
            this(node, owner, progress, playerClaim, teamClaim, false);
        }

        public boolean done() { return progress != null && progress.done(); }
        public boolean pending() { return playerClaim || teamClaim; }

        public double target() {
            return node.totalTarget();
        }

        public double current() {
            if (progress == null) return 0;
            double sum = 0;
            var objectives = node.objectives();
            for (int index = 0; index < objectives.size(); index++) {
                sum += Math.min(progress.current(index), objectives.get(index).target());
            }
            return sum;
        }
    }

    static @Nullable AdvancementService find(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).findEngine(AdvancementService.class);
    }

    TriggerService triggers();
    MessageBundle messages();
    Catalog catalog();
    Settings settings();
    AdvancementStorage storage();
    DeliveryRouter delivery();
    TeamPolicyRegistry teamPolicies();
    ObjectiveRegistry objectives();

    AutoCloseable registerPack(Plugin owner, String sourceId, AdvancementPack pack);
    AutoCloseable registerPack(Plugin owner, String sourceId, AdvancementPack pack, Settings settings);
    AutoCloseable registerPack(Plugin owner, AdvancementPack pack, Settings settings);
    ValidationOutcome validatePacks(Map<Object, AdvancementPack> candidate);

    @Nullable NodeView view(UUID playerId, String nodeId);
    NodeView view(UUID playerId, AdvancementNodeDef node);
    List<NodeView> nodes(UUID playerId);
    boolean done(UUID playerId, String nodeId);
    @Nullable Owner owner(AdvancementNodeDef node, UUID playerId);

    boolean setPinnedRef(Player player, @Nullable String opaqueRef);
    @Nullable String pinnedRef(UUID playerId);
    boolean setToastMuted(Player player, boolean muted);
    boolean isToastMuted(UUID playerId);

    void setEnabledOverride(String id, @Nullable Boolean enabled);
    boolean isEnabled(AdvancementNodeDef node);
    boolean isTabEnabled(AdvancementTabDef tab);

    Optional<FirstClearRecord> firstClear(String nodeId);
    CompletableFuture<Boolean> clearFirstClear(String nodeId);

    ClaimOutcome claimNode(Player player, String nodeId);
    ClaimOutcome claimAll(Player player);

    boolean interact(Player player, String nodeId, int objectiveIndex);
    boolean interactAllAtomic(Player player, String nodeId);

    boolean setProgress(UUID playerId, String nodeId, @Nullable Integer objectiveIndex, double amount, boolean relative);
    boolean grant(UUID playerId, String nodeId);
    boolean revoke(UUID playerId, String nodeId);

    CompletableFuture<Void> resetScope(ScopeType scope, Object scopeKey, ResetOptions options);
    CompletableFuture<Void> resetClaims(String claimScope, Object claimerKey, @Nullable String nodeId);

    List<Profile> top();
    int rank(UUID playerId);
    List<TeamEntry> teamTop(ScopeType scopeType);
    int teamRank(ScopeType scopeType, Object scopeKey);
    OwnerIndexSnapshot snapshot(UUID playerId);

    AutoCloseable bindPlaceholders(Plugin owner, CompiledExpansion expansion, String prefix, boolean includeGlobal);

    default AutoCloseable bindPlaceholders(Plugin owner, CompiledExpansion expansion, String prefix) {
        return bindPlaceholders(owner, expansion, prefix, false);
    }

    CompiledExpansion.Module bindPlaceholders(String ownerId, PlaceholderModuleBuilder builder);

    void setNearbyScanHook(@Nullable NearbyScanHook hook);
    void scan(Player player);
    void refresh(Player player, boolean toast);
}
