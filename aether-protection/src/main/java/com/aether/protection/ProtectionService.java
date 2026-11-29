package com.aether.protection;

import org.bukkit.Bukkit;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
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
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Universal zero-cooperation protection bridge for Paper and Folia plugins.
 * <p>
 * Authorisation is resolved in two layers:
 * <ol>
 *   <li>Explicit {@link ProtectionProvider} SPI instances (registered directly or discovered via
 *       Bukkit's {@link ServicesManager}) using tri-state {@link ProviderDecision} arbitration.</li>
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
    private final ThreadLocal<Boolean> probing = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private final ThreadLocal<ProbeDenial> probeDenial = new ThreadLocal<>();

    /** Unified verdict cache keyed by structured CacheKey (zero String concatenation). */
    private final ConcurrentHashMap<CacheKey, CachedVerdict> verdictCache = new ConcurrentHashMap<>();
    private final AtomicBoolean evicting = new AtomicBoolean(false);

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

    public ProtectionService(Logger logger, @Nullable String bypassPermission) {
        this(null, logger, bypassPermission);
    }

    public ProtectionService(@Nullable Plugin ownerPlugin, Logger logger, @Nullable String bypassPermission) {
        this(ownerPlugin, logger, bypassPermission, Bukkit::isOwnedByCurrentRegion, System::currentTimeMillis, true);
    }

    ProtectionService(
        @Nullable Plugin ownerPlugin,
        Logger logger,
        @Nullable String bypassPermission,
        Predicate<Location> regionOwnershipCheck,
        LongSupplier clockMillis
    ) {
        this(ownerPlugin, logger, bypassPermission, regionOwnershipCheck, clockMillis, false);
    }

    private ProtectionService(
        @Nullable Plugin ownerPlugin,
        Logger logger,
        @Nullable String bypassPermission,
        Predicate<Location> regionOwnershipCheck,
        LongSupplier clockMillis,
        boolean cacheJitterEnabled
    ) {
        this.ownerPlugin = ownerPlugin;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.bypassPermission = bypassPermission;
        this.regionOwnershipCheck = Objects.requireNonNull(regionOwnershipCheck, "regionOwnershipCheck");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        this.cacheJitterEnabled = cacheJitterEnabled;
    }

    public void addProvider(ProtectionProvider provider) {
        if (provider != null && !providers.contains(provider)) {
            providers.add(provider);
            providerSnapshotExpiresAt = 0L;
            verdictCache.clear();
        }
    }

    public void removeProvider(ProtectionProvider provider) {
        if (provider != null && providers.remove(provider)) {
            providerSnapshotExpiresAt = 0L;
            verdictCache.clear();
        }
    }

    /**
     * Skips listeners owned by {@code pluginName} when dispatching synthetic probes.
     * Hosts register their own integrations here instead of the library hard-coding them.
     */
    public void excludePlugin(String pluginName) {
        if (pluginName != null && !pluginName.isBlank()) {
            excludedPluginNames.add(pluginName.toLowerCase(Locale.ROOT));
            filterEpoch.incrementAndGet();
            verdictCache.clear();
        }
    }

    /** Applies settings and invalidates cached verdicts and compiled listener filters. */
    public void configure(@Nullable ProtectionConfig next) {
        this.config = next != null ? next : ProtectionConfig.DEFAULT;
        compileIgnoredWorlds(this.config.ignoredWorlds());
        compileIgnoreRules(this.config.ignoredListeners());
        filterEpoch.incrementAndGet();
        providerSnapshotExpiresAt = 0L;
        verdictCache.clear();
        // Protection silently disabled is the failure mode that matters most, so log the effective values.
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
                        logger.warning("Invalid protection probe ignore pattern: " + rule);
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

    // ------------------------------------------------------------------ public checks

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
        };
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
        CacheKey cacheKey = cacheKey(ProtectionAction.PLACE, player, location);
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
        Location loc = block.getLocation();
        Verdict precheck = precheck(player, loc);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = cacheKey(ProtectionAction.BREAK, player, loc);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
        Verdict providerOutcome = evaluateProviders(ProtectionAction.BREAK, player, loc);
        if (providerOutcome != null) {
            rememberVerdict(cacheKey, providerOutcome);
            return providerOutcome;
        }

        Verdict verdict = breakProbe(player, block, ProtectionAction.BREAK, loc);
        rememberVerdict(cacheKey, verdict);
        return verdict;
    }

    /**
     * Whether the player may use this container. Defaults to a break probe: "may this player modify
     * this position" is the question protection plugins actually answer, while {@link ProbeMode#INTERACT}
     * and {@link ProbeMode#BOTH} support container-trust setups.
     */
    public boolean canOpenContainer(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        return canOpenContainerDetailed(player, block, face).allowed();
    }

    public Verdict canOpenContainerDetailed(@Nullable Player player, @Nullable Block block, @Nullable BlockFace face) {
        if (player == null || block == null) {
            return Verdict.deny(VerdictSource.INVALID_ARG, "null-argument", null, "null-argument");
        }
        Location loc = block.getLocation();
        Verdict precheck = precheck(player, loc);
        if (precheck != null) {
            return precheck;
        }
        CacheKey cacheKey = cacheKey(ProtectionAction.OPEN_CONTAINER, player, loc);
        Verdict cached = cachedVerdict(cacheKey);
        if (cached != null) {
            return cached;
        }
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
        CacheKey cacheKey = cacheKey(ProtectionAction.INTERACT, player, location);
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

    /** Combines BREAK / INTERACT verdicts according to the configured probe mode. */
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
        // ANY_ALLOW (default): allow unless both probes deny.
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

    /** Uses Paper's zero-snapshot getState(false) to avoid copying TileEntity NBT/inventories. */
    private static BlockState safeBlockState(Block target) {
        try {
            return target.getState(false);
        } catch (NoSuchMethodError | UnsupportedOperationException ignored) {
            return target.getState();
        }
    }

    private static Block resolveAgainstBlock(Block target) {
        for (BlockFace face : PLACE_AGAINST_CANDIDATES) {
            Block rel = target.getRelative(face);
            if (!rel.getType().isAir()) {
                return rel;
            }
        }
        return target.getRelative(BlockFace.DOWN);
    }

    /** Bypass permission is optional: hosts that do not expose one pass {@code null}. */
    private boolean bypasses(Player player) {
        return bypassPermission != null && player.hasPermission(bypassPermission);
    }

    /**
     * Evaluates registered and ServicesManager-discovered providers with tri-state semantics.
     * Explicit {@link ProviderDecision#DENY} wins immediately; explicit {@link ProviderDecision#ALLOW}
     * short-circuits synthetic probes if no other provider denies; {@link ProviderDecision#ABSTAIN}
     * defers to remaining providers and synthetic probes.
     */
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
                logger.log(Level.WARNING, "ProtectionProvider error in " + provider.name() + " for " + action, ex);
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

    private List<ProtectionProvider> activeProviders() {
        long now = clockMillis.getAsLong();
        if (now < providerSnapshotExpiresAt) {
            return providerSnapshot;
        }
        List<ProtectionProvider> combined = new ArrayList<>(providers);
        try {
            Server server = Bukkit.getServer();
            if (server != null) {
                ServicesManager sm = server.getServicesManager();
                if (sm != null) {
                    Collection<RegisteredServiceProvider<ProtectionProvider>> regs =
                        sm.getRegistrations(ProtectionProvider.class);
                    for (RegisteredServiceProvider<ProtectionProvider> reg : regs) {
                        ProtectionProvider p = reg.getProvider();
                        if (p != null && !combined.contains(p)) {
                            combined.add(p);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Safe fallback when running outside a full Bukkit server (e.g. unit tests).
        }
        List<ProtectionProvider> frozen = combined.isEmpty() ? List.of() : List.copyOf(combined);
        this.providerSnapshot = frozen;
        this.providerSnapshotExpiresAt = now + SERVICES_REFRESH_MS;
        return frozen;
    }

    private boolean enabledFor(@Nullable Location loc) {
        ProtectionConfig current = config;
        if (!current.enabled()) {
            return false;
        }
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        Set<String> worlds = ignoredWorldSet;
        if (worlds.isEmpty()) {
            return true;
        }
        return !worlds.contains(loc.getWorld().getName().toLowerCase(Locale.ROOT));
    }

    private Verdict executeProbe(Event event, ProtectionAction action, Player player, Location loc) {
        dispatchPreMonitorProbe(event, action, player, loc);
        if (!isEventDenied(event)) {
            return Verdict.allow(VerdictSource.PROBE);
        }
        ProbeDenial denial = config.reportCulprit() ? probeDenial.get() : null;
        String culprit = denial != null ? denial.pluginName() : null;
        String listenerClass = denial != null ? denial.listenerClass() : null;
        String reason = denial != null ? denial.reason() : denialReason(event);
        Verdict verdict = Verdict.deny(VerdictSource.PROBE, culprit, listenerClass, reason);
        logDenial(action, loc, verdict);
        return verdict;
    }

    private void logDenial(ProtectionAction action, Location loc, Verdict verdict) {
        if (!config.reportCulprit()) {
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
        if (Boolean.TRUE.equals(probing.get())) {
            return;
        }
        probing.set(Boolean.TRUE);
        probeDenial.remove();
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
            probing.remove();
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
                logger.log(
                    Level.WARNING,
                    "ProtectionProbeCheckEvent error in " + listenerPlugin.getName(),
                    ex
                );
            }
        }
    }

    /**
     * Returns a cached, pre-filtered {@link RegisteredListener} array for the given {@link HandlerList}.
     * Rebuilds automatically whenever Bukkit re-bakes the HandlerList or when ignore/exclude rules change.
     */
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

    /**
     * Dispatches a synthetic event through pre-filtered non-MONITOR listeners, recording the first
     * plugin + listener class that denies the event (including {@link PlayerInteractEvent#useInteractedBlock()}
     * set to {@link Event.Result#DENY}).
     */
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
            String listenerClass = registered.getListener() != null
                ? registered.getListener().getClass().getName()
                : "";
            try {
                registered.callEvent(event);
            } catch (Throwable ex) {
                logger.log(
                    Level.WARNING,
                    "Protection probe error in " + listenerPlugin.getName()
                        + (listenerClass.isEmpty() ? "" : " (" + listenerClass + ")")
                        + " for " + event.getEventName(),
                    ex
                );
            }
            if (!wasDenied && isEventDenied(event) && probeDenial.get() == null) {
                probeDenial.set(new ProbeDenial(
                    listenerPlugin.getName(),
                    listenerClass.isEmpty() ? null : listenerClass,
                    denialReason(event)
                ));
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
        ProtectionAction action,
        UUID playerId,
        String world,
        int x,
        int y,
        int z
    ) {
    }

    private record CachedVerdict(Verdict verdict, long expiresAt, long cachedAt) {
    }

    private static CacheKey cacheKey(ProtectionAction action, Player player, Location loc) {
        String worldName = loc.getWorld() != null ? loc.getWorld().getName() : "";
        return new CacheKey(action, player.getUniqueId(), worldName, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    private @Nullable Verdict cachedVerdict(CacheKey key) {
        int ttl = config.cacheSeconds();
        if (ttl <= 0) {
            return null;
        }
        CachedVerdict entry = verdictCache.get(key);
        if (entry == null) {
            return null;
        }
        if (clockMillis.getAsLong() > entry.expiresAt()) {
            verdictCache.remove(key, entry);
            return null;
        }
        return entry.verdict();
    }

    private void rememberVerdict(CacheKey key, Verdict verdict) {
        int ttl = config.cacheSeconds();
        if (ttl <= 0) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (verdictCache.size() >= MAX_CACHE_ENTRIES) {
            evictCacheEntries(now);
        }
        long ttlMs = computeTtlMillis(ttl);
        verdictCache.put(key, new CachedVerdict(verdict, now + ttlMs, now));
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

    private void evictCacheEntries(long now) {
        if (!evicting.compareAndSet(false, true)) {
            return;
        }
        try {
            verdictCache.entrySet().removeIf(e -> now > e.getValue().expiresAt());
            int overflow = verdictCache.size() - (MAX_CACHE_ENTRIES * 3 / 4);
            if (overflow <= 0) {
                return;
            }
            verdictCache.entrySet().stream()
                .sorted(Comparator.comparingLong(e -> e.getValue().cachedAt()))
                .limit(overflow)
                .map(Map.Entry::getKey)
                .toList()
                .forEach(verdictCache::remove);
        } finally {
            evicting.set(false);
        }
    }

    /** Clears all cached verdicts. Call on config reload or region/chest changes. */
    public void invalidateCache() {
        verdictCache.clear();
    }

    /** Clears cached verdicts for a specific player (e.g. on permission/trust/island change). */
    public void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId == null) {
            return;
        }
        verdictCache.keySet().removeIf(key -> playerId.equals(key.playerId()));
    }

    /** Clears cached verdicts for a specific block location across all players and actions. */
    public void invalidateLocation(@Nullable Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return;
        }
        String worldName = loc.getWorld().getName();
        int x = loc.getBlockX();
        int y = loc.getBlockY();
        int z = loc.getBlockZ();
        verdictCache.keySet().removeIf(
            key -> key.x() == x && key.y() == y && key.z() == z && worldName.equals(key.world())
        );
    }

    int cacheSize() {
        return verdictCache.size();
    }

    // ------------------------------------------------------------------ public probe helpers

    /** Listeners owned by the host plugin, or by a plugin excluded via {@link #excludePlugin}, never see probes. */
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