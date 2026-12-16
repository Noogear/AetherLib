package com.aether.trigger.filter;

import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.meta.TriggerType;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AntiAbusePolicy {
    public static final Set<GameMode> DEFAULT_IGNORED_GAME_MODES =
            Collections.unmodifiableSet(EnumSet.of(GameMode.CREATIVE, GameMode.SPECTATOR));

    public static final AntiAbusePolicy DEFAULT = new AntiAbusePolicy(
            EnumSet.of(GameMode.CREATIVE), true, true, false, 0L);

    public static final AntiAbusePolicy NONE = new AntiAbusePolicy(
            EnumSet.noneOf(GameMode.class), false, false, false, 0L);

    private record VictimPair(UUID killer, UUID victim) {}

    private final EnumSet<GameMode> ignoreGameModes;
    private final boolean ignorePlacedBlocks;
    private final boolean ignoreSpawner;
    private final boolean ignoreSilkTouch;
    private final long pvpVictimCooldownMillis;
    private final Cache<VictimPair, Long> victimCooldowns;

    public AntiAbusePolicy(Set<GameMode> ignoreGameModes,
                           boolean ignorePlacedBlocks,
                           boolean ignoreSpawner,
                           boolean ignoreSilkTouch,
                           long pvpVictimCooldownMillis) {
        if (pvpVictimCooldownMillis < 0) throw new IllegalArgumentException("PvP cooldown cannot be negative");
        this.ignoreGameModes = ignoreGameModes == null || ignoreGameModes.isEmpty()
                ? EnumSet.noneOf(GameMode.class) : EnumSet.copyOf(ignoreGameModes);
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

    public static AntiAbusePolicy forTrigger(
            @Nullable TriggerType trigger,
            @Nullable Map<String, Object> overrides,
            @Nullable Set<GameMode> globalIgnoreGameModes
    ) {
        Map<String, Object> map = overrides == null ? Map.of() : overrides;
        Set<GameMode> modes = globalIgnoreGameModes != null ? globalIgnoreGameModes : DEFAULT_IGNORED_GAME_MODES;
        if (trigger == null) {
            return new AntiAbusePolicy(
                    modes,
                    readBool(map, AntiAbuseGuard.PLACED_BLOCK.configKey(), true),
                    readBool(map, AntiAbuseGuard.SPAWNER_MOB.configKey(), true),
                    readBool(map, AntiAbuseGuard.SILK_TOUCH.configKey(), false),
                    readCooldown(map)
            );
        }
        boolean placed = trigger.supportsGuard(AntiAbuseGuard.PLACED_BLOCK)
                && readBool(map, AntiAbuseGuard.PLACED_BLOCK.configKey(), trigger.defaultEnabled(AntiAbuseGuard.PLACED_BLOCK));
        boolean spawner = trigger.supportsGuard(AntiAbuseGuard.SPAWNER_MOB)
                && readBool(map, AntiAbuseGuard.SPAWNER_MOB.configKey(), trigger.defaultEnabled(AntiAbuseGuard.SPAWNER_MOB));
        boolean silk = trigger.supportsGuard(AntiAbuseGuard.SILK_TOUCH)
                && readBool(map, AntiAbuseGuard.SILK_TOUCH.configKey(), trigger.defaultEnabled(AntiAbuseGuard.SILK_TOUCH));
        long pvpCooldown = trigger.supportsGuard(AntiAbuseGuard.PVP_COOLDOWN)
                ? readCooldown(map) : 0L;
        return new AntiAbusePolicy(modes, placed, spawner, silk, pvpCooldown);
    }

    public Set<GameMode> ignoreGameModes() {
        return Collections.unmodifiableSet(ignoreGameModes);
    }

    public boolean ignorePlacedBlocks() {
        return ignorePlacedBlocks;
    }

    public boolean ignoreSpawner() {
        return ignoreSpawner;
    }

    public boolean ignoreSilkTouch() {
        return ignoreSilkTouch;
    }

    public long pvpVictimCooldownMillis() {
        return pvpVictimCooldownMillis;
    }

    public boolean allows(TriggerSignal signal) {
        var actor = signal.actor();
        if (actor != null && !ignoreGameModes.isEmpty() && ignoreGameModes.contains(actor.getGameMode())) {
            return false;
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

    public boolean allowsAfterFilter(com.aether.action.ConditionExpr filter, TriggerSignal signal) {
        return filter.test(signal) && allows(signal);
    }

    private static boolean readBool(Map<String, Object> map, String key, boolean fallback) {
        Object raw = map.get(key);
        if (raw == null) return fallback;
        if (raw instanceof Boolean b) return b;
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) return true;
            if ("false".equalsIgnoreCase(s.trim())) return false;
        }
        throw new IllegalArgumentException("Expected boolean for anti-abuse." + key + ", got: " + raw);
    }

    private static long readCooldown(Map<String, Object> map) {
        Object raw = map.get(AntiAbuseGuard.PVP_COOLDOWN.configKey());
        if (raw == null) return 0L;
        String text = raw.toString().trim();
        return text.isEmpty() ? 0L : TriggerActionLibrary.ttlMillis(text);
    }

    private static boolean isFlagTrue(TriggerSignal signal, String key) {
        Boolean flag = signal.boolVariable(key);
        if (flag != null) return flag;
        String text = signal.variable(key);
        return "true".equalsIgnoreCase(text);
    }
}
