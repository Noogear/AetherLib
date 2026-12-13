package com.aether.advancement;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.advancement.config.AdvancementPack;
import com.aether.advancement.config.AdvancementValidator;
import com.aether.advancement.config.AdvancementValidator.Catalog;
import com.aether.advancement.config.AdvancementValidator.ObjectiveRef;
import com.aether.advancement.config.AdvancementValidator.ValidationOutcome;
import com.aether.advancement.config.DeclarativeAdvancementLoader.Settings;
import com.aether.advancement.delivery.DeliveryResult;
import com.aether.advancement.delivery.DeliveryRouter;
import com.aether.advancement.event.AdvancementCompleteEvent;
import com.aether.advancement.event.AdvancementFirstClearEvent;
import com.aether.advancement.event.AdvancementProgressEvent;
import com.aether.advancement.event.AdvancementResetEvent;
import com.aether.advancement.event.AdvancementTabCompleteEvent;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.advancement.model.AdvancementNodeDef.RewardScope;
import com.aether.advancement.model.AdvancementNodeDef.SoloPolicy;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.model.MemberLeavePolicy;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.advancement.model.ResetOptions;
import com.aether.advancement.model.TeamDisbandPolicy;
import com.aether.advancement.objective.InteractiveTriggerChannel;
import com.aether.advancement.objective.NearbyScanHook;
import com.aether.advancement.objective.ObjectiveMatcher;
import com.aether.advancement.objective.ObjectiveMode;
import com.aether.advancement.objective.ObjectiveRegistry;
import com.aether.advancement.objective.ObjectiveSpec;
import com.aether.advancement.objective.PapiObjective;
import com.aether.advancement.runtime.AdvancementSyncBridge;
import com.aether.advancement.runtime.OwnerIndexSnapshot;
import com.aether.advancement.scope.TeamPolicyRegistry;
import com.aether.advancement.storage.AdvancementStorage;
import com.aether.advancement.storage.AdvancementStorage.Claim;
import com.aether.advancement.storage.AdvancementStorage.Leaderboard;
import com.aether.advancement.storage.AdvancementStorage.Owner;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.advancement.storage.AdvancementStorage.TeamEntry;
import com.aether.advancement.storage.AdvancementStorage.TeamLeaderboard;
import com.aether.advancement.storage.RewardClaimService;
import com.aether.advancement.storage.SqlAdvancementStorage;
import com.aether.config.paper.MessageBundle;
import com.aether.database.AetherDatabase;
import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.packet.advancement.LKeyProjectionHub;
import com.aether.runtime.PaperRuntime;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderModuleBuilder;
import com.aether.trigger.TriggerService;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.builtin.RepetitiveChannel;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.bus.PlayerInterestIndex;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;

public final class AdvancementEngine implements AdvancementService, Listener, AutoCloseable {
    private static final boolean ECONOMY_PRESENT = isClassPresent("com.aether.economy.ledger.EconomyLedgerService");

    private record Definition(AdvancementPack pack, Settings settings) {}

    private record RefreshRequest(boolean toast, boolean projections) {
        RefreshRequest merge(RefreshRequest other) {
            return new RefreshRequest(toast || other.toast, projections || other.projections);
        }
    }

    private final Plugin host;
    private final @Nullable TriggerService triggers;
    private final TriggerBus bus;
    private final ScopeRegistry scopes;
    private final TriggerActionLibrary actionLibrary;
    private final AetherServiceHub hub;
    private final AetherScheduler scheduler;
    private final AdvancementStorage storage;
    private final DeliveryRouter delivery = new DeliveryRouter();
    private final RewardClaimService rewards;
    private final @Nullable AdvancementSyncBridge bridge;
    private final @Nullable MessageBundle messages;
    private final @Nullable LKeyProjectionHub projections;
    private final ObjectiveRegistry objectives;
    private final TeamPolicyRegistry teamPolicies = new TeamPolicyRegistry();

    private final Map<Object, Definition> packs = new LinkedHashMap<>();
    private final Map<Object, AutoCloseable> packHandles = new HashMap<>();
    private final Map<String, TriggerBus.Subscription> subscriptions = new HashMap<>();
    private final List<TriggerBus.Subscription> spatial = new ArrayList<>();
    private final List<AutoCloseable> engineHandles = new ArrayList<>();
    private @Nullable TriggerBus.Subscription papiRepetitiveSub;

    private final ConcurrentHashMap<UUID, OwnerIndexSnapshot> views = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RefreshRequest> refreshes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, BitSet> playerInterest = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> enabledOverrides = new ConcurrentHashMap<>();
    private final PlayerInterestIndex interestIndex = (playerId, slot) -> {
        BitSet bits = playerInterest.get(playerId);
        return bits == null || bits.get(slot);
    };

    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final Object maintenanceLock = new Object();
    private final @Nullable ScheduledTask maintenance;
    private final List<Object> persistenceLocks = IntStream.range(0, 128).mapToObj(_ -> new Object()).toList();

    private volatile Catalog catalog = AdvancementValidator.validate(List.of(), _ -> false);
    private volatile Settings settings = Settings.DEFAULT;
    private volatile Leaderboard leaderboard = Leaderboard.EMPTY;
    private final EnumMap<ScopeType, TeamLeaderboard> teamLeaderboards = new EnumMap<>(ScopeType.class);
    private long rankedVersion;
    private long teamRankedVersion;
    private volatile boolean closed;

    public AdvancementEngine(Plugin host, AetherDatabase database, MessageBundle messages) throws SQLException {
        this(host, new SqlAdvancementStorage(database), messages);
    }

    public AdvancementEngine(Plugin host, AdvancementStorage storage, MessageBundle messages) throws SQLException {
        this(host, storage, messages, TriggerService.sharedOrLocal(host));
    }

    private AdvancementEngine(Plugin host, AdvancementStorage storage, MessageBundle messages, TriggerService triggers)
            throws SQLException {
        this(host, storage, messages, triggers.bus(), triggers.scopes(), triggers.actions(), triggers,
                new AdvancementSyncBridge(host, messages), LKeyProjectionHub.sharedOrLocal(host), true);
    }

    /** Package-private constructor for deterministic unit tests without live Paper/PacketEvents server. */
    AdvancementEngine(Plugin host, AdvancementStorage storage, @Nullable MessageBundle messages,
                      TriggerBus bus, ScopeRegistry scopes, TriggerActionLibrary actionLibrary,
                      @Nullable AdvancementSyncBridge bridge) throws SQLException {
        this(host, storage, messages, bus, scopes, actionLibrary, null, bridge, null, false);
    }

    private AdvancementEngine(Plugin host, AdvancementStorage storage, @Nullable MessageBundle messages,
                              TriggerBus bus, ScopeRegistry scopes, TriggerActionLibrary actionLibrary,
                              @Nullable TriggerService triggers, @Nullable AdvancementSyncBridge bridge,
                              @Nullable LKeyProjectionHub projections, boolean attachServerHooks) throws SQLException {
        this.host = Objects.requireNonNull(host, "host");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.messages = messages;
        this.triggers = triggers;
        this.bus = Objects.requireNonNull(bus, "bus");
        this.scopes = Objects.requireNonNull(scopes, "scopes");
        this.actionLibrary = Objects.requireNonNull(actionLibrary, "actionLibrary");
        this.hub = AetherServiceHub.forPlugin(host);
        this.objectives = new ObjectiveRegistry(hub);
        this.scheduler = new AetherScheduler(host);
        this.bridge = bridge;
        this.projections = projections;
        this.leaderboard = storage.leaderboard(100);
        this.teamLeaderboards.put(ScopeType.ISLAND, TeamLeaderboard.EMPTY);
        this.teamLeaderboards.put(ScopeType.TEAM, TeamLeaderboard.EMPTY);
        this.rewards = new RewardClaimService(host, storage, scopes, teamPolicies, delivery, actionLibrary::enrich);

        var channels = bus.registrar(host);
        engineHandles.add(channels.declare(InteractiveTriggerChannel.CHECKMARK));
        engineHandles.add(channels.declare(InteractiveTriggerChannel.SUBMIT_ITEM));
        engineHandles.add(channels.declare(InteractiveTriggerChannel.SUBMIT_EXP));
        engineHandles.add(channels.declare(InteractiveTriggerChannel.SUBMIT_CURRENCY));
        engineHandles.add(channels.declare(InteractiveTriggerChannel.NEARBY_SCAN));
        engineHandles.add(channels.declare(PapiObjective.ID));

        registerActionWords();

        engineHandles.add(scopes.listen(host, this::onScopeEvent));

        if (attachServerHooks && host.getServer() != null) {
            this.maintenance = scheduler.runAsyncTimer(_ -> maintain(), 2, 2, TimeUnit.SECONDS);
            host.getServer().getPluginManager().registerEvents(this, host);
        } else {
            this.maintenance = null;
        }
    }

