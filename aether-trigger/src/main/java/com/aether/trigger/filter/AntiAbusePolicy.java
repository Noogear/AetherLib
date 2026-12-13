package com.aether.trigger.filter;

import com.aether.trigger.bus.TriggerSignal;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

public final class AntiAbusePolicy {
    public static final AntiAbusePolicy DEFAULT = new AntiAbusePolicy(EnumSet.of(GameMode.CREATIVE), Set.of(), Set.of(),
            true, true, false, 0);

    private record VictimPair(UUID killer, UUID victim) {}

    private final EnumSet<GameMode> ignoreGameModes;
    private final Set<String> worldBlacklist;
    private final Set<String> worldWhitelist;
    private final boolean ignorePlacedBlocks;
    private final boolean ignoreSpawner;
    private final boolean ignoreSilkTouch;
    private final long pvpVictimCooldownMillis;
    private final Cache<VictimPair, Long> victimCooldowns;

    public AntiAbusePolicy(Set<GameMode> ignoreGameModes, Set<String> worldBlacklist, Set<String> worldWhitelist,
                           boolean ignorePlacedBlocks, boolean ignoreSpawner, boolean ignoreSilkTouch,
                           long pvpVictimCooldownMillis) {
        if (pvpVictimCooldownMillis < 0) throw new IllegalArgumentException("PvP cooldown cannot be negative");
        this.ignoreGameModes = ignoreGameModes == null || ignoreGameModes.isEmpty()
                ? EnumSet.noneOf(GameMode.class) : EnumSet.copyOf(ignoreGameModes);
        this.worldBlacklist = worldBlacklist == null || worldBlacklist.isEmpty() ? Set.of() : Set.copyOf(worldBlacklist);
        this.worldWhitelist = worldWhitelist == null || worldWhitelist.isEmpty() ? Set.of() : Set.copyOf(worldWhitelist);
        this.ignorePlacedBlocks = ignorePlacedBlocks;
        this.ignoreSpawner = ignoreSpawner;
        this.ignoreSilkTouch = ignoreSilkTouch;
        this.pvpVictimCooldownMillis = pvpVictimCooldownMillis;
        this.victimCooldowns = pvpVictimCooldownMillis > 0
                ? Caffeine.newBuilder().maximumSize(8_192)
                        .expireAfterWrite(Duration.ofMillis(Math.max(1_000L, pvpVictimCooldownMillis)))
                        .build()
                : null;
    }

    public boolean allows(TriggerSignal signal) {
        var actor = signal.actor();
        if (actor != null && !ignoreGameModes.isEmpty() && ignoreGameModes.contains(actor.getGameMode())) {
            return false;
        }
        if (!worldBlacklist.isEmpty() || !worldWhitelist.isEmpty()) {
            Object rawWorld = signal.rawVariable("world");
            String world = rawWorld instanceof World w ? w.getName()
                    : rawWorld instanceof String s ? s
                    : (actor != null ? actor.getWorld().getName() : null);
            if ((world == null && !worldWhitelist.isEmpty())
                    || (world != null && (worldBlacklist.contains(world)
                    || (!worldWhitelist.isEmpty() && !worldWhitelist.contains(world))))) {
                return false;
            }
        }
        if ((ignorePlacedBlocks && isFlagTrue(signal, "player_placed"))
                || (ignoreSpawner && isFlagTrue(signal, "spawner_mob"))
                || (ignoreSilkTouch && isFlagTrue(signal, "silk_touch"))) {
            return false;
        }
        if (victimCooldowns == null || actor == null || !"vanilla:entity_kill".equals(signal.triggerId())
                || !(signal.target() instanceof Player victim)) {
            return true;
        }
        long now = System.currentTimeMillis();
        var pair = new VictimPair(actor.getUniqueId(), victim.getUniqueId());
        boolean[] allowed = {false};
        victimCooldowns.asMap().compute(pair, (_, deadline) -> {
            if (deadline != null && deadline > now) {
                return deadline;
            }
            allowed[0] = true;
            return now + pvpVictimCooldownMillis;
        });
        return allowed[0];
    }

    /** Evaluates the cheap filter predicate before checking anti-abuse policy. */
    public boolean allowsAfterFilter(com.aether.action.ConditionExpr filter, TriggerSignal signal) {
        return filter.test(signal) && allows(signal);
    }

    private static boolean isFlagTrue(TriggerSignal signal, String key) {
        Boolean flag = signal.boolVariable(key);
        if (flag != null) return flag;
        String text = signal.variable(key);
        return "true".equalsIgnoreCase(text);
    }
}
