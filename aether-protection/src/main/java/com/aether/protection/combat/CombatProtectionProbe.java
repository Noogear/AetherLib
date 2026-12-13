package com.aether.protection.combat;

import com.aether.protection.ProtectionService;
import com.aether.protection.ProviderDecision;
import com.aether.protection.Verdict;
import com.aether.protection.VerdictReason;
import com.aether.protection.VerdictSource;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.NPC;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.plugin.Plugin;
import org.bukkit.scoreboard.Team;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Generic, Folia-safe entity combat &amp; temporary-block protection probe with pluggable
 * {@link TeamRelationProvider} and {@link CombatProvider} SPIs.
 */
public final class CombatProtectionProbe {

    @FunctionalInterface
    public interface CombatProvider {
        ProviderDecision check(CombatAction action, Player actor, LivingEntity target, Location location);
    }

    private final @Nullable ProtectionService blockProtection;
    private final @Nullable String bypassPermission;
    private final Predicate<World> pvpRuleCheck;
    private final CopyOnWriteArrayList<TeamRelationProvider> relationProviders = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<CombatProvider> combatProviders = new CopyOnWriteArrayList<>();

    public CombatProtectionProbe(@Nullable ProtectionService blockProtection, @Nullable String bypassPermission) {
        this(blockProtection, bypassPermission, CombatProtectionProbe::isWorldPvpEnabled);
    }

    CombatProtectionProbe(
            @Nullable ProtectionService blockProtection,
            @Nullable String bypassPermission,
            Predicate<World> pvpRuleCheck
    ) {
        this.blockProtection = blockProtection;
        this.bypassPermission = bypassPermission;
        this.pvpRuleCheck = Objects.requireNonNull(pvpRuleCheck, "pvpRuleCheck");
    }

    /** Reads the world's {@link GameRules#PVP} gamerule using the non-deprecated Paper 26.3 API. */
    public static boolean isWorldPvpEnabled(@Nullable World world) {
        if (world == null) return false;
        if (Bukkit.getServer() == null) return true;
        Boolean value = world.getGameRuleValue(GameRules.PVP);
        return value == null || value;
    }

    public static CombatProtectionProbe sharedOrLocal(
            @Nullable Plugin owner,
            @Nullable ProtectionService blockProtection,
            @Nullable String bypassPermission
    ) {
        if (owner == null) return new CombatProtectionProbe(blockProtection, bypassPermission);
        return AetherServiceHub.forPlugin(owner).engine(
                CombatProtectionProbe.class,
                _ -> new CombatProtectionProbe(blockProtection, bypassPermission)
        );
    }

    public AutoCloseable addRelationProvider(TeamRelationProvider provider) {
        Objects.requireNonNull(provider, "provider");
        relationProviders.add(provider);
        return () -> relationProviders.remove(provider);
    }

    public AutoCloseable addCombatProvider(CombatProvider provider) {
        Objects.requireNonNull(provider, "provider");
        combatProviders.add(provider);
        return () -> combatProviders.remove(provider);
    }

    public List<TeamRelationProvider> relationProviders() {
        return List.copyOf(relationProviders);
    }

    public TeamRelation relation(LivingEntity actor, LivingEntity target) {
        if (actor == null || target == null) return TeamRelation.NEUTRAL;
        if (actor.getUniqueId().equals(target.getUniqueId())) return TeamRelation.SELF;
        for (TeamRelationProvider p : relationProviders) {
            TeamRelation rel = p.classify(actor, target);
            if (rel != null) return rel;
        }
        if (target instanceof Tameable tame && tame.isTamed() && tame.getOwnerUniqueId() != null) {
            if (tame.getOwnerUniqueId().equals(actor.getUniqueId())) return TeamRelation.ALLY;
        }
        if (actor instanceof Player p1 && target instanceof Player p2 && Bukkit.getScoreboardManager() != null) {
            Team t1 = Bukkit.getScoreboardManager().getMainScoreboard().getPlayerTeam(p1);
            if (t1 != null && t1.equals(Bukkit.getScoreboardManager().getMainScoreboard().getPlayerTeam(p2))
                    && !t1.allowFriendlyFire()) {
                return TeamRelation.ALLY;
            }
            return TeamRelation.ENEMY;
        }
        if (target instanceof Enemy) return TeamRelation.ENEMY;
        if (target instanceof Animals || target instanceof NPC) return TeamRelation.NEUTRAL;
        return TeamRelation.NEUTRAL;
    }