    private void registerActionWords() {
        var registry = actionLibrary.registry();
        engineHandles.add(registry.registerCondition("adv_done", (ctx, raw) ->
                ctx.player() != null && done(ctx.player().getUniqueId(), raw.trim())));
        engineHandles.add(registry.registerPrefixCompiler("grant_adv", raw -> ctx -> {
            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
            String nodeId = ctx.expand(raw).trim();
            return grant(ctx.player().getUniqueId(), nodeId)
                    ? ActionResult.CONTINUE : ActionResult.fail("ADVANCEMENT_NOT_FOUND", null);
        }));
        engineHandles.add(registry.registerPrefixCompiler("revoke_adv", raw -> ctx -> {
            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
            String nodeId = ctx.expand(raw).trim();
            return revoke(ctx.player().getUniqueId(), nodeId)
                    ? ActionResult.CONTINUE : ActionResult.fail("ADVANCEMENT_NOT_FOUND", null);
        }));
        engineHandles.add(registry.registerPrefixCompiler("reset_adv", raw -> ctx -> {
            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
            String arg = ctx.expand(raw).trim();
            UUID playerId = ctx.player().getUniqueId();
            if (arg.isEmpty() || "*".equals(arg) || "all".equalsIgnoreCase(arg)) {
                resetScope(ScopeType.PLAYER, playerId, ResetOptions.all());
                return ActionResult.CONTINUE;
            }
            boolean includeClaims = false;
            String nodeId = arg;
            String[] parts = arg.split("\\s+");
            if (parts.length >= 2 && "--include-claims".equalsIgnoreCase(parts[1])) {
                nodeId = parts[0];
                includeClaims = true;
            }
            var node = catalog.nodes().get(nodeId);
            var owner = node == null ? null : owner(node, playerId);
            if (owner == null) return ActionResult.fail("ADVANCEMENT_NOT_FOUND", null);
            resetScope(owner.type(), owner.scopeKey(), ResetOptions.node(node.id(), includeClaims));
            return ActionResult.CONTINUE;
        }));
        engineHandles.add(registry.registerPrefixCompiler("toast", raw -> ctx -> {
            if (bridge == null) return ActionResult.fail("TOAST_UNAVAILABLE", null);
            return bridge.toast(ctx.player(), ctx.expand(raw));
        }));
    }

    @Override public TriggerService triggers() { return triggers; }
    @Override public MessageBundle messages() { return messages; }
    @Override public Catalog catalog() { return catalog; }
    @Override public Settings settings() { return settings; }
    @Override public AdvancementStorage storage() { return storage; }
    @Override public DeliveryRouter delivery() { return delivery; }
    @Override public TeamPolicyRegistry teamPolicies() { return teamPolicies; }
    @Override public ObjectiveRegistry objectives() { return objectives; }
    public @Nullable AdvancementSyncBridge bridge() { return bridge; }

    @Override public List<Profile> top() { return leaderboard.top(); }
    @Override public int rank(UUID playerId) { return leaderboard.ranks().getOrDefault(playerId, 0); }

    @Override
    public List<TeamEntry> teamTop(ScopeType scopeType) {
        if (scopeType != ScopeType.ISLAND && scopeType != ScopeType.TEAM) return List.of();
        synchronized (teamLeaderboards) {
            return teamLeaderboards.getOrDefault(scopeType, TeamLeaderboard.EMPTY).top();
        }
    }

    @Override
    public int teamRank(ScopeType scopeType, Object scopeKey) {
        if (scopeType != ScopeType.ISLAND && scopeType != ScopeType.TEAM || scopeKey == null) return 0;
        Object normalized = ScopedStateStore.normalizeScopeKey(scopeType, scopeKey);
        synchronized (teamLeaderboards) {
            return teamLeaderboards.getOrDefault(scopeType, TeamLeaderboard.EMPTY).ranks().getOrDefault(normalized, 0);
        }
    }

    @Override
    public OwnerIndexSnapshot snapshot(UUID playerId) {
        return views.getOrDefault(playerId, OwnerIndexSnapshot.EMPTY);
    }

    @Override
    public synchronized AutoCloseable registerPack(Plugin owner, String sourceId, AdvancementPack pack) {
        return registerPack(owner, sourceId, pack, settings);
    }

    @Override
    public synchronized AutoCloseable registerPack(Plugin owner, AdvancementPack pack, Settings config) {
        Object key = owner == host ? host : owner.getName().toLowerCase(Locale.ROOT);
        return registerPackInternal(owner, key, pack, config);
    }

    @Override
    public synchronized AutoCloseable registerPack(Plugin owner, String sourceId, AdvancementPack pack, Settings config) {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("Pack sourceId must not be blank");
        return registerPackInternal(owner, owner.getName().toLowerCase(Locale.ROOT) + ":" + sourceId, pack, config);
    }

    @Override
    public synchronized ValidationOutcome validatePacks(Map<Object, AdvancementPack> candidate) {
        var assets = new ArrayList<AdvancementPack>(candidate.values());
        var global = packs.get(host);
        if (global != null && !global.settings.milestones().isEmpty()
                && assets.stream().allMatch(p -> p.milestones().isEmpty())) {
            assets.add(new AdvancementPack(List.of(), List.of(), global.settings.milestones()));
        }
        return AdvancementValidator.validateDetailed(assets, bus::isRegistered);
    }

    private AutoCloseable registerPackInternal(Plugin owner, Object key, AdvancementPack pack, Settings config) {
        if (closed) throw new IllegalStateException("Advancement engine is closed");
        var candidate = new LinkedHashMap<>(packs);
        candidate.put(key, new Definition(pack, config == null ? Settings.DEFAULT : config));
        install(candidate);
        AutoCloseable handle = packHandles.get(key);
        if (handle == null) {
            handle = new AutoCloseable() {
                @Override
                public void close() {
                    removePack(key);
                    if (owner != host) hub.forget(owner, this);
                }
            };
            if (owner != host) hub.track(owner, handle);
            packHandles.put(key, handle);
        }
        packs.clear();
        packs.putAll(candidate);
        return handle;
    }

    private synchronized void removePack(Object key) {
        packHandles.remove(key);
        if (closed || !packs.containsKey(key)) return;
        var candidate = new LinkedHashMap<>(packs);
        candidate.remove(key);
        boolean changed;
        do {
            Set<String> nodeIds = new HashSet<>();
            Set<String> tabIds = new HashSet<>();
            candidate.values().forEach(def -> {
                def.pack.nodes().forEach(node -> nodeIds.add(node.id()));
                def.pack.tabs().forEach(tab -> tabIds.add(tab.id()));
            });
            changed = candidate.entrySet().removeIf(entry -> entry.getValue().pack.nodes().stream().anyMatch(
                    node -> !tabIds.contains(node.tabId()) || !nodeIds.containsAll(node.parents())));
        } while (changed);
        install(candidate);
        packs.clear();
        packs.putAll(candidate);
        packHandles.keySet().retainAll(packs.keySet());
    }

