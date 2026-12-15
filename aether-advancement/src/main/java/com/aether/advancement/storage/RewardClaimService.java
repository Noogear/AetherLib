package com.aether.advancement.storage;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.runtime.TypedKey;
import com.aether.action.delivery.DeliveryRequest;
import com.aether.action.delivery.DeliveryResult;
import com.aether.action.delivery.DeliveryRouter;
import com.aether.action.delivery.DisplayableReward;
import com.aether.action.delivery.ItemReward;
import com.aether.action.delivery.PreparedReward;
import com.aether.action.delivery.RewardDisplay;
import com.aether.advancement.event.AdvancementRewardClaimEvent;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.scope.TeamPolicyRegistry;
import com.aether.advancement.storage.AdvancementStorage.Claim;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.runtime.PaperRuntime;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

public final class RewardClaimService {
    public static final TypedKey<Object> SCOPE_KEY = TypedKey.of("advancement.scope_key", Object.class);

    private final Plugin host;
    private final AdvancementStorage storage;
    private final ScopeRegistry scopes;
    private final TeamPolicyRegistry teamPolicies;
    private final DeliveryRouter router;
    private final UnaryOperator<EvalContext> contextEnricher;
    private final Set<Claim> claiming = ConcurrentHashMap.newKeySet();

    public RewardClaimService(Plugin host, AdvancementStorage storage, ScopeRegistry scopes,
                              TeamPolicyRegistry teamPolicies, DeliveryRouter router) {
        this(host, storage, scopes, teamPolicies, router, UnaryOperator.identity());
    }

    public RewardClaimService(Plugin host, AdvancementStorage storage, ScopeRegistry scopes,
                              TeamPolicyRegistry teamPolicies, DeliveryRouter router,
                              UnaryOperator<EvalContext> contextEnricher) {
        this.host = host;
        this.storage = storage;
        this.scopes = scopes;
        this.teamPolicies = teamPolicies;
        this.router = router;
        this.contextEnricher = contextEnricher;
    }

    public boolean eligible(Player player, AdvancementNodeDef node, @Nullable Owner owner,
                            @Nullable Progress progress, boolean teamReward) {
        if (progress == null || !progress.done() || owner == null) return false;
        return eligible(player.getUniqueId(), node, owner, progress, teamReward);
    }

    public boolean eligible(UUID player, AdvancementNodeDef node, @Nullable Owner owner,
                            @Nullable Progress progress, boolean teamReward) {
        if (progress == null || !progress.done() || owner == null) return false;
        if (owner.type() == ScopeType.PLAYER) return !teamReward && player.equals(owner.scopeKey());
        if (owner.type() == ScopeType.SERVER) return !teamReward;
        Object currentScope = scopes.resolveScopeKey(owner.type(), player);
        if (currentScope == null || !owner.scopeKey().equals(currentScope)) return false;
        var policy = teamPolicies.find(owner.type()).orElse(null);
        if (teamReward && (policy == null || !policy.canClaimTeamReward(player, owner.scopeKey()))) return false;
        return switch (node.claimPolicy()) {
            case ANY_MEMBER -> true;
            case JOINED_BEFORE_COMPLETE -> {
                if (policy == null) yield false;
                long joined = policy.memberJoinedAtMs(owner.scopeKey(), player);
                yield joined > 0 && joined <= progress.completedAt();
            }
            case CONTRIBUTED_MIN -> storage.contribution(owner, node.id(), player) >= node.minContribution();
        };
    }

    public static Claim key(UUID player, Owner owner, String node, boolean team) {
        return team ? new Claim(owner.type().name(), owner.scopeKey(), node)
                : new Claim("PLAYER", player, node);
    }

    public DeliveryResult claim(Player player, AdvancementNodeDef node, Owner owner, Component title,
                                boolean team, boolean manual) {
        var progress = storage.progress(owner, node.id());
        if (!eligible(player, node, owner, progress, team)) return DeliveryResult.FAILED;
        return claim(player, key(player.getUniqueId(), owner, node.id(), team), owner, "achievement",
                node.id(), title, node.claimMode(), node.overflowChannel(),
                team ? node.teamRewards() : node.playerRewards(), manual,
                () -> eligible(player, node, owner, storage.progress(owner, node.id()), team));
    }

