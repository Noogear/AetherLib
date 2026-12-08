package com.aether.protection;

import com.aether.runtime.hub.AetherServiceHub;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Universal zero-cooperation protection bridge for Paper and Folia plugins.
 * <p>
 * Authorisation is resolved in two layers:
 * <ol>
 *   <li>Explicit {@link ProtectionProvider} SPI instances (registered directly or discovered via
 *       Bukkit's {@link ServicesManager} — including across shadow-relocated sibling Aether plugins)
 *       using tri-state {@link ProviderDecision} arbitration for both online players and offline UUIDs.</li>
 *   <li>Synthetic Bukkit probe events ({@link ProtectionProbeEvent}) dispatched pre-{@code MONITOR}
 *       with side-effect minimisation, {@link ProtectionProbeCheckEvent} lifecycle hooks, and
 *       plugin + listener class culprit attribution.</li>
 * </ol>
 */
public final class ProtectionService {

    private static final int MAX_CACHE_ENTRIES = 4096;
    private static final long SERVICES_REFRESH_MS = 5_000L;
    private static final BlockFace[] PLACE_AGAINST_CANDIDATES = {
        BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP
    };

    // ------------------------------------------------------------------ state
    private final @Nullable Plugin ownerPlugin;
    private final Logger logger;
    private final @Nullable String bypassPermission;
    private final Predicate<Location> regionOwnershipCheck;
    private final LongSupplier clockMillis;
    private final boolean cacheJitterEnabled;

    private final CopyOnWriteArrayList<ProtectionProvider> providers = new CopyOnWriteArrayList<>();
    private final Set<String> excludedPluginNames = ConcurrentHashMap.newKeySet();
    private final ScopedValue<ProbeFrame> probeFrame = ScopedValue.newInstance();

    private static final class ProbeFrame {
        private @Nullable ProbeDenial denial;
    }

    /** Unified Caffeine verdict cache keyed by structured CacheKey (zero String concatenation). */
    private static final class SharedVerdictCache {
        final com.github.benmanes.caffeine.cache.Cache<CacheKey, CachedVerdict> verdicts;

        SharedVerdictCache(LongSupplier clockMillis) {
            this.verdicts = Caffeine.newBuilder()
                    .maximumSize(MAX_CACHE_ENTRIES)
                    .ticker(() -> clockMillis.getAsLong() * 1_000_000L)
                    .expireAfter(Expiry.<CacheKey, CachedVerdict>writing((_, entry) ->
                            java.time.Duration.ofMillis(entry.ttlMs())))
                    .build();
        }
    }

    private final Object cacheScope = new Object();
    private final com.github.benmanes.caffeine.cache.Cache<CacheKey, CachedVerdict> verdictCache;
    private final boolean shared;

    /** Pre-filtered listener arrays keyed by HandlerList, invalidated automatically on bake or config change. */
    private final ConcurrentHashMap<HandlerList, FilteredListeners> listenerCache = new ConcurrentHashMap<>();
    private final AtomicLong filterEpoch = new AtomicLong(0L);

    /** Short-lived snapshot of local + ServicesManager providers to avoid per-probe allocations. */
    private volatile List<ProtectionProvider> providerSnapshot = List.of();
    private volatile long providerSnapshotExpiresAt = 0L;

    private volatile ProtectionConfig config = ProtectionConfig.DEFAULT;
    private volatile Set<String> ignoredWorldSet = Set.of();
    private volatile List<String> ignoredClassPrefixes = List.of();
    private volatile Set<String> ignoredPluginNames = Set.of();
    private volatile List<Pattern> ignoredPatterns = List.of();

    public static ProtectionService sharedOrLocal(Plugin owner, Logger logger, @Nullable String bypassPermission) {
        var hub = AetherServiceHub.forPlugin(owner);
        SharedVerdictCache cache = hub.engine(SharedVerdictCache.class, _ -> new SharedVerdictCache(System::currentTimeMillis));
        var service = new ProtectionService(owner, logger, bypassPermission, Bukkit::isOwnedByCurrentRegion,
                System::currentTimeMillis, true, cache, hub.host() != owner);
        hub.track(owner, service::invalidateCache);
        return service;
    }

    public static void clearSharedCache(AetherServiceHub hub) {
        SharedVerdictCache cache = hub.findEngine(SharedVerdictCache.class);
        if (cache != null) {
            cache.verdicts.invalidateAll();
        }
    }

    public ProtectionService(Logger logger, @Nullable String bypassPermission) {
        this(null, logger, bypassPermission);
    }

    public ProtectionService(@Nullable Plugin ownerPlugin, Logger logger, @Nullable String bypassPermission) {
        this(ownerPlugin, logger, bypassPermission, Bukkit::isOwnedByCurrentRegion, System::currentTimeMillis, true,
                new SharedVerdictCache(System::currentTimeMillis), false);
    }

    ProtectionService(
        @Nullable Plugin ownerPlugin,
        Logger logger,
        @Nullable String bypassPermission,
        Predicate<Location> regionOwnershipCheck,
        LongSupplier clockMillis
    ) {
        this(ownerPlugin, logger, bypassPermission, regionOwnershipCheck, clockMillis, false,
                new SharedVerdictCache(clockMillis), false);
    }

    private ProtectionService(
        @Nullable Plugin ownerPlugin,
        Logger logger,
        @Nullable String bypassPermission,
        Predicate<Location> regionOwnershipCheck,
        LongSupplier clockMillis,
        boolean cacheJitterEnabled,
        SharedVerdictCache cache,
        boolean shared
    ) {
        this.ownerPlugin = ownerPlugin;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.bypassPermission = bypassPermission;
        this.regionOwnershipCheck = Objects.requireNonNull(regionOwnershipCheck, "regionOwnershipCheck");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        this.cacheJitterEnabled = cacheJitterEnabled;
        this.verdictCache = cache.verdicts;
        this.shared = shared;
    }

    public void addProvider(ProtectionProvider provider) {
        if (provider != null && !providers.contains(provider)) {
            providers.add(provider);
            providerSnapshotExpiresAt = 0L;
            invalidateCache();
        }
    }

    public void removeProvider(ProtectionProvider provider) {
        if (provider != null && providers.remove(provider)) {
            providerSnapshotExpiresAt = 0L;
            invalidateCache();
        }
    }

    /**
     * Skips listeners owned by {@code pluginName} when dispatching synthetic probes.
     */
    public void excludePlugin(String pluginName) {
        if (pluginName != null && !pluginName.isBlank()) {
            excludedPluginNames.add(pluginName.toLowerCase(Locale.ROOT));
            filterEpoch.incrementAndGet();
            invalidateCache();
        }
    }

    /** Applies settings and invalidates cached verdicts and compiled listener filters. */
    public void configure(@Nullable ProtectionConfig next) {
        this.config = next != null ? next : ProtectionConfig.DEFAULT;
        compileIgnoredWorlds(this.config.ignoredWorlds());
        compileIgnoreRules(this.config.ignoredListeners());
        for (String pluginName : this.config.excludedPlugins()) {
            excludePlugin(pluginName);
        }
        filterEpoch.incrementAndGet();
        providerSnapshotExpiresAt = 0L;
        invalidateCache();
        ProtectionConfig active = this.config;
        logger.info(String.format(
            "Protection check: %s (mode=%s, policy=%s, cache=%ds, ignoredWorlds=%d, ignoredListeners=%d, reportCulprit=%s)",
            active.enabled() ? "ENABLED" : "DISABLED",
            active.probeMode(),
            active.probePolicy(),
            active.cacheSeconds(),
            active.ignoredWorlds().size(),
            active.ignoredListeners().size(),
            active.reportCulprit()
        ));
    }

    public ProtectionConfig config() {
        return config;
    }

    private void compileIgnoredWorlds(@Nullable List<String> worlds) {
        if (worlds == null || worlds.isEmpty()) {
            this.ignoredWorldSet = Set.of();
            return;
        }
        Set<String> normalized = new HashSet<>(worlds.size());
        for (String world : worlds) {
            if (world != null && !world.isBlank()) {
                normalized.add(world.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.ignoredWorldSet = Set.copyOf(normalized);
    }

    private void compileIgnoreRules(@Nullable List<String> rules) {
        List<String> prefixes = new ArrayList<>();
        Set<String> plugins = new HashSet<>();
        List<Pattern> patterns = new ArrayList<>();
        if (rules != null) {
            for (String raw : rules) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String rule = raw.trim();
                if (rule.startsWith("regex:")) {
                    try {
                        patterns.add(Pattern.compile(rule.substring("regex:".length())));
                    } catch (RuntimeException ex) {
                        logger.warn("Invalid protection probe ignore pattern: " + rule);
                    }
                } else if (rule.startsWith("@")) {
                    plugins.add(rule.substring(1).toLowerCase(Locale.ROOT));
                } else {
                    prefixes.add(rule);
                }
            }
        }
        this.ignoredClassPrefixes = List.copyOf(prefixes);
        this.ignoredPluginNames = Set.copyOf(plugins);
        this.ignoredPatterns = List.copyOf(patterns);
    }

    // ------------------------------------------------------------------ public online checks

    public Verdict check(
        ProtectionAction action,
        @Nullable Player player,
        @Nullable Block block,
        @Nullable BlockFace face
    ) {
        if (action == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-action", null, "null-action");
        }
        return switch (action) {
            case PLACE -> canPlaceDetailed(player, block, block != null ? block.getLocation() : null);
            case BREAK -> canBreakDetailed(player, block);
            case OPEN_CONTAINER -> canOpenContainerDetailed(player, block, face);
            case INTERACT -> canInteractAtDetailed(player, block != null ? block.getLocation() : null);
            case CREATE_SHOP -> canCreateShopDetailed(player, block);
            case TRADE_SHOP -> canTradeShopDetailed(player, block);
        };
    }

    public boolean canCreateShop(@Nullable Player player, @Nullable Block block) {
        return canCreateShopDetailed(player, block).allowed();
    }

    public Verdict canCreateShopDetailed(@Nullable Player player, @Nullable Block block) {
        if (player == null || block == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        World world = block.getWorld();
        Verdict precheck = precheck(player, block, world);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = new CacheKey(cacheScope, ProtectionAction.CREATE_SHOP, player.getUniqueId(),
                world.getName(), block.getX(), block.getY(), block.getZ(), false, null);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Location loc = block.getLocation();
        Verdict providerOutcome = evaluateProviders(ProtectionAction.CREATE_SHOP, player, loc);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }
        Verdict fallback = breakProbe(player, block, ProtectionAction.CREATE_SHOP, loc);
        rememberVerdict(cacheKey, fallback);
        return fallback;
    }

    public boolean canTradeShop(@Nullable Player player, @Nullable Block block) {
        return canTradeShopDetailed(player, block).allowed();
    }

    public Verdict canTradeShopDetailed(@Nullable Player player, @Nullable Block block) {
        if (player == null || block == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        World world = block.getWorld();
        Verdict precheck = precheck(player, block, world);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = new CacheKey(cacheScope, ProtectionAction.TRADE_SHOP, player.getUniqueId(),
                world.getName(), block.getX(), block.getY(), block.getZ(), false, null);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Location loc = block.getLocation();
        Verdict providerOutcome = evaluateProviders(ProtectionAction.TRADE_SHOP, player, loc);
        Verdict verdict = providerOutcome != null ? providerOutcome : Verdict.allow(VerdictSource.PROVIDER);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    public boolean canPlace(@Nullable Player player, @Nullable Block placedBlock, @Nullable Location location) {
        return canPlaceDetailed(player, placedBlock, location).allowed();
    }

    public Verdict canPlaceDetailed(@Nullable Player player, @Nullable Block placedBlock, @Nullable Location location) {
        if (player == null || location == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        Verdict precheck = precheck(player, location);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = cacheKey(ProtectionAction.PLACE, player.getUniqueId(), location, false);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Verdict providerOutcome = evaluateProviders(ProtectionAction.PLACE, player, location);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }

        Block target = placedBlock != null ? placedBlock : location.getBlock();
        Block against = resolveAgainstBlock(target);
        ProtectionProbeEvent.Place probe = new ProtectionProbeEvent.Place(
            target,
            safeBlockState(target),
            against,
            emptyItemOrNull(),
            player,
            true,
            EquipmentSlot.HAND
        );
        Verdict verdict = executeProbe(probe, ProtectionAction.PLACE, player, location);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    public boolean canBreak(@Nullable Player player, @Nullable Block block) {
        return canBreakDetailed(player, block).allowed();
    }

    public Verdict canBreakDetailed(@Nullable Player player, @Nullable Block block) {
        if (player == null || block == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        World world = block.getWorld();
        Verdict precheck = precheck(player, block, world);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = new CacheKey(cacheScope, ProtectionAction.BREAK, player.getUniqueId(),
                world.getName(), block.getX(), block.getY(), block.getZ(), false, null);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Location loc = block.getLocation();
        Verdict providerOutcome = evaluateProviders(ProtectionAction.BREAK, player, loc);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }

        Verdict verdict = breakProbe(player, block, ProtectionAction.BREAK, loc);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    public boolean canOpenContainer(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        return canOpenContainerDetailed(player, block, face).allowed();
    }

    public Verdict canOpenContainerDetailed(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        if (player == null || block == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        World world = block.getWorld();
        Verdict precheck = precheck(player, block, world);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = new CacheKey(cacheScope, ProtectionAction.OPEN_CONTAINER, player.getUniqueId(),
                world.getName(), block.getX(), block.getY(), block.getZ(), false, face == null ? BlockFace.UP : face);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Location loc = block.getLocation();
        Verdict providerOutcome = evaluateProviders(ProtectionAction.OPEN_CONTAINER, player, loc);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }

        Verdict verdict = probeContainer(player, block, face != null ? face : BlockFace.UP, loc);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    public boolean canInteractAt(@Nullable Player player, @Nullable Location location) {
        return canInteractAtDetailed(player, location).allowed();
    }

    public Verdict canInteractAtDetailed(@Nullable Player player, @Nullable Location location) {
        if (player == null || location == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        Verdict precheck = precheck(player, location);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = cacheKey(ProtectionAction.INTERACT, player.getUniqueId(), location, false);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Verdict providerOutcome = evaluateProviders(ProtectionAction.INTERACT, player, location);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }

        Block block = location.getBlock();
        Verdict verdict = interactProbe(player, block, BlockFace.UP, ProtectionAction.INTERACT, location);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    // ------------------------------------------------------------------ public offline checks

    /**
     * Evaluates an automated action for an offline player UUID against all active
     * {@link ProtectionProvider}s without dispatching synthetic Bukkit events.
     */
    public Verdict checkOffline(
        ProtectionAction action,
        @Nullable UUID playerId,
        @Nullable Location location
    ) {
        if (action == null || playerId == null || location == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        if (!enabledFor(location)) {
            return Verdict.allow(VerdictSource.DISABLED);
        }
        Verdict locality = checkLocality(location);
        if (locality != null) {
            return locality;
        }
        CacheKey cacheKey = cacheKey(action, playerId, location, true);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Verdict outcome = evaluateProvidersOffline(action, playerId, location);
        Verdict finalVerdict = outcome != null ? outcome : Verdict.allow(VerdictSource.PROVIDER);
        rememberVerdict(cacheKey, finalVerdict);
        return finalVerdict;
    }

    public boolean canPlaceOffline(@Nullable UUID playerId, @Nullable Location location) {
        return checkOffline(ProtectionAction.PLACE, playerId, location).allowed();
    }

    public boolean canBreakOffline(@Nullable UUID playerId, @Nullable Location location) {
        return checkOffline(ProtectionAction.BREAK, playerId, location).allowed();
    }

    public boolean canOpenContainerOffline(@Nullable UUID playerId, @Nullable Location location) {
        return checkOffline(ProtectionAction.OPEN_CONTAINER, playerId, location).allowed();
    }

    public boolean canInteractOffline(@Nullable UUID playerId, @Nullable Location location) {
        return checkOffline(ProtectionAction.INTERACT, playerId, location).allowed();
    }

    // ------------------------------------------------------------------ internals

    private @Nullable Verdict precheck(Player player, Location loc) {
        if (!enabledFor(loc)) {
            return Verdict.allow(VerdictSource.DISABLED);
        }
        if (bypasses(player)) {
            return Verdict.allow(VerdictSource.BYPASS);
        }
        return checkLocality(loc);
    }

    private @Nullable Verdict precheck(Player player, Block block, World world) {
        if (!cacheJitterEnabled) {
            return precheck(player, block.getLocation());
        }
        if (!enabledFor(world)) {
            return Verdict.allow(VerdictSource.DISABLED);
        }
        if (bypasses(player)) {
            return Verdict.allow(VerdictSource.BYPASS);
        }
        int chunkX = block.getX() >> 4;
        int chunkZ = block.getZ() >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            return Verdict.deny(VerdictSource.GUARD, "chunk-not-loaded", null, "chunk-not-loaded");
        }
        return Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ) ? null
                : Verdict.deny(VerdictSource.GUARD, "foreign-region", null, "foreign-region");
    }

    private @Nullable Verdict checkLocality(Location loc) {
        if (loc.getWorld() == null) {
            return Verdict.deny(VerdictSource.GUARD, "world-null", null, "world-null");
        }
        if (!loc.isChunkLoaded()) {
            return Verdict.deny(VerdictSource.GUARD, "chunk-not-loaded", null, "chunk-not-loaded");
        }
        if (!regionOwnershipCheck.test(loc)) {
            return Verdict.deny(VerdictSource.GUARD, "foreign-region", null, "foreign-region");
        }
        return null;
    }

    private Verdict probeContainer(Player player, Block block, BlockFace face, Location loc) {
        ProbeMode mode = config.probeMode();
        return switch (mode) {
            case BREAK -> breakProbe(player, block, ProtectionAction.OPEN_CONTAINER, loc);
            case INTERACT -> interactProbe(player, block, face, ProtectionAction.OPEN_CONTAINER, loc);
            case BOTH -> combine(
                breakProbe(player, block, ProtectionAction.OPEN_CONTAINER, loc),
                interactProbe(player, block, face, ProtectionAction.OPEN_CONTAINER, loc)
            );
        };
    }

    Verdict combine(Verdict breakVerdict, Verdict interactVerdict) {
        ProbePolicy policy = config.probePolicy();
        if (policy == ProbePolicy.ALL_ALLOW) {
            if (!breakVerdict.allowed()) {
                return breakVerdict;
            }
            return interactVerdict;
        }
        if (breakVerdict.allowed() || interactVerdict.allowed()) {
            return Verdict.allow(VerdictSource.PROBE);
        }
        return breakVerdict.culprit() != null ? breakVerdict : interactVerdict;
    }

    private Verdict breakProbe(Player player, Block block, ProtectionAction action, Location loc) {
        ProtectionProbeEvent.Break probe = new ProtectionProbeEvent.Break(block, player, action);
        return executeProbe(probe, action, player, loc);
    }

    private Verdict interactProbe(
        Player player,
        Block block,
        BlockFace face,
        ProtectionAction action,
        Location loc
    ) {
        ProtectionProbeEvent.Interact probe = new ProtectionProbeEvent.Interact(
            player,
            Action.RIGHT_CLICK_BLOCK,
            emptyItemOrNull(),
            block,
            face,
            EquipmentSlot.HAND,
            action
        );
        return executeProbe(probe, action, player, loc);
    }

    private static @Nullable ItemStack emptyItemOrNull() {
        try {
            return Bukkit.getServer() != null ? ItemStack.empty() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static BlockState safeBlockState(Block target) {
        return target.getState(false);
    }

    private static Block resolveAgainstBlock(Block target) {
        World world = target.getWorld();
        for (BlockFace face : PLACE_AGAINST_CANDIDATES) {
            int x = target.getX() + face.getModX();
            int y = target.getY() + face.getModY();
            int z = target.getZ() + face.getModZ();
            if (y >= world.getMinHeight() && y < world.getMaxHeight()
                    && Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4)
                    && world.isChunkLoaded(x >> 4, z >> 4) && !world.getType(x, y, z).isAir()) {
                return target.getRelative(face);
            }
        }
        return target.getRelative(BlockFace.DOWN);
    }

    private boolean bypasses(Player player) {
        return bypassPermission != null && player.hasPermission(bypassPermission);
    }

    private @Nullable Verdict evaluateProviders(ProtectionAction action, Player player, Location loc) {
        List<ProtectionProvider> active = activeProviders();
        if (active.isEmpty()) {
            return null;
        }
        boolean explicitAllow = false;
        for (int i = 0, size = active.size(); i < size; i++) {
            ProtectionProvider provider = active.get(i);
            ProviderDecision decision;
            try {
                decision = provider.check(action, player, loc);
            } catch (Throwable ex) {
                logger.warn("ProtectionProvider error in " + provider.name() + " for " + action, ex);
                continue;
            }
            if (decision == ProviderDecision.DENY) {
                Verdict denied = Verdict.deny(
                    VerdictSource.PROVIDER,
                    provider.name(),
                    provider.getClass().getName(),
                    "provider-denied"
                );
                logDenial(action, loc, denied);
                return denied;
            }
            if (decision == ProviderDecision.ALLOW) {
                explicitAllow = true;
            }
        }
        return explicitAllow ? Verdict.allow(VerdictSource.PROVIDER) : null;
    }

    private @Nullable Verdict evaluateProvidersOffline(ProtectionAction action, UUID playerId, Location loc) {
        List<ProtectionProvider> active = activeProviders();
        if (active.isEmpty()) {
            return null;
        }
        boolean explicitAllow = false;
        for (int i = 0, size = active.size(); i < size; i++) {
            ProtectionProvider provider = active.get(i);
            ProviderDecision decision;
            try {
                decision = provider.checkOffline(action, playerId, loc);
            } catch (Throwable ex) {
                logger.warn("ProtectionProvider offline error in " + provider.name() + " for " + action, ex);
                continue;
            }
            if (decision == ProviderDecision.DENY) {
                Verdict denied = Verdict.deny(
                    VerdictSource.PROVIDER,
                    provider.name(),
                    provider.getClass().getName(),
                    "provider-offline-denied"
                );
                logDenial(action, loc, denied);
                return denied;
            }
            if (decision == ProviderDecision.ALLOW) {
                explicitAllow = true;
            }
        }
        return explicitAllow ? Verdict.allow(VerdictSource.PROVIDER) : null;
    }

    private List<ProtectionProvider> activeProviders() {
        long now = clockMillis.getAsLong();
        if (now < providerSnapshotExpiresAt) {
            return providerSnapshot;
        }
        List<ProtectionProvider> combined = new ArrayList<>(providers);
        Set<Object> seenRaw = Collections.newSetFromMap(new IdentityHashMap<>());
        seenRaw.addAll(providers);
        try {
            Server server = Bukkit.getServer();
            if (server != null) {
                ServicesManager sm = server.getServicesManager();
                if (sm != null) {
                    collectProvidersFromServicesManager(sm, combined, seenRaw);
                }
            }
        } catch (Throwable ignored) {
        }
        List<ProtectionProvider> frozen = combined.isEmpty() ? List.of() : List.copyOf(combined);
        this.providerSnapshot = frozen;
        this.providerSnapshotExpiresAt = now + SERVICES_REFRESH_MS;
        return frozen;
    }

    static void collectProvidersFromServicesManager(
        ServicesManager services, List<ProtectionProvider> target, Set<Object> seen
    ) {
        for (var registration : services.getRegistrations(ProtectionProvider.class)) {
            var provider = registration.getProvider();
            if (seen.add(provider)) {
                target.add(provider);
            }
        }
    }

    private boolean enabledFor(@Nullable Location loc) {
        return enabledFor(loc == null ? null : loc.getWorld());
    }

    private boolean enabledFor(@Nullable World world) {
        ProtectionConfig current = config;
        if (!current.enabled()) {
            return false;
        }
        if (world == null) {
            return false;
        }
        Set<String> worlds = ignoredWorldSet;
        if (worlds.isEmpty()) {
            return true;
        }
        return !worlds.contains(world.getName().toLowerCase(Locale.ROOT));
    }

    private Verdict executeProbe(Event event, ProtectionAction action, Player player, Location loc) {
        ProbeFrame frame = new ProbeFrame();
        if (!probeFrame.isBound()) {
            ScopedValue.where(probeFrame, frame).run(() -> dispatchPreMonitorProbe(event, action, player, loc));
        }
        if (!isEventDenied(event)) {
            return Verdict.allow(VerdictSource.PROBE);
        }
        ProbeDenial denial = config.reportCulprit() ? frame.denial : null;
        String culprit = denial != null ? denial.pluginName() : null;
        String listenerClass = denial != null ? denial.listenerClass() : null;
        String reason = denial != null ? denial.reason() : denialReason(event);
        Verdict verdict = Verdict.deny(VerdictSource.PROBE, culprit, listenerClass, reason);
        logDenial(action, loc, verdict);
        return verdict;
    }

    private void logDenial(ProtectionAction action, Location loc, Verdict verdict) {
        if (!config.logDenials()) {
            return;
        }
        String desc = verdict.describeCulprit();
        if (desc == null) {
            return;
        }
        String world = loc.getWorld() != null ? loc.getWorld().getName() : "?";
        logger.info("[protect] " + action + " denied by " + desc
            + " at " + world + " " + loc.getBlockX() + "," + loc.getBlockY() + "," + loc.getBlockZ());
    }

    private void dispatchPreMonitorProbe(Event event, ProtectionAction action, Player player, Location loc) {
        boolean hasLifecycleListeners =
            ProtectionProbeCheckEvent.getHandlerList().getRegisteredListeners().length > 0;
        try {
            if (hasLifecycleListeners) {
                dispatchLifecycleEvent(new ProtectionProbeCheckEvent(
                    player, loc, action, ProtectionProbeCheckEvent.Phase.BEGIN, event));
            }
            dispatchProbeListeners(filteredListeners(event.getHandlers()), event);
        } finally {
            if (hasLifecycleListeners) {
                dispatchLifecycleEvent(new ProtectionProbeCheckEvent(
                    player, loc, action, ProtectionProbeCheckEvent.Phase.END, event));
            }
        }
    }

    private void dispatchLifecycleEvent(ProtectionProbeCheckEvent lifecycleEvent) {
        RegisteredListener[] listeners = ProtectionProbeCheckEvent.getHandlerList().getRegisteredListeners();
        for (RegisteredListener registered : listeners) {
            Plugin listenerPlugin = registered.getPlugin();
            if (listenerPlugin == null || !listenerPlugin.isEnabled()) {
                continue;
            }
            try {
                registered.callEvent(lifecycleEvent);
            } catch (Throwable ex) {
                logger.warn("ProtectionProbeCheckEvent error in " + listenerPlugin.getName(), ex);
            }
        }
    }

    RegisteredListener[] filteredListeners(HandlerList handlerList) {
        RegisteredListener[] raw = handlerList.getRegisteredListeners();
        long epoch = filterEpoch.get();
        FilteredListeners cached = listenerCache.get(handlerList);
        if (cached != null && cached.rawRef() == raw && cached.epoch() == epoch) {
            return cached.filtered();
        }
        List<RegisteredListener> kept = new ArrayList<>(raw.length);
        for (RegisteredListener registered : raw) {
            Plugin listenerPlugin = registered.getPlugin();
            if (listenerPlugin == null) {
                continue;
            }
            if (registered.getPriority() == EventPriority.MONITOR) {
                continue;
            }
            if (isExcludedProbeListener(ownerPlugin, listenerPlugin)) {
                continue;
            }
            if (isIgnoredListener(listenerPlugin, registered)) {
                continue;
            }
            kept.add(registered);
        }
        RegisteredListener[] filtered = kept.toArray(RegisteredListener[]::new);
        listenerCache.put(handlerList, new FilteredListeners(raw, epoch, filtered));
        return filtered;
    }

    void dispatchProbeListeners(RegisteredListener[] listeners, Event event) {
        for (RegisteredListener registered : listeners) {
            Plugin listenerPlugin = registered.getPlugin();
            if (listenerPlugin == null || !listenerPlugin.isEnabled()) {
                continue;
            }
            boolean wasDenied = isEventDenied(event);
            if (wasDenied && registered.isIgnoringCancelled()) {
                continue;
            }
            try {
                registered.callEvent(event);
            } catch (Throwable ex) {
                String listenerClass = registered.getListener() != null
                        ? registered.getListener().getClass().getName()
                        : "";
                logger.warn("Protection probe error in " + listenerPlugin.getName()
                        + (listenerClass.isEmpty() ? "" : " (" + listenerClass + ")")
                        + " for " + event.getEventName(),
                    ex
                );
            }
            if (!wasDenied && isEventDenied(event) && probeFrame.isBound() && probeFrame.get().denial == null) {
                String listenerClass = registered.getListener() != null
                        ? registered.getListener().getClass().getName()
                        : null;
                probeFrame.get().denial = new ProbeDenial(
                    listenerPlugin.getName(),
                    listenerClass,
                    denialReason(event)
                );
            }
        }
    }

    static boolean isEventDenied(Event event) {
        if (event instanceof PlayerInteractEvent interact) {
            return interact.useInteractedBlock() == Event.Result.DENY || interact.useItemInHand() == Event.Result.DENY;
        }
        return event instanceof Cancellable c && c.isCancelled();
    }

    private static String denialReason(Event event) {
        if (event instanceof PlayerInteractEvent interact
            && interact.useInteractedBlock() == Event.Result.DENY) {
            return "useInteractedBlock=DENY";
        }
        return "cancelled";
    }

    boolean isIgnoredListener(Plugin listenerPlugin, RegisteredListener registered) {
        if (!ignoredPluginNames.isEmpty()
            && ignoredPluginNames.contains(listenerPlugin.getName().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (ignoredClassPrefixes.isEmpty() && ignoredPatterns.isEmpty()) {
            return false;
        }
        String listenerClass = registered.getListener() != null
            ? registered.getListener().getClass().getName()
            : "";
        for (int i = 0, size = ignoredClassPrefixes.size(); i < size; i++) {
            if (listenerClass.startsWith(ignoredClassPrefixes.get(i))) {
                return true;
            }
        }
        for (int i = 0, size = ignoredPatterns.size(); i < size; i++) {
            if (ignoredPatterns.get(i).matcher(listenerClass).find()) {
                return true;
            }
        }
        return false;
    }

    private record ProbeDenial(String pluginName, @Nullable String listenerClass, String reason) {
    }

    private record FilteredListeners(RegisteredListener[] rawRef, long epoch, RegisteredListener[] filtered) {
    }

    // ------------------------------------------------------------------ cache

    private record CacheKey(
        Object scope,
        ProtectionAction action,
        UUID playerId,
        String world,
        int x,
        int y,
        int z,
        boolean offline,
        @Nullable BlockFace face
    ) {
    }

    private record CachedVerdict(Verdict verdict, long ttlMs) {
    }

    private CacheKey cacheKey(ProtectionAction action, UUID playerId, Location loc, boolean offline) {
        String worldName = loc.getWorld() != null ? loc.getWorld().getName() : "";
        return new CacheKey(cacheScope, action, playerId, worldName, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), offline, null);
    }

    private @Nullable Verdict cachedVerdict(CacheKey key) {
        int ttl = config.cacheSeconds();
        if (ttl <= 0) {
            return null;
        }
        CachedVerdict entry = verdictCache.getIfPresent(key);
        return entry != null ? entry.verdict() : null;
    }

    private void rememberVerdict(CacheKey key, Verdict verdict) {
        int ttl = config.cacheSeconds();
        if (ttl <= 0) {
            return;
        }
        long ttlMs = computeTtlMillis(ttl);
        verdictCache.put(key, new CachedVerdict(verdict, ttlMs));
    }

    private long computeTtlMillis(int ttlSeconds) {
        long baseMs = ttlSeconds * 1000L;
        if (!cacheJitterEnabled || ttlSeconds < 5) {
            return baseMs;
        }
        long spread = baseMs / 10L;
        long jitter = ThreadLocalRandom.current().nextLong(-spread, spread + 1L);
        return Math.max(1000L, baseMs + jitter);
    }

    public void invalidateCache() {
        verdictCache.asMap().keySet().removeIf(key -> key.scope() == cacheScope);
    }

    public void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId == null) {
            return;
        }
        verdictCache.asMap().keySet().removeIf(key -> playerId.equals(key.playerId()));
    }

    public void invalidateLocation(@Nullable Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return;
        }
        String worldName = loc.getWorld().getName();
        int x = loc.getBlockX();
        int y = loc.getBlockY();
        int z = loc.getBlockZ();
        verdictCache.asMap().keySet().removeIf(
            key -> key.x() == x && key.y() == y && key.z() == z && worldName.equals(key.world())
        );
    }

    int cacheSize() {
        verdictCache.cleanUp();
        return (int) verdictCache.asMap().keySet().stream().filter(key -> key.scope() == cacheScope).count();
    }

    public boolean isExcludedProbeListener(@Nullable Plugin ownerPlugin, Plugin listenerPlugin) {
        if (ownerPlugin != null && listenerPlugin == ownerPlugin) {
            return true;
        }
        if (this.ownerPlugin != null && listenerPlugin == this.ownerPlugin) {
            return true;
        }
        return excludedPluginNames.contains(listenerPlugin.getName().toLowerCase(Locale.ROOT));
    }
}