    private void install(Map<Object, Definition> definitions) {
        var global = definitions.get(host);
        var assets = new ArrayList<AdvancementPack>(definitions.values().stream().map(Definition::pack).toList());
        if (global != null && !global.settings.milestones().isEmpty()) {
            assets.add(new AdvancementPack(List.of(), List.of(), global.settings.milestones()));
        }
        var replacement = AdvancementValidator.validate(assets, bus::isRegistered);
        var oldCatalog = catalog;
        spatial.forEach(TriggerBus.Subscription::close);
        spatial.clear();
        try {
            registerSpatial(replacement);
        } catch (RuntimeException error) {
            spatial.forEach(TriggerBus.Subscription::close);
            spatial.clear();
            registerSpatial(oldCatalog);
            throw error;
        }
        for (String id : replacement.triggers().keySet()) {
            if (InteractiveTriggerChannel.isInteractive(id)) continue;
            subscriptions.computeIfAbsent(id, key -> bus.subscribe(host, key, EventPriority.MONITOR, true,
                    null, interestIndex, this::onSignal));
        }
        catalog = replacement;
        settings = global == null ? Settings.DEFAULT : global.settings;
        if (bridge != null) bridge.configure(replacement, settings.hideVanillaTabs());
        subscriptions.entrySet().removeIf(entry -> {
            if (replacement.triggers().containsKey(entry.getKey())) return false;
            entry.getValue().close();
            return true;
        });
        syncPapiSubscription();
        playerInterest.clear();
        replacement.warnings().forEach(warning -> host.getSLF4JLogger().warn("{}", warning));
        if (Bukkit.getServer() != null) {
            Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false, true));
        }
    }

    private synchronized void syncPapiSubscription() {
        boolean needsPapi = false;
        var current = catalog;
        for (ObjectiveRef ref : current.triggers().getOrDefault(PapiObjective.ID, List.of())) {
            if (isNodeEffectivelyEnabled(current, ref.node())) {
                needsPapi = true;
                break;
            }
        }
        if (needsPapi && papiRepetitiveSub == null && !closed) {
            papiRepetitiveSub = bus.subscribe(host, RepetitiveChannel.PLAYER, EventPriority.MONITOR, true,
                    Set.of("world", "x", "y", "z"), interestIndex, this::onPapiRepetitive);
        } else if (!needsPapi && papiRepetitiveSub != null) {
            papiRepetitiveSub.close();
            papiRepetitiveSub = null;
        }
    }

    private void onPapiRepetitive(TriggerSignal signal) {
        if (closed || signal.actor() == null) return;
        evaluatePapi(signal.actor(), true);
    }

    private void evaluatePapi(Player player, boolean toast) {
        var snapshot = catalog;
        ObjectiveRef[] refs = snapshot.dispatchIndex(PapiObjective.ID).all();
        if (refs.length == 0) return;
        UUID id = player.getUniqueId();
        var signal = TriggerSignal.of(PapiObjective.ID, player, Map.of(), 0);
        for (int i = 0; i < refs.length; i++) {
            ObjectiveRef ref = refs[i];
            if (!isNodeEffectivelyEnabled(snapshot, ref.node())) continue;
            if (parentsComplete(snapshot, ref.node(), id)) {
                apply(ref, signal, toast);
            }
        }
    }

    private void registerSpatial(Catalog targetCatalog) {
        if (triggers == null) return;
        for (String channel : List.of(SpatialRegionChannel.ENTER, SpatialRegionChannel.LEAVE, SpatialRegionChannel.REACH)) {
            for (ObjectiveRef ref : targetCatalog.triggers().getOrDefault(channel, List.of())) {
                var definition = ref.node().objectives().get(ref.index());
                spatial.add(triggers.spatial().register(ref.node().objectiveId(ref.index()), channel, definition.params()));
            }
        }
    }

    @Override
    public AutoCloseable bindPlaceholders(Plugin owner, CompiledExpansion expansion, String prefix, boolean includeGlobal) {
        var module = OwnerIndexSnapshot.bind(this, owner, expansion, prefix, includeGlobal);
        var handle = new AutoCloseable() {
            @Override
            public void close() {
                module.close();
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            module.close();
            throw error;
        }
    }

    @Override
    public CompiledExpansion.Module bindPlaceholders(String ownerId, PlaceholderModuleBuilder builder) {
        return OwnerIndexSnapshot.bindModule(this, ownerId, builder, "");
    }

    @Override
    public void setNearbyScanHook(@Nullable NearbyScanHook hook) {
        objectives.setNearbyScanHook(hook);
    }

    public void syncProjections(Player player, boolean toast) {
        if (projections != null) projections.sync(player, toast);
    }

    @Override
    public void setEnabledOverride(String id, @Nullable Boolean enabled) {
        Objects.requireNonNull(id, "id");
        if (enabled == null) {
            enabledOverrides.remove(id);
        } else {
            enabledOverrides.put(id, enabled);
        }
        syncPapiSubscription();
        playerInterest.clear();
        if (Bukkit.getServer() != null) {
            Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false, false));
        }
    }

    @Override
    public boolean isTabEnabled(AdvancementTabDef tab) {
        Boolean override = enabledOverrides.get(tab.id());
        return override != null ? override : tab.enabled();
    }

    @Override
    public boolean isEnabled(AdvancementNodeDef node) {
        var tab = catalog.tabs().get(node.tabId());
        if (tab == null || !isTabEnabled(tab)) return false;
        Boolean override = enabledOverrides.get(node.id());
        return override != null ? override : node.enabled();
    }

    private boolean isNodeEffectivelyEnabled(Catalog snapshot, AdvancementNodeDef node) {
        var tab = snapshot.tabs().get(node.tabId());
        if (tab == null || !isTabEnabled(tab)) return false;
        Boolean override = enabledOverrides.get(node.id());
        return override != null ? override : node.enabled();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        scheduler.runForEntityLater(player, () -> {
            if (closed || !player.isOnline()) return;
            scan(player);
            refresh(player, false, true);
            autoClaim(player, false, false, false);
            int pending = snapshot(player.getUniqueId()).global().unclaimed();
            if (pending > 0 && messages != null) messages.sendArgs(player, "advancement.pending", "count", pending);
        }, null, 12);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        views.remove(id);
        refreshes.remove(id);
        playerInterest.remove(id);
        if (bridge != null) bridge.forget(id);
        storage.evictPlayer(id);
        for (ScopeType scope : List.of(ScopeType.ISLAND, ScopeType.TEAM)) {
            var provider = scopes.provider(scope);
            Object scopeKey = provider == null ? null : provider.resolveScopeKey(id);
            if (scopeKey != null && provider.onlineMembers(scopeKey).stream().allMatch(id::equals)) {
                storage.evictOwner(new Owner(scope, scopeKey));
            }
        }
    }

    @Override
    public void scan(Player player) {
        var snapshot = catalog;
        UUID id = player.getUniqueId();
        for (ObjectiveRef ref : snapshot.stateful()) {
            if (!isNodeEffectivelyEnabled(snapshot, ref.node())) continue;
            if (!parentsComplete(snapshot, ref.node(), id)) continue;
            var objective = ref.node().objectives().get(ref.index());
            String trigger = objective.triggerId();
            if (trigger.equals(PapiObjective.ID)) {
                apply(ref, TriggerSignal.of(trigger, player, Map.of(), 0), false);
                continue;
            }
            var sampler = objectives.findStateful(trigger).orElse(null);
            var sample = sampler == null ? null : sampler.sample(player, objective.params());
            if (sample == null) continue;
            if (objective.mode() == ObjectiveMode.STATEFUL_BOOL && sample.value() <= 0) continue;
            apply(ref, TriggerSignal.of(trigger, player, sample.facts(), sample.value()), false);
        }
    }

    void onSignal(TriggerSignal signal) {
        if (closed || signal.actor() == null) return;
        String triggerId = signal.triggerId();
        if (InteractiveTriggerChannel.isInteractive(triggerId)) return;
        Player player = signal.actor();
        var snapshot = catalog;
        UUID id = player.getUniqueId();
        String target = signal.variable(TriggerSignal.OBJECTIVE);
        ObjectiveRef[] candidates = snapshot.dispatchIndex(triggerId).candidates(signal);
        for (int i = 0; i < candidates.length; i++) {
            ObjectiveRef ref = candidates[i];
            if (target != null && !target.equals(ref.node().objectiveId(ref.index()))) continue;
            if (!isNodeEffectivelyEnabled(snapshot, ref.node())) continue;
            if (parentsComplete(snapshot, ref.node(), id)) {
                apply(ref, signal, true);
            }
        }
    }

    private void apply(ObjectiveRef ref, TriggerSignal signal, boolean toast) {
        var player = signal.actor();
        if (player == null) return;
        var node = ref.node();
        if (!isNodeEffectivelyEnabled(catalog, node)) return;
        var objective = node.objectives().get(ref.index());
        UUID id = player.getUniqueId();
        var owner = owner(node, id);
        if (owner == null) return;
        if (owner.type() == ScopeType.ISLAND || owner.type() == ScopeType.TEAM) {
            Object sourceIsland = signal.rawVariable("island");
            if (sourceIsland != null && owner.type() == ScopeType.ISLAND
                    && !owner.scopeKey().equals(sourceIsland)
                    && !owner.serializedId().equals(sourceIsland.toString())) {
                return;
            }
            if (!allowsTeamContribution(node, owner, id)) return;
        }
        var previous = storage.progress(owner, node.id());
        boolean replace = objective.mode() == ObjectiveMode.STATEFUL_VALUE;
        if (previous != null && (previous.done() || !replace && previous.current(ref.index()) >= objective.target())) {
            return;
        }
        if (!requirements(node, player, signal) || !ObjectiveMatcher.matches(objective, signal, signal)) return;
        double value = switch (objective.mode()) {
            case INCREMENTAL -> signal.amount();
            case STATEFUL_BOOL -> objective.triggerId().equals(PapiObjective.ID)
                    ? objective.target()
                    : (signal.amount() > 0 ? objective.target() : Double.NaN);
            case STATEFUL_VALUE -> sampledValue(objective, signal, player);
        };
        if (!Double.isFinite(value) || (!replace && value <= 0)) return;
        advance(player, node, owner, ref.index(), Math.max(0.0, value), replace, toast, null);
    }

    private boolean allowsTeamContribution(AdvancementNodeDef node, Owner owner, UUID playerId) {
        if (owner.type() != ScopeType.ISLAND && owner.type() != ScopeType.TEAM) return true;
        var policy = teamPolicies.find(owner.type()).orElse(null);
        if (policy == null) return true;
        if (!policy.canContribute(playerId, owner.scopeKey())) return false;
        return node.minOnlineRatio() <= 0 || policy.onlineRatio(owner.scopeKey()) >= node.minOnlineRatio();
    }

    private static double sampledValue(ObjectiveSpec objective, TriggerSignal signal, Player player) {
        if (objective.triggerId().equals(PapiObjective.ID)) {
            String placeholder = (String) objective.params().get("placeholder");
            return PapiObjective.sampleNumeric(player, placeholder);
        }
        if (objective.params().get("value-var") instanceof String key) {
            double num = signal.numericVariable(key);
            if (Double.isFinite(num)) return num;
            String value = signal.variable(key);
            if (value == null) return Double.NaN;
            try {
                return Double.parseDouble(value.trim());
            } catch (NumberFormatException invalid) {
                return Double.NaN;
            }
        }
        return signal.amount();
    }

    private boolean requirements(AdvancementNodeDef node, Player player, EvalContext context) {
        var tab = catalog.tabs().get(node.tabId());
        return tab != null && isTabEnabled(tab) && isEnabled(node)
                && (tab.permission().isBlank() || player.hasPermission(tab.permission()))
                && tab.requirements().test(context) && node.rules().requirements().test(context);
    }

    private boolean advance(Player player, AdvancementNodeDef node, Owner owner, int index, double delta,
                            boolean replace, boolean toast, @Nullable IntPredicate payment) {
        boolean[] changed = {false, false};
        double[] values = {0.0, 0.0};
        long now = System.currentTimeMillis();
        synchronized (lock(owner)) {
            if (!owner.equals(owner(node, player.getUniqueId()))) return false;
            storage.update(owner, node.id(), old -> {
                if (old != null && old.done()) return old;
                var criteria = new ArrayList<Double>(node.objectives().size());
                for (int i = 0; i < node.objectives().size(); i++) criteria.add(old == null ? 0d : old.current(i));
                double before = criteria.get(index);
                double after = Math.min(node.objectives().get(index).target(), replace ? delta : before + delta);
                if (after == before || (payment != null && !payment.test((int) Math.round(after - before)))) {
                    return old;
                }
                criteria.set(index, after);
                changed[0] = true;
                values[0] = before;
                values[1] = after;
                boolean done = node.goalsComplete(criteria);
                changed[1] = done;
                return new Progress(criteria, done ? now : 0, done ? player.getUniqueId() : null,
                        old == null ? 1 : old.version() + 1);
            });
        }
        if (changed[0]) {
            double applied = Math.max(0.0, values[1] - values[0]);
            if (applied > 0 && (node.trackContributions() || node.claimPolicy() == ClaimPolicy.CONTRIBUTED_MIN)) {
                storage.addContribution(owner, node.id(), player.getUniqueId(), applied);
            }
            onProgressChanged(player, node, owner, index, values[0], values[1], changed[1], now, toast);
        }
        return changed[0];
    }

    private void onProgressChanged(@Nullable Player player, AdvancementNodeDef node, Owner owner,
                                   int objectiveIndex, double previousValue, double newValue,
                                   boolean completed, long now, boolean toast) {
        boolean async = PaperRuntime.isCurrentThreadAsync();
        PaperRuntime.callEvent(new AdvancementProgressEvent(
                player, node, owner.type(), owner.scopeKey(), objectiveIndex,
                previousValue, newValue, node.objectives().get(objectiveIndex).target(), async));
        if (player != null) {
            boolean hasHooks = !node.rules().onProgress().isEmpty()
                    || (completed && !node.rules().onComplete().isEmpty());
            if (hasHooks) {
                var hookContext = hookContext(player, node, owner);
                node.rules().onProgress().execute(hookContext);
                if (completed) node.rules().onComplete().execute(hookContext);
            }
        }
        if (completed) {
            boolean firstClearCandidate = (node.firstClear() || !node.rules().onFirstClear().isEmpty())
                    && storage.firstClear(node.id()).isEmpty();
            PaperRuntime.callEvent(new AdvancementCompleteEvent(
                    player, node, owner.type(), owner.scopeKey(), firstClearCandidate, async));
            if (node.firstClear() || !node.rules().onFirstClear().isEmpty()) {
                triggerFirstClear(player, node, owner, now);
            }
            if (player != null) {
                checkTabCompletionEvent(player, node);
                if (toast && node.announce() && bridge != null) bridge.announce(player, node.title(), node.templateVars());
                discover(player, node.tabId());
            }
        }
        if (player != null) {
            notifyOwner(owner, player, completed && toast, completed);
        } else {
            urgency();
        }
    }

    private void triggerFirstClear(@Nullable Player player, AdvancementNodeDef node, Owner owner, long now) {
        String display = owner.type() == ScopeType.ISLAND || owner.type() == ScopeType.TEAM
                ? scopes.displayName(owner.type(), owner.scopeKey())
                : (player != null ? player.getName() : owner.serializedId());
        if (display.isBlank() && player != null) display = player.getName();
        final String winnerDisplay = display;
        Runnable task = () -> {
            try {
                if (storage.recordFirstClear(node.id(), owner, winnerDisplay, now)) {
                    var record = new FirstClearRecord(node.id(), owner.type(), owner.scopeKey(), winnerDisplay, now);
                    Runnable deliver = () -> {
                        PaperRuntime.callEvent(new AdvancementFirstClearEvent(
                                player, node, record, PaperRuntime.isCurrentThreadAsync()));
                        if (player != null && !node.rules().onFirstClear().isEmpty()) {
                            node.rules().onFirstClear().execute(hookContext(player, node, owner));
                        }
                    };
                    if (player != null && Bukkit.getServer() != null && player.isOnline()) {
                        scheduler.runForEntity(player, deliver, null);
                    } else {
                        deliver.run();
                    }
                }
            } catch (SQLException error) {
                host.getSLF4JLogger().warn("Failed to record first clear for {}", node.id(), error);
            }
        };
        runAsyncOrInline(task);
    }

    private void checkTabCompletionEvent(Player player, AdvancementNodeDef completedNode) {
        var tab = catalog.tabs().get(completedNode.tabId());
        if (tab == null || !isTabEnabled(tab)) return;
        UUID playerId = player.getUniqueId();
        var tabNodes = catalog.tabNodes().getOrDefault(tab.id(), List.of());
        boolean anyEnabled = false;
        for (var n : tabNodes) {
            if (!isEnabled(n)) continue;
            anyEnabled = true;
            if (!done(playerId, n.id())) return;
        }
        if (!anyEnabled) return;
        Owner tabOwner = tabOwner(tab, playerId);
        if (tabOwner == null) return;
        PaperRuntime.callEvent(new AdvancementTabCompleteEvent(
                player, tab, tabOwner.type(), tabOwner.scopeKey(), PaperRuntime.isCurrentThreadAsync()));
    }

    private EvalContext hookContext(Player player, AdvancementNodeDef node, Owner owner) {
        return actionLibrary.enrich(new RewardClaimService.ScopedContext(
                host, player, node.id(), owner, Map.of(RewardClaimService.SCOPE_KEY, owner.scopeKey())));
    }

    private void runDeny(Player player, AdvancementNodeDef node, @Nullable Owner owner) {
        if (node.onDeny().isEmpty()) return;
        Owner effective = owner != null ? owner : new Owner(ScopeType.PLAYER, player.getUniqueId());
        node.onDeny().execute(hookContext(player, node, effective));
    }

    @Override
    public boolean interact(Player player, String nodeId, int index) {
        var snapshot = catalog;
        var node = snapshot.nodes().get(nodeId);
        UUID id = player.getUniqueId();
        if (node == null || !isNodeEffectivelyEnabled(snapshot, node)
                || index < 0 || index >= node.objectives().size()
                || !parentsComplete(snapshot, node, id)) {
            return false;
        }
        var owner = owner(node, id);
        if (owner == null) return false;
        var ctx = hookContext(player, node, owner);
        if (!requirements(node, player, ctx) || !allowsTeamContribution(node, owner, id)) {
            runDeny(player, node, owner);
            return false;
        }
        var progress = storage.progress(owner, node.id());
        if (progress != null && progress.done()) return false;
        var objective = node.objectives().get(index);
        double current = progress == null ? 0.0 : progress.current(index);
        double remaining = objective.target() - current;
        if (remaining <= 0) return false;

        return switch (objective.triggerId()) {
            case InteractiveTriggerChannel.CHECKMARK -> {
                var signal = InteractiveTriggerChannel.checkmark(player, node.objectiveId(index));
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                yield advance(player, node, owner, index, objective.target(), false, true, null);
            }
            case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                var matcher = ItemMatcher.parseObject(objective.params().get("item"));
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                int needed = (int) Math.ceil(remaining);
                int available = InventoryOps.count(player.getInventory(), matcher, needed);
                if (available <= 0 || (!consume && available < needed)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submit(player, node.objectiveId(index),
                        String.valueOf(objective.params().get("item")), available);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                yield advance(player, node, owner, index, available, false, true,
                        consume ? count -> InventoryOps.take(player.getInventory(), matcher, count) : null);
            }
            case InteractiveTriggerChannel.SUBMIT_EXP -> {
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                boolean levels = isLevelExpUnit(objective.params());
                int needed = (int) Math.ceil(remaining);
                int available = levels ? player.getLevel() : player.calculateTotalExperiencePoints();
                int take = Math.min(available, needed);
                if (take <= 0 || (!consume && available < needed)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submitExp(player, node.objectiveId(index), take);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                yield advance(player, node, owner, index, take, false, true,
                        consume ? count -> deductExp(player, count, levels) : null);
            }
            case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                if (!ECONOMY_PRESENT) {
                    runDeny(player, node, owner);
                    yield false;
                }
                String currencyKey = objective.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                var check = new EconomyBridge.CurrencyCheck(currencyKey, BigDecimal.valueOf(remaining));
                if (!EconomyBridge.hasAllCurrencies(host, player, List.of(check))) {
                    runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submitCurrency(player, node.objectiveId(index), currencyKey, remaining);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                if (consume && !EconomyBridge.deductAllCurrencies(host, player, List.of(check), "adv:" + node.id())) {
                    runDeny(player, node, owner);
                    yield false;
                }
                yield advance(player, node, owner, index, remaining, false, true, null);
            }
            case InteractiveTriggerChannel.NEARBY_SCAN -> {
                NearbyScanHook hook = objectives.nearbyScanHook();
                if (hook == null || !hook.scan(player, objective.params())) {
                    runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.nearbyScan(player, node.objectiveId(index));
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    runDeny(player, node, owner);
                    yield false;
                }
                yield advance(player, node, owner, index, objective.target(), false, true, null);
            }
            default -> false;
        };
    }

    @Override
    public boolean interactAllAtomic(Player player, String nodeId) {
        var snapshot = catalog;
        var node = snapshot.nodes().get(nodeId);
        UUID id = player.getUniqueId();
        if (node == null || !isNodeEffectivelyEnabled(snapshot, node) || !parentsComplete(snapshot, node, id)) {
            return false;
        }
        var owner = owner(node, id);
        if (owner == null) return false;
        var ctx = hookContext(player, node, owner);
        if (!requirements(node, player, ctx) || !allowsTeamContribution(node, owner, id)) {
            runDeny(player, node, owner);
            return false;
        }

        record ItemDeduction(ItemMatcher matcher, int amount, boolean consume) {}
        synchronized (lock(owner)) {
            if (!owner.equals(owner(node, id))) return false;
            var old = storage.progress(owner, node.id());
            if (old != null && old.done()) return false;

            var objectivesList = node.objectives();
            var itemDeductions = new ArrayList<ItemDeduction>();
            var currencyChecks = new ArrayList<EconomyBridge.CurrencyCheck>();
            var currencyConsumes = new ArrayList<EconomyBridge.CurrencyCheck>();
            int totalExpPointsNeeded = 0;
            int totalExpPointsConsume = 0;
            int totalExpLevelsNeeded = 0;
            int totalExpLevelsConsume = 0;
            var nearbyParams = new ArrayList<Map<String, Object>>();
            var activeIndices = new ArrayList<Integer>();

            for (int i = 0; i < objectivesList.size(); i++) {
                var spec = objectivesList.get(i);
                double cur = old == null ? 0.0 : old.current(i);
                if (cur >= spec.target()) continue;
                if (!InteractiveTriggerChannel.isInteractive(spec.triggerId())) {
                    runDeny(player, node, owner);
                    return false;
                }
                double rem = spec.target() - cur;
                boolean consume = !Boolean.FALSE.equals(spec.params().get("consume"));
                TriggerSignal signal;
                switch (spec.triggerId()) {
                    case InteractiveTriggerChannel.CHECKMARK -> {
                        signal = InteractiveTriggerChannel.checkmark(player, node.objectiveId(i));
                    }
                    case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                        int needed = (int) Math.ceil(rem);
                        var matcher = ItemMatcher.parseObject(spec.params().get("item"));
                        itemDeductions.add(new ItemDeduction(matcher, needed, consume));
                        signal = InteractiveTriggerChannel.submit(player, node.objectiveId(i),
                                String.valueOf(spec.params().get("item")), needed);
                    }
                    case InteractiveTriggerChannel.SUBMIT_EXP -> {
                        int needed = (int) Math.ceil(rem);
                        if (isLevelExpUnit(spec.params())) {
                            totalExpLevelsNeeded += needed;
                            if (consume) totalExpLevelsConsume += needed;
                        } else {
                            totalExpPointsNeeded += needed;
                            if (consume) totalExpPointsConsume += needed;
                        }
                        signal = InteractiveTriggerChannel.submitExp(player, node.objectiveId(i), needed);
                    }
                    case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                        if (!ECONOMY_PRESENT) {
                            runDeny(player, node, owner);
                            return false;
                        }
                        String currencyKey = spec.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                        var check = new EconomyBridge.CurrencyCheck(currencyKey, BigDecimal.valueOf(rem));
                        currencyChecks.add(check);
                        if (consume) currencyConsumes.add(check);
                        signal = InteractiveTriggerChannel.submitCurrency(player, node.objectiveId(i), currencyKey, rem);
                    }
                    case InteractiveTriggerChannel.NEARBY_SCAN -> {
                        nearbyParams.add(spec.params());
                        signal = InteractiveTriggerChannel.nearbyScan(player, node.objectiveId(i));
                    }
                    default -> {
                        runDeny(player, node, owner);
                        return false;
                    }
                }
                if (!ObjectiveMatcher.matches(spec, signal, signal)) {
                    runDeny(player, node, owner);
                    return false;
                }
                activeIndices.add(i);
            }
            if (activeIndices.isEmpty()) return false;

            // Preflight items on a simulated inventory copy (handles duplicate/overlapping item objectives!)
            if (!itemDeductions.isEmpty()) {
                ItemStack[] rawContents = player.getInventory().getStorageContents();
                ItemStack[] sim = new ItemStack[rawContents.length];
                for (int i = 0; i < rawContents.length; i++) {
                    sim[i] = rawContents[i] == null ? null : rawContents[i].clone();
                }
                for (var req : itemDeductions) {
                    if (!simulateTake(sim, req.matcher, req.amount, req.consume)) {
                        runDeny(player, node, owner);
                        return false;
                    }
                }
            }
            // Preflight EXP
            if (totalExpPointsNeeded > 0 && player.calculateTotalExperiencePoints() < totalExpPointsNeeded) {
                runDeny(player, node, owner);
                return false;
            }
            if (totalExpLevelsNeeded > 0 && player.getLevel() < totalExpLevelsNeeded) {
                runDeny(player, node, owner);
                return false;
            }
            // Preflight Currency
            if (!currencyChecks.isEmpty() && !EconomyBridge.hasAllCurrencies(host, player, currencyChecks)) {
                runDeny(player, node, owner);
                return false;
            }
            // Preflight Nearby Scan
            if (!nearbyParams.isEmpty()) {
                NearbyScanHook hook = objectives.nearbyScanHook();
                if (hook == null) {
                    runDeny(player, node, owner);
                    return false;
                }
                for (var params : nearbyParams) {
                    if (!hook.scan(player, params)) {
                        runDeny(player, node, owner);
                        return false;
                    }
                }
            }

            // Commit phase: currency first (atomic), then exp, then items
            if (!currencyConsumes.isEmpty()
                    && !EconomyBridge.deductAllCurrencies(host, player, currencyConsumes, "adv:" + node.id())) {
                runDeny(player, node, owner);
                return false;
            }
            if (totalExpPointsConsume > 0 && !deductExp(player, totalExpPointsConsume, false)) {
                runDeny(player, node, owner);
                return false;
            }
            if (totalExpLevelsConsume > 0 && !deductExp(player, totalExpLevelsConsume, true)) {
                runDeny(player, node, owner);
                return false;
            }
            for (var req : itemDeductions) {
                if (req.consume && !InventoryOps.take(player.getInventory(), req.matcher, req.amount)) {
                    runDeny(player, node, owner);
                    return false;
                }
            }

            long now = System.currentTimeMillis();
            double[] beforeVals = new double[objectivesList.size()];
            double[] afterVals = new double[objectivesList.size()];
            boolean[] completed = {false};
            storage.update(owner, node.id(), prev -> {
                var criteria = new ArrayList<Double>(objectivesList.size());
                for (int i = 0; i < objectivesList.size(); i++) {
                    double b = prev == null ? 0.0 : prev.current(i);
                    beforeVals[i] = b;
                    criteria.add(b);
                }
                for (int idx : activeIndices) {
                    double t = objectivesList.get(idx).target();
                    criteria.set(idx, t);
                    afterVals[idx] = t;
                }
                completed[0] = node.goalsComplete(criteria);
                return new Progress(criteria, completed[0] ? now : 0, completed[0] ? id : null,
                        prev == null ? 1 : prev.version() + 1);
            });
            double totalContributed = 0.0;
            for (int idx : activeIndices) {
                totalContributed += Math.max(0.0, afterVals[idx] - beforeVals[idx]);
            }
            if (totalContributed > 0 && (node.trackContributions() || node.claimPolicy() == ClaimPolicy.CONTRIBUTED_MIN)) {
                storage.addContribution(owner, node.id(), id, totalContributed);
            }
            int lastIdx = activeIndices.getLast();
            for (int i = 0; i < activeIndices.size() - 1; i++) {
                int idx = activeIndices.get(i);
                PaperRuntime.callEvent(new AdvancementProgressEvent(
                        player, node, owner.type(), owner.scopeKey(), idx,
                        beforeVals[idx], afterVals[idx], objectivesList.get(idx).target(),
                        PaperRuntime.isCurrentThreadAsync()));
            }
            onProgressChanged(player, node, owner, lastIdx, beforeVals[lastIdx], afterVals[lastIdx],
                    completed[0], now, true);
            return true;
        }
    }

    private static boolean simulateTake(ItemStack[] sim, ItemMatcher matcher, int needed, boolean consume) {
        int remaining = needed;
        for (int i = 0; i < sim.length && remaining > 0; i++) {
            ItemStack stack = sim[i];
            if (stack == null || stack.isEmpty() || !matcher.matches(stack)) continue;
            int take = Math.min(remaining, stack.getAmount());
            remaining -= take;
            if (consume) {
                int left = stack.getAmount() - take;
                if (left <= 0) sim[i] = null;
                else stack.setAmount(left);
            }
        }
        return remaining == 0;
    }

    private static boolean isLevelExpUnit(Map<String, Object> params) {
        Object unit = params.get("unit");
        return unit != null && ("level".equalsIgnoreCase(unit.toString()) || "levels".equalsIgnoreCase(unit.toString()));
    }

    private static boolean deductExp(Player player, int amount, boolean levels) {
        if (amount <= 0) return true;
        if (levels) {
            int current = player.getLevel();
            if (current < amount) return false;
            player.setLevel(current - amount);
            return true;
        }
        int total = player.calculateTotalExperiencePoints();
        if (total < amount) return false;
        player.setExperienceLevelAndProgress(total - amount);
        return true;
    }

    private void notifyOwner(Owner owner, @Nullable Player actor, boolean toast, boolean completed) {
        if (completed) urgency();
        switch (owner.type()) {
            case PLAYER -> {
                Player target = actor != null ? actor
                        : (Bukkit.getServer() != null && owner.scopeKey() instanceof UUID uuid ? Bukkit.getPlayer(uuid) : null);
                if (target != null) notifyPlayer(target, toast, completed);
            }
            case ISLAND, TEAM -> {
                if (Bukkit.getServer() == null) return;
                for (UUID id : scopes.onlineMembers(owner.type(), owner.scopeKey())) {
                    Player member = Bukkit.getPlayer(id);
                    if (member != null) notifyPlayer(member, toast, completed);
                }
            }
            case SERVER -> {
                if (Bukkit.getServer() == null) return;
                Bukkit.getOnlinePlayers().forEach(player -> notifyPlayer(player, toast, completed));
            }
        }
    }

    private void notifyPlayer(Player player, boolean toast, boolean completed) {
        requestRefresh(player, toast, false);
        if (completed) {
            if (Bukkit.getServer() != null) {
                scheduler.runForEntity(player, () -> autoClaim(player, false, toast, true), null);
            } else {
                autoClaim(player, false, toast, true);
            }
        }
    }

    @Override
    public @Nullable Owner owner(AdvancementNodeDef node, UUID playerId) {
        return switch (node.scope()) {
            case PLAYER -> new Owner(ScopeType.PLAYER, playerId);
            case SERVER -> new Owner(ScopeType.SERVER, ScopeRegistry.SERVER_SCOPE_KEY);
            case ISLAND, TEAM -> {
                Object key = scopes.resolveScopeKey(node.scope(), playerId);
                if (key != null) yield new Owner(node.scope(), key);
                yield node.soloPolicy() == SoloPolicy.FALLBACK_PLAYER
                        ? new Owner(ScopeType.PLAYER, playerId) : null;
            }
        };
    }

    private @Nullable Owner tabOwner(AdvancementTabDef tab, UUID playerId) {
        return switch (tab.defaultScope()) {
            case PLAYER, SERVER -> new Owner(ScopeType.PLAYER, playerId);
            case ISLAND, TEAM -> {
                Object key = scopes.resolveScopeKey(tab.defaultScope(), playerId);
                yield key == null ? null : new Owner(tab.defaultScope(), key);
            }
        };
    }

    private boolean parentsComplete(Catalog snapshot, AdvancementNodeDef node, UUID player) {
        int needed = node.rules().minParents();
        if (needed == 0) return true;
        for (String parent : node.parents()) {
            var parentNode = snapshot.nodes().get(parent);
            var progress = parentNode == null ? null : storage.progress(owner(parentNode, player), parent);
            if (progress != null && progress.done() && --needed == 0) return true;
        }
        return false;
    }

    @Override
    public boolean done(UUID playerId, String nodeId) {
        var node = catalog.nodes().get(nodeId);
        var progress = node == null ? null : storage.progress(owner(node, playerId), nodeId);
        return progress != null && progress.done();
    }

    @Override
    public List<NodeView> nodes(UUID playerId) {
        var values = catalog.nodes().values();
        var list = new ArrayList<NodeView>(values.size());
        for (var node : values) {
            list.add(view(playerId, node));
        }
        return list;
    }

    @Override
    public @Nullable NodeView view(UUID playerId, String nodeId) {
        var node = catalog.nodes().get(nodeId);
        return node == null ? null : view(playerId, node);
    }

    @Override
    public NodeView view(UUID playerId, AdvancementNodeDef node) {
        var owner = owner(node, playerId);
        var progress = storage.progress(owner, node.id());
        boolean hasPlayer = node.rewardScope() != RewardScope.PER_TEAM && !node.playerRewards().isEmpty();
        boolean hasTeam = node.rewardScope() != RewardScope.PER_PLAYER && !node.teamRewards().isEmpty();
        boolean playerClaimed = hasPlayer && storage.claimed(new Claim("PLAYER", playerId, node.id()));
        boolean teamClaimed = hasTeam && owner != null
                && storage.claimed(RewardClaimService.key(playerId, owner, node.id(), true));
        boolean claimed = (hasPlayer || hasTeam) && (!hasPlayer || playerClaimed) && (!hasTeam || teamClaimed);
        return new NodeView(node, owner, progress,
                hasPlayer && rewards.eligible(playerId, node, owner, progress, false) && !playerClaimed,
                hasTeam && rewards.eligible(playerId, node, owner, progress, true) && !teamClaimed,
                claimed);
    }

    @Override
    public ClaimOutcome claimAll(Player player) {
        return autoClaim(player, true, false, false);
    }

    @Override
    public ClaimOutcome claimNode(Player player, String nodeId) {
        var node = catalog.nodes().get(nodeId);
        if (node == null) return new ClaimOutcome(0, 0);
        UUID id = player.getUniqueId();
        int[] totals = new int[2];
        claimView(player, view(id, node), true, totals);

        // Also check tab completion reward for this node's tab and attained point milestones
        var tab = catalog.tabs().get(node.tabId());
        if (tab != null && !tab.rewards().isEmpty() && isTabEnabled(tab) && isTabCompleted(tab, id)) {
            claimTabReward(player, tab, true, totals);
        }
        int points = totalPoints(id);
        claimMilestones(player, points, true, totals);

        if (totals[0] > 0 || totals[1] > 0) refreshSnapshot(player);
        return new ClaimOutcome(totals[0], totals[1]);
    }

    private int totalPoints(UUID playerId) {
        int points = 0;
        for (var node : catalog.nodes().values()) {
            if (!isEnabled(node)) continue;
            var progress = storage.progress(owner(node, playerId), node.id());
            if (progress != null && progress.done()) {
                points = Math.clamp((long) points + node.points(), 0, Integer.MAX_VALUE);
            }
        }
        return points;
    }

    private boolean isTabCompleted(AdvancementTabDef tab, UUID playerId) {
        var tabNodes = catalog.tabNodes().getOrDefault(tab.id(), List.of());
        boolean anyEnabled = false;
        for (var n : tabNodes) {
            if (!isEnabled(n)) continue;
            anyEnabled = true;
            if (!done(playerId, n.id())) return false;
        }
        return anyEnabled;
    }

    private ClaimOutcome autoClaim(Player player, boolean manual, boolean notifyClaimed, boolean notifyOverflow) {
        UUID id = player.getUniqueId();
        int[] totals = new int[2];
        int points = 0;
        var completedTabs = new HashMap<String, Boolean>();
        for (var view : nodes(id)) {
            var node = view.node();
            var tab = catalog.tabs().get(node.tabId());
            if (tab != null && !tab.rewards().isEmpty() && isEnabled(node)) {
                completedTabs.merge(tab.id(), view.done(), (left, right) -> left && right);
            }
            if (view.done() && isEnabled(node)) {
                points = Math.clamp((long) points + node.points(), 0, Integer.MAX_VALUE);
            }
            claimView(player, view, manual, totals);
        }
        for (var entry : completedTabs.entrySet()) {
            if (!entry.getValue()) continue;
            var tab = catalog.tabs().get(entry.getKey());
            if (tab == null || !isTabEnabled(tab)) continue;
            claimTabReward(player, tab, manual, totals);
        }
        claimMilestones(player, points, manual, totals);
        if (totals[0] > 0 || totals[1] > 0) refreshSnapshot(player);
        if (notifyClaimed && totals[0] > 0 && messages != null) {
            messages.sendArgs(player, "advancement.claimed", "count", totals[0]);
        }
        if (notifyOverflow && totals[1] > 0 && messages != null) {
            messages.sendArgs(player, "advancement.overflow", "count", totals[1]);
        }
        return new ClaimOutcome(totals[0], totals[1]);
    }

    private void claimTabReward(Player player, AdvancementTabDef tab, boolean manual, int[] totals) {
        var context = actionLibrary.enrich(EvalContext.of(host, player));
        if ((!tab.permission().isBlank() && !player.hasPermission(tab.permission()))
                || !tab.requirements().test(context)) {
            return;
        }
        UUID id = player.getUniqueId();
        Owner tabOwner = tabOwner(tab, id);
        Component title = bridge != null ? bridge.render(player, tab.title()) : Component.text(tab.title());
        var result = rewards.claimTab(player, tab, tabOwner, title, settings.claimMode(), settings.overflowChannel(),
                manual, () -> catalog.tabs().get(tab.id()) == tab && isTabEnabled(tab) && isTabCompleted(tab, id));
        recordClaimResult(result, manual, settings.claimMode(), totals);
    }

    private void claimMilestones(Player player, int attained, boolean manual, int[] totals) {
        for (PointMilestoneDef milestone : catalog.milestones()) {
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

    public void requestRefresh(Player player, boolean toast) {
        requestRefresh(player, toast, false);
    }

    private void requestRefresh(Player player, boolean toast, boolean includeProjections) {
        if (closed) return;
        if (Bukkit.getServer() == null) {
            refresh(player, toast, includeProjections);
            return;
        }
        UUID id = player.getUniqueId();
        var incoming = new RefreshRequest(toast, includeProjections);
        boolean[] scheduled = {false};
        refreshes.compute(id, (_, previous) -> {
            if (previous == null) {
                scheduled[0] = true;
                return incoming;
            }
            return previous.merge(incoming);
        });
        if (!scheduled[0]) return;
        scheduler.runForEntityLater(player, () -> {
            RefreshRequest request = refreshes.remove(id);
            if (!closed && request != null) refresh(player, request.toast(), request.projections());
        }, () -> refreshes.remove(id), 1);
    }

    @Override
    public void refresh(Player player, boolean toast) {
        refresh(player, toast, false);
    }

    private void refresh(Player player, boolean toast, boolean includeProjections) {
        var definition = catalog;
        UUID id = player.getUniqueId();
        var all = new ArrayList<NodeView>(definition.nodes().size());
        for (var node : definition.nodes().values()) {
            if (isNodeEffectivelyEnabled(definition, node)) {
                all.add(view(id, node));
            }
        }
        Profile profile = updateSnapshot(player, definition, all);
        boolean showToast = toast && !profile.muted();
        if (bridge != null) {
            bridge.sync(player, definition, settings, all, profile, showToast, this::isTabEnabled, this::isEnabled);
        }
        if (includeProjections) syncProjections(player, showToast);
    }

    private void refreshSnapshot(Player player) {
        var definition = catalog;
        UUID id = player.getUniqueId();
        var all = new ArrayList<NodeView>(definition.nodes().size());
        for (var node : definition.nodes().values()) {
            if (isNodeEffectivelyEnabled(definition, node)) {
                all.add(view(id, node));
            }
        }
        updateSnapshot(player, definition, all);
    }

    private Profile updateSnapshot(Player player, Catalog definition, List<NodeView> activeNodes) {
        UUID id = player.getUniqueId();
        int points = 0;
        var doneSet = new HashSet<String>();
        for (var view : activeNodes) {
            if (view.done()) {
                doneSet.add(view.node().id());
                points = Math.clamp((long) points + view.node().points(), 0, Integer.MAX_VALUE);
            }
        }
        rebuildPlayerInterest(id, definition, activeNodes, doneSet);
        int unclaimedMilestones = unclaimedMilestones(definition, id, points);
        Profile profile;
        OwnerIndexSnapshot snapshot;
        synchronized (lock(id)) {
            var old = storage.profile(id);
            snapshot = OwnerIndexSnapshot.build(player, activeNodes, old.pinnedRef(), bridge,
                    unclaimedMilestones, storage.firstClears());
            profile = new Profile(id, player.getName(), snapshot.global().points(), snapshot.global().completed(),
                    old.pinnedRef(), old.discovered(), old.muted());
            if (!old.equals(profile)) storage.profile(profile);
        }
        views.put(id, snapshot);
        return profile;
    }

    boolean isPlayerInterested(UUID playerId, String triggerId) {
        return interestIndex.isInterested(playerId, bus.slotOf(triggerId));
    }

    private void rebuildPlayerInterest(UUID playerId, Catalog definition, List<NodeView> activeNodes, Set<String> doneSet) {
        var bits = new BitSet();
        int repetitiveSlot = -1;
        for (var view : activeNodes) {
            if (view.done() || view.owner() == null) continue;
            var node = view.node();
            if (!parentsCompleteFast(node, doneSet)) continue;
            var objectivesList = node.objectives();
            var progress = view.progress();
            for (int i = 0; i < objectivesList.size(); i++) {
                var spec = objectivesList.get(i);
                if (InteractiveTriggerChannel.isInteractive(spec.triggerId())) continue;
                if (spec.mode() != ObjectiveMode.STATEFUL_VALUE && progress != null && progress.current(i) >= spec.target()) {
                    continue;
                }
                bits.set(bus.slotOf(spec.triggerId()));
                if (PapiObjective.ID.equals(spec.triggerId())) {
                    if (repetitiveSlot < 0) repetitiveSlot = bus.slotOf(RepetitiveChannel.PLAYER);
                    bits.set(repetitiveSlot);
                }
            }
        }
        playerInterest.put(playerId, bits);
    }

    private static boolean parentsCompleteFast(AdvancementNodeDef node, Set<String> doneSet) {
        int needed = node.rules().minParents();
        if (needed == 0) return true;
        for (String parent : node.parents()) {
            if (doneSet.contains(parent) && --needed == 0) return true;
        }
        return false;
    }

    private int unclaimedMilestones(Catalog definition, UUID player, int points) {
        int count = 0;
        for (PointMilestoneDef milestone : definition.milestones()) {
            if (milestone.points() > points) break;
            if (!milestone.rewards().isEmpty()
                    && !storage.claimed(new Claim("MILESTONE", player, milestone.claimKey()))) {
                count++;
            }
        }
        return count;
    }

    private void discover(Player player, String tabId) {
        var tab = catalog.tabs().get(tabId);
        if (tab == null || !tab.discoverOnTrigger()) return;
        UUID id = player.getUniqueId();
        synchronized (lock(id)) {
            var previous = storage.profile(id);
            if (previous.discovered().contains(tabId)) return;
            var updated = new HashSet<>(previous.discovered());
            updated.add(tabId);
            storage.profile(new Profile(id, previous.name(), previous.points(), previous.completed(),
                    previous.pinnedRef(), updated, previous.muted()));
        }
    }

    @Override
    public boolean setPinnedRef(Player player, @Nullable String opaqueRef) {
        if (opaqueRef != null && (opaqueRef.isBlank() || opaqueRef.length() > 96)) return false;
        UUID id = player.getUniqueId();
        synchronized (lock(id)) {
            var previous = storage.profile(id);
            storage.profile(new Profile(id, previous.name(), previous.points(), previous.completed(),
                    opaqueRef, previous.discovered(), previous.muted()));
        }
        refreshSnapshot(player);
        return true;
    }

    @Override
    public @Nullable String pinnedRef(UUID playerId) {
        return storage.profile(playerId).pinnedRef();
    }

    @Override
    public boolean setToastMuted(Player player, boolean muted) {
        UUID id = player.getUniqueId();
        synchronized (lock(id)) {
            var old = storage.profile(id);
            storage.profile(new Profile(id, old.name(), old.points(), old.completed(),
                    old.pinnedRef(), old.discovered(), muted));
        }
        urgency();
        return muted;
    }

    @Override
    public boolean isToastMuted(UUID playerId) {
        return storage.profile(playerId).muted();
    }

    @Override
    public Optional<FirstClearRecord> firstClear(String nodeId) {
        return storage.firstClear(nodeId);
    }

    @Override
    public CompletableFuture<Boolean> clearFirstClear(String nodeId) {
        var future = new CompletableFuture<Boolean>();
        runAsyncOrInline(() -> {
            try {
                boolean cleared = storage.clearFirstClear(nodeId);
                if (cleared && Bukkit.getServer() != null) {
                    Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false, false));
                }
                future.complete(cleared);
            } catch (SQLException | RuntimeException error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    @Override
    public boolean setProgress(UUID playerId, String nodeId, @Nullable Integer objectiveIndex,
                               double amount, boolean relative) {
        var node = catalog.nodes().get(nodeId);
        if (node == null || !Double.isFinite(amount) || (!relative && amount < 0)) return false;
        if (objectiveIndex != null && (objectiveIndex < 0 || objectiveIndex >= node.objectives().size())) return false;
        var owner = owner(node, playerId);
        if (owner == null) return false;
        long now = System.currentTimeMillis();
        boolean[] completed = {false};
        boolean[] newlyCompleted = {false};
        double[] lastDelta = {0.0, 0.0};
        int lastIdx = objectiveIndex != null ? objectiveIndex : 0;
        synchronized (lock(owner)) {
            storage.update(owner, nodeId, old -> {
                var objectivesList = node.objectives();
                var values = new ArrayList<Double>(objectivesList.size());
                for (int i = 0; i < objectivesList.size(); i++) {
                    double cur = old == null ? 0.0 : old.current(i);
                    if (objectiveIndex == null || objectiveIndex == i) {
                        double next = Math.clamp(relative ? cur + amount : amount, 0.0, objectivesList.get(i).target());
                        if (i == lastIdx) {
                            lastDelta[0] = cur;
                            lastDelta[1] = next;
                        }
                        values.add(next);
                    } else {
                        values.add(cur);
                    }
                }
                boolean wasDone = old != null && old.done();
                boolean done = node.goalsComplete(values);
                completed[0] = done;
                newlyCompleted[0] = !wasDone && done;
                long completedAt = done ? (wasDone ? old.completedAt() : now) : 0;
                UUID completedBy = done ? (wasDone ? old.completedBy() : playerId) : null;
                return new Progress(values, completedAt, completedBy, old == null ? 1 : old.version() + 1);
            });
        }
        Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        if (newlyCompleted[0]) {
            onProgressChanged(online, node, owner, lastIdx, lastDelta[0], lastDelta[1], true, now, false);
        } else {
            notifyOwner(owner, online, false, completed[0]);
            urgency();
        }
        return true;
    }

    @Override
    public boolean grant(UUID playerId, String nodeId) {
        var node = catalog.nodes().get(nodeId);
        var owner = node == null ? null : owner(node, playerId);
        if (owner == null) return false;
        long now = System.currentTimeMillis();
        boolean[] newlyCompleted = {false};
        synchronized (lock(owner)) {
            storage.update(owner, nodeId, old -> {
                boolean wasDone = old != null && old.done();
                newlyCompleted[0] = !wasDone;
                var values = node.objectives().stream().map(ObjectiveSpec::target).toList();
                return new Progress(values, wasDone ? old.completedAt() : now,
                        wasDone ? old.completedBy() : playerId, old == null ? 1 : old.version() + 1);
            });
        }
        Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        if (newlyCompleted[0]) {
            double target0 = node.objectives().getFirst().target();
            onProgressChanged(online, node, owner, 0, 0.0, target0, true, now, false);
        } else {
            notifyOwner(owner, online, false, true);
        }
        return true;
    }

    @Override
    public boolean revoke(UUID playerId, String nodeId) {
        var node = catalog.nodes().get(nodeId);
        var owner = node == null ? null : owner(node, playerId);
        if (owner == null) return false;
        synchronized (lock(owner)) {
            storage.update(owner, nodeId, _ -> null);
        }
        playerInterest.remove(playerId);
        urgency();
        Player online = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        notifyOwner(owner, online, false, false);
        return true;
    }

    @Override
    public CompletableFuture<Void> resetScope(ScopeType scope, Object scopeKey, ResetOptions options) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeKey, "scopeKey");
        Objects.requireNonNull(options, "options");
        Object normalized = ScopedStateStore.normalizeScopeKey(scope, scopeKey);
        var owner = new Owner(scope, normalized);
        var future = new CompletableFuture<Void>();
        runAsyncOrInline(() -> {
            try {
                synchronized (lock(owner)) {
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

    @Override
    public CompletableFuture<Void> resetClaims(String claimScope, Object claimerKey, @Nullable String nodeId) {
        Objects.requireNonNull(claimScope, "claimScope");
        Objects.requireNonNull(claimerKey, "claimerKey");
        Object normalized = Claim.normalizeClaimerKey(claimScope, claimerKey);
        var future = new CompletableFuture<Void>();
        runAsyncOrInline(() -> {
            try {
                storage.clearClaims(claimScope, normalized, nodeId);
                if (Bukkit.getServer() != null) {
                    if ("PLAYER".equals(claimScope) || "MILESTONE".equals(claimScope)) {
                        if (normalized instanceof UUID uuid) {
                            Player online = Bukkit.getPlayer(uuid);
                            if (online != null) requestRefresh(online, false, false);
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

    private void onScopeEvent(ScopeRegistry.ScopeEvent event) {
        if (closed) return;
        switch (event.change()) {
            case JOINED -> {
                if (event.playerId() != null) memberChanged(event.playerId());
            }
            case LEFT -> {
                UUID leavingPlayer = event.playerId();
                var affectedNodes = new ArrayList<AdvancementNodeDef>();
                for (var node : catalog.nodes().values()) {
                    if (node.scope() == event.scope() && node.leavePolicy() != MemberLeavePolicy.KEEP) {
                        affectedNodes.add(node);
                    }
                }
                if (!affectedNodes.isEmpty()) {
                    var owner = new Owner(event.scope(), event.scopeKey());
                    runAsyncOrInline(() -> {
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
                                    synchronized (lock(owner)) {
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
                for (var node : catalog.nodes().values()) {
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
                    runAsyncOrInline(() -> {
                        try {
                            for (var node : nodesToReset) {
                                var opts = ResetOptions.node(node.id(), false);
                                synchronized (lock(owner)) {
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

    private void refreshScopeMembers(ScopeType scope, Object scopeKey) {
        if (Bukkit.getServer() == null) return;
        for (UUID memberId : scopes.onlineMembers(scope, scopeKey)) {
            playerInterest.remove(memberId);
            memberChanged(memberId);
        }
    }

    public void memberChanged(UUID playerId) {
        playerInterest.remove(playerId);
        if (Bukkit.getServer() == null) return;
        var online = Bukkit.getPlayer(playerId);
        if (online != null) {
            scheduler.runForEntity(online, () -> {
                if (closed || !online.isOnline()) return;
                scan(online);
                refresh(online, false, false);
                autoClaim(online, false, false, false);
            }, null);
        }
    }

    private Object lock(Object key) {
        return persistenceLocks.get(Math.floorMod(key.hashCode(), persistenceLocks.size()));
    }

    private void runAsyncOrInline(Runnable task) {
        if (Bukkit.getServer() != null) {
            scheduler.runAsync(task);
        } else {
            task.run();
        }
    }

    private void urgency() {
        if (Bukkit.getServer() == null) return;
        if (flushScheduled.compareAndSet(false, true)) {
            scheduler.runAsync(() -> {
                flushScheduled.set(false);
                maintain();
            });
        }
    }

    void maintain() {
        if (closed) return;
        synchronized (maintenanceLock) {
            try {
                long version = storage.leaderboardVersion();
                long teamVersion = storage.teamLeaderboardVersion();
                storage.flush();
                if (version != rankedVersion) {
                    leaderboard = storage.leaderboard(100);
                    rankedVersion = version;
                }
                if (teamVersion != teamRankedVersion) {
                    var nodePoints = new HashMap<String, Integer>();
                    for (var node : catalog.nodes().values()) {
                        nodePoints.put(node.id(), node.points());
                    }
                    var islandBoard = storage.teamLeaderboard(ScopeType.ISLAND, nodePoints,
                            key -> scopes.displayName(ScopeType.ISLAND, key), 100);
                    var teamBoard = storage.teamLeaderboard(ScopeType.TEAM, nodePoints,
                            key -> scopes.displayName(ScopeType.TEAM, key), 100);
                    synchronized (teamLeaderboards) {
                        teamLeaderboards.put(ScopeType.ISLAND, islandBoard);
                        teamLeaderboards.put(ScopeType.TEAM, teamBoard);
                    }
                    teamRankedVersion = teamVersion;
                }
            } catch (SQLException | RuntimeException error) {
                host.getSLF4JLogger().warn("Advancement storage flush failed", error);
            }
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        if (closed) return;
        closed = true;
        if (maintenance != null) maintenance.cancel();
        HandlerList.unregisterAll(this);
        if (papiRepetitiveSub != null) {
            papiRepetitiveSub.close();
            papiRepetitiveSub = null;
        }
        spatial.forEach(TriggerBus.Subscription::close);
        spatial.clear();
        subscriptions.values().forEach(TriggerBus.Subscription::close);
        subscriptions.clear();
        for (AutoCloseable handle : engineHandles) {
            try {
                handle.close();
            } catch (Exception error) {
                host.getSLF4JLogger().warn("Failed to close advancement engine handle", error);
            }
        }
        engineHandles.clear();
        if (bridge != null) bridge.close();
        storage.close();
        packs.clear();
        packHandles.clear();
        views.clear();
        refreshes.clear();
        playerInterest.clear();
        enabledOverrides.clear();
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, AdvancementEngine.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    /** Optional bridge to {@code aether-economy}; class-loaded only when {@code ECONOMY_PRESENT} is true. */
    private static final class EconomyBridge {
        record CurrencyCheck(@Nullable String currencyKey, BigDecimal amount) {}

        private static @Nullable com.aether.economy.ledger.CurrencySpec resolveCurrency(
                com.aether.economy.ledger.EconomyLedgerService ledger,
                @Nullable String currencyKey
        ) {
            if (currencyKey == null) return ledger.currencies().primary();
            return ledger.currencies().find(currencyKey).orElse(null);
        }

        private static @Nullable Map<com.aether.economy.ledger.CurrencySpec, Long> aggregate(
                com.aether.economy.ledger.EconomyLedgerService ledger,
                List<CurrencyCheck> checks
        ) {
            var totals = new LinkedHashMap<com.aether.economy.ledger.CurrencySpec, Long>();
            for (var check : checks) {
                var spec = resolveCurrency(ledger, check.currencyKey());
                if (spec == null) return null;
                long minor;
                try {
                    minor = check.amount().movePointRight(spec.scale()).longValueExact();
                } catch (ArithmeticException overflow) {
                    return null;
                }
                if (minor <= 0) return null;
                totals.merge(spec, minor, Math::addExact);
            }
            return totals;
        }

        static boolean hasAllCurrencies(Plugin host, Player player, List<CurrencyCheck> checks) {
            if (host.getServer() == null) return false;
            var ledger = host.getServer().getServicesManager().load(com.aether.economy.ledger.EconomyLedgerService.class);
            if (ledger == null) return false;
            var totals = aggregate(ledger, checks);
            if (totals == null) return false;
            var account = com.aether.economy.ledger.AccountId.player(player.getUniqueId());
            for (var entry : totals.entrySet()) {
                if (ledger.balanceMinor(account, entry.getKey().id()) < entry.getValue()) return false;
            }
            return true;
        }

        static boolean deductAllCurrencies(Plugin host, Player player, List<CurrencyCheck> checks, String reason) {
            if (host.getServer() == null) return false;
            var ledger = host.getServer().getServicesManager().load(com.aether.economy.ledger.EconomyLedgerService.class);
            if (ledger == null) return false;
            var totals = aggregate(ledger, checks);
            if (totals == null || totals.isEmpty()) return false;
            UUID playerId = player.getUniqueId();
            var playerAccount = com.aether.economy.ledger.AccountId.player(playerId);
            var sink = com.aether.economy.ledger.AccountId.taxSink("aether-advancement");
            var legs = new ArrayList<com.aether.economy.ledger.LedgerLeg>(totals.size() * 2);
            for (var entry : totals.entrySet()) {
                var spec = entry.getKey();
                long minor = entry.getValue();
                legs.add(new com.aether.economy.ledger.LedgerLeg(playerAccount, spec.id(), -minor, true, spec.maxBalanceMinor()));
                legs.add(new com.aether.economy.ledger.LedgerLeg(sink, spec.id(), minor, false, Long.MAX_VALUE));
            }
            var receipt = ledger.executeAtomic(new com.aether.economy.ledger.MultiLegTransfer(
                    UUID.randomUUID(),
                    com.aether.economy.ledger.TxChannel.ADMIN,
                    host.getName(),
                    playerId,
                    legs,
                    false,
                    reason));
            return receipt.success();
        }
    }
}