    public DeliveryResult claimTab(Player player, AdvancementTabDef tab, @Nullable Owner tabOwner,
                                   Component title, ClaimMode mode, String overflow,
                                   boolean manual, BooleanSupplier eligible) {
        if (tab.rewards().isEmpty()) return DeliveryResult.FAILED;
        UUID playerId = player.getUniqueId();
        if (tab.defaultScope() == ScopeType.ISLAND || tab.defaultScope() == ScopeType.TEAM) {
            if (tabOwner == null || tabOwner.type() != tab.defaultScope()) return DeliveryResult.FAILED;
            Object currentScope = scopes.resolveScopeKey(tab.defaultScope(), playerId);
            if (currentScope == null || !tabOwner.scopeKey().equals(currentScope)) return DeliveryResult.FAILED;
            var policy = teamPolicies.find(tab.defaultScope()).orElse(null);
            if (policy == null || !policy.canClaimTeamReward(playerId, tabOwner.scopeKey())) {
                return DeliveryResult.FAILED;
            }
            Claim claim = new Claim(tab.defaultScope().name(), tabOwner.scopeKey(), tab.claimKey());
            return claim(player, claim, tabOwner, "tab", tab.id(), title, mode, overflow, tab.rewards(), manual, eligible);
        }
        Owner owner = new Owner(ScopeType.PLAYER, playerId);
        Claim claim = new Claim("PLAYER", playerId, tab.claimKey());
        return claim(player, claim, owner, "tab", tab.id(), title, mode, overflow, tab.rewards(), manual, eligible);
    }

    public DeliveryResult milestone(Player player, String milestoneKey, Component title, ClaimMode mode, String overflow,
                                    ReactionPlan rewards, boolean manual, BooleanSupplier eligible) {
        UUID playerId = player.getUniqueId();
        Owner owner = new Owner(ScopeType.PLAYER, playerId);
        Claim claim = new Claim("MILESTONE", playerId, milestoneKey);
        return claim(player, claim, owner, "milestone", milestoneKey, title, mode, overflow, rewards, manual, eligible);
    }

    private DeliveryResult claim(Player player, Claim claim, Owner owner, String sourceType, String sourceId,
                                 Component title, ClaimMode mode, String overflow, ReactionPlan reactions,
                                 boolean manual, BooleanSupplier eligible) {
        if (reactions.isEmpty() || storage.claimed(claim) || !claiming.add(claim)) return DeliveryResult.FAILED;
        boolean[] reservedByThisCall = {false};
        try {
            UUID playerId = player.getUniqueId();
            var preview = new ArrayList<ItemStack>();
            var displays = new ArrayList<RewardDisplay>();
            var baseContext = new ScopedContext(host, player, claim.nodeId(), owner, Map.of(SCOPE_KEY, owner.scopeKey()));
            var context = contextEnricher.apply(baseContext);
            int[] step = {0};
            boolean[] ready = {true};
            String claimPrefix = claim.scope() + "/" + claim.serializedClaimerId() + "/" + claim.nodeId() + "/";
            var prepared = reactions.prepare(context, action -> {
                if (action instanceof DisplayableReward displayable) {
                    try {
                        RewardDisplay display = displayable.display(context);
                        if (display != null) displays.add(display);
                    } catch (RuntimeException ignored) {
                    }
                }
                if (action instanceof ItemReward give) {
                    var stack = give.resolve(context);
                    if (stack != null && !stack.isEmpty() && stack.getAmount() > 0) {
                        preview.add(stack);
                        if (!(action instanceof DisplayableReward)) displays.add(RewardDisplay.forItem(stack));
                        var captured = stack.clone();
                        return ctx -> {
                            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
                            ItemReward.giveOrDrop(ctx.player(), captured.clone());
                            return ActionResult.CONTINUE;
                        };
                    }
                    return Action.NOOP;
                }
                String key = claimPrefix + step[0]++;
                var tx = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
                var bound = contextEnricher.apply(baseContext.withAttachment(TriggerActionLibrary.TRANSACTION, tx));
                if (action instanceof PreparedReward reward) {
                    Action plan = reward.prepare(bound);
                    if (plan == null) {
                        ready[0] = false;
                        return Action.NOOP;
                    }
                    if (plan instanceof DisplayableReward displayable && !(action instanceof DisplayableReward)) {
                        RewardDisplay display = displayable.display(bound);
                        if (display != null) displays.add(display);
                    }
                    return _ -> plan.execute(bound);
                }
                return action == Action.STOP ? action : _ -> action.execute(bound);
            });
            if (!ready[0]) return DeliveryResult.DEFERRED_CLAIM_BOX;

            var request = new DeliveryRequest(playerId, owner.type().name(), owner.scopeKey(), sourceType, sourceId,
                    title, prepared, preview, displays, context);
            var result = router.route(mode.name().toLowerCase(Locale.ROOT), overflow, manual, request, channel -> {
                if (!eligible.getAsBoolean()) return false;
                try {
                    storage.flush();
                    boolean ok = storage.reserve(claim, playerId, owner.scopeKey(), channel, System.currentTimeMillis());
                    if (ok) reservedByThisCall[0] = true;
                    return ok;
                } catch (SQLException error) {
                    throw new IllegalStateException("Failed to reserve reward " + claim, error);
                }
            });

            if ((result == DeliveryResult.DEFERRED_CLAIM_BOX || result == DeliveryResult.FAILED) && reservedByThisCall[0]) {
                try {
                    storage.unreserve(claim);
                } catch (SQLException rollbackError) {
                    host.getSLF4JLogger().warn("Failed to roll back reservation for {}", claim, rollbackError);
                }
            } else if (result == DeliveryResult.DELIVERED || result == DeliveryResult.QUEUED_CLAIM_BOX) {
                PaperRuntime.callEvent(new AdvancementRewardClaimEvent(
                        player, claim.nodeId(), claim.scope(), claim.claimerKey(), result,
                        PaperRuntime.isCurrentThreadAsync()));
            }
            return result;
        } catch (RuntimeException error) {
            if (reservedByThisCall[0]) {
                try {
                    storage.unreserve(claim);
                } catch (SQLException rollbackError) {
                    host.getSLF4JLogger().warn("Failed to roll back reservation for {}", claim, rollbackError);
                }
            }
            host.getSLF4JLogger().warn("Reward {} failed", claim, error);
            return DeliveryResult.FAILED;
        } finally {
            claiming.remove(claim);
        }
    }

