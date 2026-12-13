package com.aether.advancement.model;

import com.aether.action.ConditionExpr;
import com.aether.action.ReactionPlan;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import com.aether.advancement.objective.ObjectiveSpec;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.trigger.scope.ScopeType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class AdvancementNodeDef {
    public enum Visibility { VANILLA, PARENT_GRANTED, ALWAYS, HIDDEN }
    public enum ClaimMode { AUTO, CLAIM, MAIL }
    public enum SoloPolicy { LOCKED, FALLBACK_PLAYER }
    public enum RewardScope { PER_PLAYER, PER_TEAM, BOTH }
    public enum ClaimPolicy { ANY_MEMBER, JOINED_BEFORE_COMPLETE, CONTRIBUTED_MIN }
    public enum ObjectiveGroup { ALL, ANY, MIN }

    public record Rules(
            boolean enabled,
            int minParents,
            ObjectiveGroup objectiveGroup,
            int minObjectives,
            ConditionExpr requirements,
            ReactionPlan onProgress,
            ReactionPlan onComplete,
            ReactionPlan onFirstClear,
            ReactionPlan onDeny,
            MemberLeavePolicy leavePolicy,
            TeamDisbandPolicy disbandPolicy,
            boolean trackContributions,
            double minContribution,
            double minOnlineRatio,
            boolean atomicSubmit
    ) {
        public Rules {
            Objects.requireNonNull(objectiveGroup, "objectiveGroup");
            requirements = requirements == null ? ConditionExpr.ALWAYS_TRUE : requirements;
            onProgress = onProgress == null ? ReactionPlan.EMPTY : onProgress;
            onComplete = onComplete == null ? ReactionPlan.EMPTY : onComplete;
            onFirstClear = onFirstClear == null ? ReactionPlan.EMPTY : onFirstClear;
            onDeny = onDeny == null ? ReactionPlan.EMPTY : onDeny;
            leavePolicy = leavePolicy == null ? MemberLeavePolicy.KEEP : leavePolicy;
            disbandPolicy = disbandPolicy == null ? TeamDisbandPolicy.RESET : disbandPolicy;
            if (!Double.isFinite(minContribution) || minContribution < 0) {
                throw new IllegalArgumentException("minContribution must be nonnegative and finite");
            }
            if (!Double.isFinite(minOnlineRatio) || minOnlineRatio < 0 || minOnlineRatio > 1.0) {
                throw new IllegalArgumentException("minOnlineRatio must be in [0, 1]");
            }
        }

        public Rules(boolean enabled, int minParents, ObjectiveGroup objectiveGroup, int minObjectives,
                     ConditionExpr requirements, ReactionPlan onProgress, ReactionPlan onComplete,
                     ReactionPlan onFirstClear) {
            this(enabled, minParents, objectiveGroup, minObjectives, requirements, onProgress, onComplete,
                    onFirstClear, ReactionPlan.EMPTY, MemberLeavePolicy.KEEP, TeamDisbandPolicy.RESET,
                    false, 0.0, 0.0, false);
        }

        public static Rules defaults(int parents) {
            return new Rules(true, parents, ObjectiveGroup.ALL, 1, ConditionExpr.ALWAYS_TRUE,
                    ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY,
                    MemberLeavePolicy.KEEP, TeamDisbandPolicy.RESET, false, 0.0, 0.0, false);
        }
    }

    private final String id;
    private final String ownerPlugin;
    private final String tabId;
    private final Set<String> tags;
    private final List<String> parents;
    private final String title;
    private final String description;
    private final String icon;
    private final AdvancementFrame frame;
    private final Visibility visibility;
    private final boolean silhouette;
    private final String silhouetteHint;
    private final @Nullable Position pos;
    private final int points;
    private final ScopeType scope;
    private final SoloPolicy soloPolicy;
    private final RewardScope rewardScope;
    private final ClaimMode claimMode;
    private final String overflowChannel;
    private final ClaimPolicy claimPolicy;
    private final boolean announce;
    private final boolean firstClear;
    private final List<ObjectiveSpec> objectives;
    private final ReactionPlan playerRewards;
    private final ReactionPlan teamRewards;
    private final Map<String, String> templateVars;
    private final Rules rules;
    private final String[] objectiveIds;
    private final double totalTarget;

    public AdvancementNodeDef(String id, String ownerPlugin, String tabId, Set<String> tags,
                              List<String> parents, String title, String description, String icon,
                              AdvancementFrame frame, Visibility visibility, boolean silhouette, String silhouetteHint,
                              @Nullable Position pos, int points, ScopeType scope, SoloPolicy soloPolicy,
                              RewardScope rewardScope, ClaimMode claimMode, String overflowChannel,
                              ClaimPolicy claimPolicy, boolean announce, boolean firstClear,
                              List<ObjectiveSpec> objectives, ReactionPlan playerRewards, ReactionPlan teamRewards) {
        this(id, ownerPlugin, tabId, tags, parents, title, description, icon, frame, visibility, silhouette,
                silhouetteHint, pos, points, scope, soloPolicy, rewardScope, claimMode, overflowChannel,
                claimPolicy, announce, firstClear, objectives, playerRewards, teamRewards, Map.of(), Rules.defaults(parents.size()));
    }

    public AdvancementNodeDef(String id, String ownerPlugin, String tabId, Set<String> tags,
                              List<String> parents, String title, String description, String icon,
                              AdvancementFrame frame, Visibility visibility, boolean silhouette, String silhouetteHint,
                              @Nullable Position pos, int points, ScopeType scope, SoloPolicy soloPolicy,
                              RewardScope rewardScope, ClaimMode claimMode, String overflowChannel,
                              ClaimPolicy claimPolicy, boolean announce, boolean firstClear,
                              List<ObjectiveSpec> objectives, ReactionPlan playerRewards, ReactionPlan teamRewards,
                              Map<String, String> templateVars, Rules rules) {
        this.id = Objects.requireNonNull(id, "id");
        this.ownerPlugin = Objects.requireNonNull(ownerPlugin, "ownerPlugin");
        this.tabId = Objects.requireNonNull(tabId, "tabId");
        this.tags = Set.copyOf(tags);
        this.parents = List.copyOf(parents);
        this.title = title == null ? id : title;
        this.description = description == null ? "" : description;
        this.icon = icon == null ? "book" : icon;
        this.frame = Objects.requireNonNull(frame, "frame");
        this.visibility = Objects.requireNonNull(visibility, "visibility");
        this.silhouette = silhouette;
        this.silhouetteHint = silhouetteHint == null ? "" : silhouetteHint;
        this.pos = pos;
        this.points = points;
        this.scope = Objects.requireNonNull(scope, "scope");
        this.soloPolicy = Objects.requireNonNull(soloPolicy, "soloPolicy");
        this.rewardScope = Objects.requireNonNull(rewardScope, "rewardScope");
        this.claimMode = Objects.requireNonNull(claimMode, "claimMode");
        this.overflowChannel = overflowChannel == null ? "claim_box" : overflowChannel;
        this.claimPolicy = Objects.requireNonNull(claimPolicy, "claimPolicy");
        this.announce = announce;
        this.firstClear = firstClear;
        this.objectives = List.copyOf(objectives);
        this.playerRewards = playerRewards == null ? ReactionPlan.EMPTY : playerRewards;
        this.teamRewards = teamRewards == null ? ReactionPlan.EMPTY : teamRewards;
        this.templateVars = Map.copyOf(templateVars);
        this.rules = Objects.requireNonNull(rules, "rules");
        if (points < 0 || this.objectives.isEmpty() || this.objectives.size() > 64) {
            throw new IllegalArgumentException("Invalid points or objective count for " + id);
        }
        if ((scope == ScopeType.PLAYER || scope == ScopeType.SERVER) && rewardScope != RewardScope.PER_PLAYER) {
            throw new IllegalArgumentException("Team rewards require an island or team scope: " + id);
        }
        this.objectiveIds = new String[this.objectives.size()];
        double targetSum = 0.0;
        for (int i = 0; i < this.objectives.size(); i++) {
            this.objectiveIds[i] = id + "/" + i;
            targetSum += this.objectives.get(i).target();
        }
        this.totalTarget = targetSum;
    }

    public String id() { return id; }
    public String ownerPlugin() { return ownerPlugin; }
    public String tabId() { return tabId; }
    public Set<String> tags() { return tags; }
    public List<String> parents() { return parents; }
    public String title() { return title; }
    public String description() { return description; }
    public String icon() { return icon; }
    public AdvancementFrame frame() { return frame; }
    public Visibility visibility() { return visibility; }
    public boolean silhouette() { return silhouette; }
    public String silhouetteHint() { return silhouetteHint; }
    public @Nullable Position pos() { return pos; }
    public int points() { return points; }
    public ScopeType scope() { return scope; }
    public SoloPolicy soloPolicy() { return soloPolicy; }
    public RewardScope rewardScope() { return rewardScope; }
    public ClaimMode claimMode() { return claimMode; }
    public String overflowChannel() { return overflowChannel; }
    public ClaimPolicy claimPolicy() { return claimPolicy; }
    public boolean announce() { return announce; }
    public boolean firstClear() { return firstClear; }
    public List<ObjectiveSpec> objectives() { return objectives; }
    public ReactionPlan playerRewards() { return playerRewards; }
    public ReactionPlan teamRewards() { return teamRewards; }
    public Map<String, String> templateVars() { return templateVars; }
    public Rules rules() { return rules; }

    public boolean enabled() { return rules.enabled(); }
    public ReactionPlan onDeny() { return rules.onDeny(); }
    public MemberLeavePolicy leavePolicy() { return rules.leavePolicy(); }
    public TeamDisbandPolicy disbandPolicy() { return rules.disbandPolicy(); }
    public boolean trackContributions() { return rules.trackContributions(); }
    public double minContribution() { return rules.minContribution(); }
    public double minOnlineRatio() { return rules.minOnlineRatio(); }
    public boolean atomicSubmit() { return rules.atomicSubmit(); }
    public double totalTarget() { return totalTarget; }

    public boolean goalsComplete(List<Double> criteria) {
        int needed = switch (rules.objectiveGroup()) {
            case ALL -> objectives.size();
            case ANY -> 1;
            case MIN -> Math.max(1, rules.minObjectives());
        };
        int met = 0;
        int limit = Math.min(criteria.size(), objectives.size());
        for (int index = 0; index < limit; index++) {
            if (criteria.get(index) >= objectives.get(index).target() && ++met >= needed) return true;
        }
        return false;
    }

    public @Nullable String primaryParent() {
        return parents.isEmpty() ? null : parents.getFirst();
    }

    public String objectiveId(int index) {
        return objectiveIds[index];
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AdvancementNodeDef that)) return false;
        return points == that.points
                && silhouette == that.silhouette
                && announce == that.announce
                && firstClear == that.firstClear
                && id.equals(that.id)
                && ownerPlugin.equals(that.ownerPlugin)
                && tabId.equals(that.tabId)
                && tags.equals(that.tags)
                && parents.equals(that.parents)
                && title.equals(that.title)
                && description.equals(that.description)
                && icon.equals(that.icon)
                && frame == that.frame
                && visibility == that.visibility
                && silhouetteHint.equals(that.silhouetteHint)
                && Objects.equals(pos, that.pos)
                && scope == that.scope
                && soloPolicy == that.soloPolicy
                && rewardScope == that.rewardScope
                && claimMode == that.claimMode
                && overflowChannel.equals(that.overflowChannel)
                && claimPolicy == that.claimPolicy
                && objectives.equals(that.objectives)
                && playerRewards.equals(that.playerRewards)
                && teamRewards.equals(that.teamRewards)
                && templateVars.equals(that.templateVars)
                && rules.equals(that.rules);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, ownerPlugin, tabId, points, scope);
    }

    @Override
    public String toString() {
        return "AdvancementNodeDef[id=" + id + ", tabId=" + tabId + ", scope=" + scope + "]";
    }
}
