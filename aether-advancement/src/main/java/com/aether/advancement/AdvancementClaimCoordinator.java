package com.aether.advancement;

import com.aether.action.EvalContext;
import com.aether.advancement.AdvancementService.ClaimOutcome;
import com.aether.advancement.AdvancementService.NodeView;
import com.aether.advancement.delivery.DeliveryResult;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.advancement.runtime.AdvancementSyncBridge;
import com.aether.advancement.storage.AdvancementStorage;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.RewardClaimService;
import com.aether.config.paper.MessageBundle;
import com.aether.trigger.action.TriggerActionLibrary;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/**
 * Coordinates node, tab completion, and point milestone reward claims
 * extracted from {@link AdvancementEngine}.
 */
final class AdvancementClaimCoordinator {

    private final AdvancementEngine engine;
    private final Plugin host;
    private final AdvancementStorage storage;
    private final RewardClaimService rewards;
    private final TriggerActionLibrary actionLibrary;
    private final @Nullable AdvancementSyncBridge bridge;
    private final @Nullable MessageBundle messages;

    AdvancementClaimCoordinator(
            AdvancementEngine engine,
            Plugin host,
            AdvancementStorage storage,
            RewardClaimService rewards,
            TriggerActionLibrary actionLibrary,
            @Nullable AdvancementSyncBridge bridge,
            @Nullable MessageBundle messages
    ) {
        this.engine = engine;
        this.host = host;
        this.storage = storage;
        this.rewards = rewards;
        this.actionLibrary = actionLibrary;
        this.bridge = bridge;
        this.messages = messages;
    }

    ClaimOutcome claimNode(Player player, String nodeId) {
        var catalog = engine.catalog();
        var node = catalog.nodes().get(nodeId);
        if (node == null) return new ClaimOutcome(0, 0);
        UUID id = player.getUniqueId();
        int[] totals = new int[2];
        claimView(player, engine.view(id, node), true, totals);

        var tab = catalog.tabs().get(node.tabId());
        if (tab != null && !tab.rewards().isEmpty() && engine.isTabEnabled(tab) && isTabCompleted(tab, id)) {
            claimTabReward(player, tab, true, totals);
        }
        int points = totalPoints(id);
        claimMilestones(player, points, true, totals);

        if (totals[0] > 0 || totals[1] > 0) engine.refreshSnapshot(player);
        return new ClaimOutcome(totals[0], totals[1]);
    }

    ClaimOutcome autoClaim(Player player, boolean manual, boolean notifyClaimed, boolean notifyOverflow) {
        var catalog = engine.catalog();
        UUID id = player.getUniqueId();
        int[] totals = new int[2];
        int points = 0;
        var completedTabs = new HashMap<String, Boolean>();
        for (var view : engine.nodes(id)) {
            var node = view.node();
            var tab = catalog.tabs().get(node.tabId());
            if (tab != null && !tab.rewards().isEmpty() && engine.isEnabled(node)) {
                completedTabs.merge(tab.id(), view.done(), (left, right) -> left && right);
            }
            if (view.done() && engine.isEnabled(node)) {
                points = Math.clamp((long) points + node.points(), 0, Integer.MAX_VALUE);
            }
            claimView(player, view, manual, totals);
        }
        for (var entry : completedTabs.entrySet()) {
            if (!entry.getValue()) continue;
            var tab = catalog.tabs().get(entry.getKey());
            if (tab == null || !engine.isTabEnabled(tab)) continue;
            claimTabReward(player, tab, manual, totals);
        }
        claimMilestones(player, points, manual, totals);
        if (totals[0] > 0 || totals[1] > 0) engine.refreshSnapshot(player);
        if (notifyClaimed && totals[0] > 0 && messages != null) {
            messages.sendArgs(player, "advancement.claimed", "count", totals[0]);
        }
        if (notifyOverflow && totals[1] > 0 && messages != null) {
            messages.sendArgs(player, "advancement.overflow", "count", totals[1]);
        }
        return new ClaimOutcome(totals[0], totals[1]);
    }

    private int totalPoints(UUID playerId) {
        int points = 0;
        for (var node : engine.catalog().nodes().values()) {
            if (!engine.isEnabled(node)) continue;
            var progress = storage.progress(engine.owner(node, playerId), node.id());
            if (progress != null && progress.done()) {
                points = Math.clamp((long) points + node.points(), 0, Integer.MAX_VALUE);
            }
        }
        return points;
    }

    private boolean isTabCompleted(AdvancementTabDef tab, UUID playerId) {
        var tabNodes = engine.catalog().tabNodes().getOrDefault(tab.id(), List.of());
        boolean anyEnabled = false;
        for (var n : tabNodes) {
            if (!engine.isEnabled(n)) continue;
            anyEnabled = true;
            if (!engine.done(playerId, n.id())) return false;
        }
        return anyEnabled;
    }

    private void claimTabReward(Player player, AdvancementTabDef tab, boolean manual, int[] totals) {
        var context = actionLibrary.enrich(EvalContext.of(host, player));
        if ((!tab.permission().isBlank() && !player.hasPermission(tab.permission()))
                || !tab.requirements().test(context)) {
            return;
        }
        UUID id = player.getUniqueId();
        Owner tabOwner = engine.tabOwner(tab, id);
        Component title = bridge != null ? bridge.render(player, tab.title()) : Component.text(tab.title());
        var settings = engine.currentSettings();
        var result = rewards.claimTab(player, tab, tabOwner, title, settings.claimMode(), settings.overflowChannel(),
                manual, () -> engine.catalog().tabs().get(tab.id()) == tab && engine.isTabEnabled(tab) && isTabCompleted(tab, id));
        recordClaimResult(result, manual, settings.claimMode(), totals);
    }

    private void claimMilestones(Player player, int attained, boolean manual, int[] totals) {
        for (PointMilestoneDef milestone : engine.catalog().milestones()) {
            if (milestone.points() > attained) break;
            Component title = bridge != null ? bridge.render(player, milestone.title()) : Component.text(milestone.title());
            var result = rewards.milestone(player, milestone.claimKey(), title,
                    milestone.claimMode(), milestone.overflowChannel(), milestone.rewards(), manual,
                    () -> attained >= milestone.points());
            recordClaimResult(result, manual, milestone.claimMode(), totals);
        }
    }

    private void claimView(Player player, NodeView view, boolean manual, int[] totals) {
        var node = view.node();
        if (view.owner() == null) return;
        Component title = bridge != null
                ? bridge.render(player, node.title(), node.templateVars())
                : Component.text(node.title());
        if (view.playerClaim()) {
            recordClaimResult(rewards.claim(player, node, view.owner(), title, false, manual), manual, node.claimMode(), totals);
        }
        if (view.teamClaim()) {
            recordClaimResult(rewards.claim(player, node, view.owner(), title, true, manual), manual, node.claimMode(), totals);
        }
    }

    static void recordClaimResult(DeliveryResult result, boolean manual, ClaimMode mode, int[] totals) {
        if (result == DeliveryResult.DELIVERED) {
            totals[0]++;
        } else if (result == DeliveryResult.QUEUED_CLAIM_BOX
                || (result == DeliveryResult.DEFERRED_CLAIM_BOX && (manual || mode == ClaimMode.AUTO))) {
            totals[1]++;
        }
    }
}