    /** Lightweight EvalContext exposing typed {@code scope_key} and lazily formatted {@code scope_id}. */
    public static final class ScopedContext implements EvalContext {
        private final Plugin plugin;
        private final @Nullable Player player;
        private final String nodeId;
        private final Owner owner;
        private final Map<TypedKey<?>, Object> attachments;
        private @Nullable String cachedScopeId;
        private @Nullable Map<String, String> cachedVariables;

        public ScopedContext(Plugin plugin, @Nullable Player player, String nodeId, Owner owner,
                             Map<TypedKey<?>, Object> attachments) {
            this.plugin = plugin;
            this.player = player;
            this.nodeId = nodeId;
            this.owner = owner;
            this.attachments = Map.copyOf(attachments);
        }

        public <T> ScopedContext withAttachment(TypedKey<T> key, T value) {
            var copy = new HashMap<TypedKey<?>, Object>(attachments);
            copy.put(key, key.type().cast(value));
            return new ScopedContext(plugin, player, nodeId, owner, copy);
        }

        private String formattedScopeId() {
            String value = cachedScopeId;
            if (value == null) {
                value = ScopedStateStore.formatScopeKey(owner.scopeKey());
                cachedScopeId = value;
            }
            return value;
        }

        @Override public @Nullable Player player() { return player; }
        @Override public @Nullable Plugin plugin() { return plugin; }

        @Override
        public @Nullable Object rawVariable(String key) {
            return switch (key) {
                case "node" -> nodeId;
                case "scope_key" -> owner.scopeKey();
                case "scope_type" -> owner.type().name();
                case "scope_id" -> formattedScopeId();
                default -> null;
            };
        }

        @Override
        public @Nullable String variable(String key) {
            return switch (key) {
                case "node" -> nodeId;
                case "scope_type" -> owner.type().name();
                case "scope_id", "scope_key" -> formattedScopeId();
                default -> null;
            };
        }

        @Override
        public Map<String, String> variables() {
            Map<String, String> map = cachedVariables;
            if (map == null) {
                map = Map.of("node", nodeId, "scope_type", owner.type().name(), "scope_id", formattedScopeId());
                cachedVariables = map;
            }
            return map;
        }

        @Override
        public <T> @Nullable T attachment(TypedKey<T> key) {
            Object raw = attachments.get(key);
            return raw != null && key.type().isInstance(raw) ? key.type().cast(raw) : null;
        }

        @Override
        public Map<TypedKey<?>, Object> attachments() {
            return attachments;
        }
    }
}