    public boolean isPassiveEntity(LivingEntity entity) {
        return (entity instanceof Animals || entity instanceof NPC) && !(entity instanceof Enemy);
    }

    public boolean canAffect(@Nullable Player actor, @Nullable LivingEntity target, CombatAction action) {
        return check(actor, target, action).allowed();
    }

    public Verdict check(@Nullable Player actor, @Nullable LivingEntity target, CombatAction action) {
        if (actor == null || target == null || action == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, VerdictReason.NULL_ARGUMENT);
        }
        if (actor.getUniqueId().equals(target.getUniqueId())) {
            return Verdict.allow(VerdictSource.BYPASS);
        }
        if (bypassPermission != null && !bypassPermission.isBlank() && actor.hasPermission(bypassPermission)) {
            return Verdict.allow(VerdictSource.BYPASS);
        }
        Location loc = target.getLocation();
        if (loc.getWorld() == null) {
            return Verdict.deny(VerdictSource.GUARD, VerdictReason.WORLD_NULL);
        }
        if (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(loc)) {
            return Verdict.deny(VerdictSource.GUARD, VerdictReason.FOREIGN_REGION);
        }
        if (target.isMarkedInvulnerable() || target.isDead()) {
            return Verdict.deny(VerdictSource.GUARD, VerdictReason.TARGET_INVULNERABLE);
        }
        if (target instanceof Player tp) {
            GameMode gm = tp.getGameMode();
            if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) {
                return Verdict.deny(VerdictSource.GUARD, VerdictReason.TARGET_GAMEMODE);
            }
        }

        // PvP & friendly-fire checks
        boolean pvpContext = action == CombatAction.PVP || target instanceof Player;
        if (pvpContext && !pvpRuleCheck.test(loc.getWorld())) {
            return Verdict.deny(VerdictSource.GUARD, VerdictReason.WORLD_PVP_DISABLED);
        }
        if (relation(actor, target) == TeamRelation.ALLY) {
            if (pvpContext) {
                return Verdict.deny(VerdictSource.PROVIDER, VerdictReason.ALLY_FRIENDLY_FIRE);
            }
            if (action != CombatAction.TEMP_BLOCK) {
                return Verdict.deny(VerdictSource.PROVIDER, VerdictReason.ALLY_PROTECTED);
            }
        }

        for (CombatProvider provider : combatProviders) {
            ProviderDecision dec = provider.check(action, actor, target, loc);
            if (dec == ProviderDecision.DENY) {
                return Verdict.deny(VerdictSource.PROVIDER, provider.getClass().getSimpleName(), null, VerdictReason.PROVIDER_DENIED);
            }
            if (dec == ProviderDecision.ALLOW) {
                return Verdict.allow(VerdictSource.PROVIDER);
            }
        }

        if (action == CombatAction.TEMP_BLOCK && blockProtection != null) {
            return blockProtection.canPlaceDetailed(actor, loc.getBlock(), loc);
        }
        return Verdict.allow(VerdictSource.PROVIDER);
    }

    public Verdict canPlaceTempBlock(@Nullable Player actor, @Nullable Location location) {
        if (actor == null || location == null || location.getWorld() == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, VerdictReason.NULL_ARGUMENT);
        }
        if (bypassPermission != null && !bypassPermission.isBlank() && actor.hasPermission(bypassPermission)) {
            return Verdict.allow(VerdictSource.BYPASS);
        }
        if (blockProtection != null) {
            return blockProtection.canPlaceDetailed(actor, location.getBlock(), location);
        }
        return Verdict.allow(VerdictSource.PROVIDER);
    }

    public static CombatAction classifyDamageAction(LivingEntity target) {
        if (target instanceof Player) return CombatAction.PVP;
        if (target instanceof Enemy) return CombatAction.DAMAGE_HOSTILE;
        return CombatAction.DAMAGE_PASSIVE;
    }
}
