package com.aether.advancement;

import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ParamSpec;
import com.aether.advancement.config.AdvancementPack;
import com.aether.advancement.config.AdvancementValidator;
import com.aether.advancement.config.AdvancementValidator.Catalog;
import com.aether.advancement.config.AdvancementValidator.ObjectiveRef;
import com.aether.advancement.config.AdvancementValidator.ValidationOutcome;
import com.aether.advancement.config.DeclarativeAdvancementLoader.Settings;
import com.aether.action.delivery.DeliveryResult;
import com.aether.action.delivery.DeliveryRouter;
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
import com.aether.objective.InteractiveSettlement;
import com.aether.objective.InteractiveTriggerChannel;
import com.aether.objective.ObjectiveEvaluator;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveRegistry;
import com.aether.objective.ObjectiveRuntimeBinding;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.ObjectiveValidator;
import com.aether.objective.PapiObjective;
import com.aether.objective.SubmitOutcome;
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
import com.aether.runtime.PaperRuntime;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderModuleBuilder;
import com.aether.trigger.TriggerService;
import com.aether.trigger.action.TriggerActionLibrary;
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
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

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
import java.util.stream.IntStream;

public final class AdvancementEngine implements AdvancementService, Listener, AutoCloseable {
    private record Definition(AdvancementPack pack, Settings settings) {}

    private record RefreshRequest(boolean toast) {
        RefreshRequest merge(RefreshRequest other) {
            return new RefreshRequest(toast || other.toast);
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
    private final ObjectiveRegistry objectives;
    private final TeamPolicyRegistry teamPolicies = new TeamPolicyRegistry();
    private final ObjectiveRuntimeBinding runtimeBinding;
    private final AdvancementClaimCoordinator claimCoordinator;
    private final AdvancementScopeLifecycle scopeLifecycle;

    private final Map<Object, Definition> packs = new LinkedHashMap<>();
    private final Map<Object, AutoCloseable> packHandles = new HashMap<>();
    private final List<AutoCloseable> engineHandles = new ArrayList<>();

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
                new AdvancementSyncBridge(host, messages), true);
    }

    /** Package-private constructor for deterministic unit tests without live Paper/PacketEvents server. */
    AdvancementEngine(Plugin host, AdvancementStorage storage, @Nullable MessageBundle messages,
                      TriggerBus bus, ScopeRegistry scopes, TriggerActionLibrary actionLibrary,
                      @Nullable AdvancementSyncBridge bridge) throws SQLException {
        this(host, storage, messages, bus, scopes, actionLibrary, null, bridge, false);
    }

    private AdvancementEngine(Plugin host, AdvancementStorage storage, @Nullable MessageBundle messages,
                              TriggerBus bus, ScopeRegistry scopes, TriggerActionLibrary actionLibrary,
                              @Nullable TriggerService triggers, @Nullable AdvancementSyncBridge bridge,
                              boolean attachServerHooks) throws SQLException {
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
        this.leaderboard = storage.leaderboard(100);
        this.teamLeaderboards.put(ScopeType.ISLAND, TeamLeaderboard.EMPTY);
        this.teamLeaderboards.put(ScopeType.TEAM, TeamLeaderboard.EMPTY);
        this.rewards = new RewardClaimService(host, storage, scopes, teamPolicies, delivery, actionLibrary::enrich);
        this.runtimeBinding = new ObjectiveRuntimeBinding(
                host, bus, triggers == null ? null : triggers.spatial(), interestIndex,
                this::onSignal, player -> evaluatePapi(player, true));
        this.claimCoordinator = new AdvancementClaimCoordinator(this, host, storage, rewards, actionLibrary, bridge, messages);
        this.scopeLifecycle = new AdvancementScopeLifecycle(this, host, storage, scopes, scheduler);

        engineHandles.addAll(ObjectiveValidator.ensureChannelsDeclared(host, bus));

        registerActionWords();

        engineHandles.add(scopes.listen(host, scopeLifecycle::onScopeEvent));

        if (attachServerHooks && host.getServer() != null) {
            this.maintenance = scheduler.runAsyncTimer(_ -> maintain(), 2, 2, TimeUnit.SECONDS);
            host.getServer().getPluginManager().registerEvents(this, host);
        } else {
            this.maintenance = null;
        }
    }

    private void registerActionWords() {
        var registry = actionLibrary.registry();
        String ns = "aether_advancement";
        engineHandles.add(registry.register(ConditionType.of(ActionKeys.of(ns, "adv_done"), "progress",
                (ctx, raw) -> ctx.player() != null && done(ctx.player().getUniqueId(), raw.trim()),
                ParamSpec.ref("node", true, "advancement"))));
        engineHandles.add(registry.register(ActionType.progress(ActionKeys.of(ns, "grant_adv"), raw -> ctx -> {
            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
            String nodeId = ctx.expand(raw).trim();
            return grant(ctx.player().getUniqueId(), nodeId)
                    ? ActionResult.CONTINUE : ActionResult.fail("ADVANCEMENT_NOT_FOUND", null);
        }, ParamSpec.ref("node", true, "advancement"))));
        engineHandles.add(registry.register(ActionType.progress(ActionKeys.of(ns, "revoke_adv"), raw -> ctx -> {
            if (ctx.player() == null) return ActionResult.fail("PLAYER_REQUIRED", null);
            String nodeId = ctx.expand(raw).trim();
            return revoke(ctx.player().getUniqueId(), nodeId)
                    ? ActionResult.CONTINUE : ActionResult.fail("ADVANCEMENT_NOT_FOUND", null);
        }, ParamSpec.ref("node", true, "advancement"))));
        engineHandles.add(registry.register(ActionType.progress(ActionKeys.of(ns, "reset_adv"), raw -> ctx -> {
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
        }, ParamSpec.ref("node", false, "advancement"))));
        engineHandles.add(registry.register(ActionType.feedback(ActionKeys.of(ns, "toast"), raw -> ctx -> {
            if (bridge == null) return ActionResult.fail("TOAST_UNAVAILABLE", null);
            return bridge.toast(ctx.player(), ctx.expand(raw));
        }, ParamSpec.miniMessage("message", true))));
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
        var spatialRegs = collectSpatialRegistrations(replacement);
        runtimeBinding.reconfigure(replacement.triggers().keySet(), spatialRegs, hasActivePapi(replacement));
        catalog = replacement;
        settings = global == null ? Settings.DEFAULT : global.settings;
        if (bridge != null) bridge.configure(replacement, settings.hideVanillaTabs());
        playerInterest.clear();
        replacement.warnings().forEach(warning -> host.getSLF4JLogger().warn("{}", warning));
        if (Bukkit.getServer() != null) {
            Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false));
        }
    }

    private boolean hasActivePapi(Catalog targetCatalog) {
        for (ObjectiveRef ref : targetCatalog.triggers().getOrDefault(PapiObjective.ID, List.of())) {
            if (isNodeEffectivelyEnabled(targetCatalog, ref.node())) {
                return true;
            }
        }
        return false;
    }

    private static List<ObjectiveRuntimeBinding.SpatialRegistration> collectSpatialRegistrations(Catalog targetCatalog) {
        var list = new ArrayList<ObjectiveRuntimeBinding.SpatialRegistration>();
        for (String channel : List.of(SpatialRegionChannel.ENTER, SpatialRegionChannel.LEAVE, SpatialRegionChannel.REACH)) {
            for (ObjectiveRef ref : targetCatalog.triggers().getOrDefault(channel, List.of())) {
                var definition = ref.node().objectives().get(ref.index());
                list.add(new ObjectiveRuntimeBinding.SpatialRegistration(
                        "adv:" + ref.node().objectiveId(ref.index()), channel, definition.params()));
            }
        }
        return list;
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
    public void setEnabledOverride(String id, @Nullable Boolean enabled) {
        Objects.requireNonNull(id, "id");
        if (enabled == null) {
            enabledOverrides.remove(id);
        } else {
            enabledOverrides.put(id, enabled);
        }
        runtimeBinding.syncPapi(hasActivePapi(catalog));
        playerInterest.clear();
        if (Bukkit.getServer() != null) {
            Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false));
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

    boolean isNodeEffectivelyEnabled(Catalog snapshot, AdvancementNodeDef node) {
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
            refresh(player, false);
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
            TriggerSignal sampleSignal = ObjectiveEvaluator.sampleStateful(objective, player, objectives);
            if (sampleSignal != null) {
                apply(ref, sampleSignal, false);
            }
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
            if (target != null) {
                String baseId = ref.node().objectiveId(ref.index());
                if (!target.equals(baseId) && !target.equals("adv:" + baseId)) continue;
            }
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
            if (checkTeamContribution(node, owner, id) != null) return;
        }
        var previous = storage.progress(owner, node.id());
        if (previous != null && previous.done()) return;
        if (!requirements(node, player, signal)) return;
        double current = previous == null ? 0.0 : previous.current(ref.index());
        double nextValue = ObjectiveEvaluator.evaluateSignal(objective, current, signal, signal, player);
        if (!Double.isFinite(nextValue)) return;
        boolean replace = objective.mode() == ObjectiveMode.STATEFUL_VALUE;
        advance(player, node, owner, ref.index(), replace ? nextValue : nextValue - current, replace, toast);
    }

    @Nullable String checkTeamContribution(AdvancementNodeDef node, Owner owner, UUID playerId) {
        if (owner.type() != ScopeType.ISLAND && owner.type() != ScopeType.TEAM) return null;
        var policy = teamPolicies.find(owner.type()).orElse(null);
        if (policy == null) return null;
        if (!policy.canContribute(playerId, owner.scopeKey())) return SubmitOutcome.REASON_CONTRIBUTE_DENIED;
        if (node.minOnlineRatio() > 0 && policy.onlineRatio(owner.scopeKey()) < node.minOnlineRatio()) {
            return SubmitOutcome.REASON_ONLINE_RATIO;
        }
        return null;
    }

    boolean requirements(AdvancementNodeDef node, Player player, EvalContext context) {
        var tab = catalog.tabs().get(node.tabId());
        return tab != null && isTabEnabled(tab) && isEnabled(node)
                && (tab.permission().isBlank() || player.hasPermission(tab.permission()))
                && tab.requirements().test(context) && node.rules().requirements().test(context);
    }

    private boolean advance(Player player, AdvancementNodeDef node, Owner owner, int index, double delta,
                            boolean replace, boolean toast) {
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
                if (after == before) {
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

    void onProgressChanged(@Nullable Player player, AdvancementNodeDef node, Owner owner,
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

    EvalContext hookContext(Player player, AdvancementNodeDef node, Owner owner) {
        return actionLibrary.enrich(new RewardClaimService.ScopedContext(
                host, player, node.id(), owner, Map.of(RewardClaimService.SCOPE_KEY, owner.scopeKey())));
    }

    void runDeny(Player player, AdvancementNodeDef node, @Nullable Owner owner) {
        if (node.onDeny().isEmpty()) return;
        Owner effective = owner != null ? owner : new Owner(ScopeType.PLAYER, player.getUniqueId());
        node.onDeny().execute(hookContext(player, node, effective));
    }

    @Override
    public SubmitOutcome submit(Player player, String nodeId) {
        return submit(player, nodeId, null);
    }

    @Override
    public SubmitOutcome submit(Player player, String nodeId, @Nullable Integer objectiveIndex) {
        Objects.requireNonNull(player, "player");
        var snapshot = catalog;
        var node = snapshot.nodes().get(nodeId);
        if (closed || node == null) return SubmitOutcome.fail(SubmitOutcome.REASON_INVALID);
        if (!isNodeEffectivelyEnabled(snapshot, node)) return SubmitOutcome.fail(SubmitOutcome.REASON_DISABLED);
        if (objectiveIndex != null && (objectiveIndex < 0 || objectiveIndex >= node.objectives().size())) {
            return SubmitOutcome.fail(SubmitOutcome.REASON_INVALID);
        }
        UUID playerId = player.getUniqueId();
        if (!parentsComplete(snapshot, node, playerId)) return SubmitOutcome.fail(SubmitOutcome.REASON_LOCKED);
        var owner = owner(node, playerId);
        if (owner == null) return SubmitOutcome.fail(SubmitOutcome.REASON_LOCKED);

        String teamDenial = checkTeamContribution(node, owner, playerId);
        if (teamDenial != null) {
            runDeny(player, node, owner);
            return SubmitOutcome.fail(teamDenial);
        }
        var ctx = hookContext(player, node, owner);
        if (!requirements(node, player, ctx)) {
            runDeny(player, node, owner);
            return SubmitOutcome.fail(SubmitOutcome.REASON_DENIED);
        }

        List<Integer> touched;
        List<Double> beforeVals;
        List<Double> afterVals;
        boolean completed;
        long now = System.currentTimeMillis();
        boolean denied = false;
        String failReason = null;

        synchronized (lock(owner)) {
            if (!owner.equals(owner(node, playerId))) {
                return SubmitOutcome.fail(SubmitOutcome.REASON_LOCKED);
            }
            var old = storage.progress(owner, node.id());
            if (old != null && old.done()) {
                return SubmitOutcome.fail(SubmitOutcome.REASON_MAX_TIMES);
            }
            var objectivesList = node.objectives();
            var currentCriteria = new ArrayList<Double>(objectivesList.size());
            for (int i = 0; i < objectivesList.size(); i++) {
                currentCriteria.add(old == null ? 0.0 : old.current(i));
            }
            boolean hasInteractive;
            if (objectiveIndex != null) {
                var spec = objectivesList.get(objectiveIndex);
                hasInteractive = InteractiveTriggerChannel.isInteractive(spec.triggerId())
                        && currentCriteria.get(objectiveIndex) < spec.target();
            } else {
                hasInteractive = ObjectiveValidator.hasUnfinishedInteractive(objectivesList, currentCriteria);
            }
            if (!hasInteractive) {
                return SubmitOutcome.fail(SubmitOutcome.REASON_NO_INTERACTIVE);
            }

            long version = old == null ? 0L : old.version();
            var request = new InteractiveSettlement.Request(
                    host, player, actionLibrary, objectivesList, currentCriteria,
                    node::objectiveId, snapshot.scanners(),
                    "aether-advancement",
                    "adv/" + owner.type() + "/" + owner.serializedId() + "/" + node.id() + "/" + version,
                    "adv:" + node.id()
            );

            if (objectiveIndex == null && node.atomicSubmit()) {
                var res = InteractiveSettlement.settleAtomicBatch(request, 1, true, null);
                if (!res.succeeded()) {
                    denied = true;
                    failReason = SubmitOutcome.REASON_INSUFFICIENT;
                    touched = List.of();
                    beforeVals = List.of();
                    afterVals = List.of();
                    completed = false;
                } else {
                    touched = res.touchedIndices();
                    beforeVals = res.beforeCriteria();
                    afterVals = res.afterCriteria();
                    completed = node.goalsComplete(afterVals);
                }
            } else {
                var res = InteractiveSettlement.settleIncremental(request, objectiveIndex);
                if (!res.progressed()) {
                    denied = true;
                    failReason = SubmitOutcome.REASON_INSUFFICIENT;
                    touched = List.of();
                    beforeVals = List.of();
                    afterVals = List.of();
                    completed = false;
                } else {
                    touched = res.touchedIndices();
                    beforeVals = res.beforeCriteria();
                    afterVals = res.afterCriteria();
                    completed = node.goalsComplete(afterVals);
                }
            }

            if (!denied) {
                final List<Double> finalAfter = afterVals;
                final boolean finalCompleted = completed;
                storage.update(owner, node.id(), prev -> new Progress(
                        finalAfter, finalCompleted ? now : 0L, finalCompleted ? playerId : null,
                        prev == null ? 1 : prev.version() + 1));
            }
        }

        if (denied) {
            runDeny(player, node, owner);
            return SubmitOutcome.fail(failReason);
        }

        double totalContributed = 0.0;
        for (int idx : touched) {
            totalContributed += Math.max(0.0, afterVals.get(idx) - beforeVals.get(idx));
        }
        if (totalContributed > 0.0 && (node.trackContributions() || node.claimPolicy() == ClaimPolicy.CONTRIBUTED_MIN)) {
            storage.addContribution(owner, node.id(), playerId, totalContributed);
        }
        int lastIdx = touched.getLast();
        boolean async = PaperRuntime.isCurrentThreadAsync();
        for (int i = 0; i < touched.size() - 1; i++) {
            int idx = touched.get(i);
            PaperRuntime.callEvent(new AdvancementProgressEvent(
                    player, node, owner.type(), owner.scopeKey(), idx,
                    beforeVals.get(idx), afterVals.get(idx), node.objectives().get(idx).target(), async));
        }
        onProgressChanged(player, node, owner, lastIdx, beforeVals.get(lastIdx), afterVals.get(lastIdx),
                completed, now, true);
        return completed ? SubmitOutcome.ok(1, 0) : SubmitOutcome.partialProgress();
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
        requestRefresh(player, toast);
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

    @Nullable Owner tabOwner(AdvancementTabDef tab, UUID playerId) {
        return switch (tab.defaultScope()) {
            case PLAYER, SERVER -> new Owner(ScopeType.PLAYER, playerId);
            case ISLAND, TEAM -> {
                Object key = scopes.resolveScopeKey(tab.defaultScope(), playerId);
                yield key == null ? null : new Owner(tab.defaultScope(), key);
            }
        };
    }

    boolean parentsComplete(Catalog snapshot, AdvancementNodeDef node, UUID player) {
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
        return claimCoordinator.autoClaim(player, true, false, false);
    }

    @Override
    public ClaimOutcome claimNode(Player player, String nodeId) {
        return claimCoordinator.claimNode(player, nodeId);
    }

    ClaimOutcome autoClaim(Player player, boolean manual, boolean notifyClaimed, boolean notifyOverflow) {
        return claimCoordinator.autoClaim(player, manual, notifyClaimed, notifyOverflow);
    }

    static void recordClaimResult(DeliveryResult result, boolean manual, ClaimMode mode, int[] totals) {
        AdvancementClaimCoordinator.recordClaimResult(result, manual, mode, totals);
    }

    Settings currentSettings() {
        return settings;
    }

    boolean isClosed() {
        return closed;
    }

    void clearPlayerInterest(UUID playerId) {
        playerInterest.remove(playerId);
    }

    public void requestRefresh(Player player, boolean toast) {
        if (closed) return;
        if (Bukkit.getServer() == null) {
            refresh(player, toast);
            return;
        }
        UUID id = player.getUniqueId();
        var incoming = new RefreshRequest(toast);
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
            if (!closed && request != null) refresh(player, request.toast());
        }, () -> refreshes.remove(id), 1);
    }

    @Override
    public void refresh(Player player, boolean toast) {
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
    }

    void refreshSnapshot(Player player) {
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
                ObjectiveRuntimeBinding.markInterest(bits, bus, spec.triggerId());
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
                    Bukkit.getOnlinePlayers().forEach(player -> requestRefresh(player, false));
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
        return scopeLifecycle.resetScope(scope, scopeKey, options);
    }

    @Override
    public CompletableFuture<Void> resetClaims(String claimScope, Object claimerKey, @Nullable String nodeId) {
        return scopeLifecycle.resetClaims(claimScope, claimerKey, nodeId);
    }

    public void memberChanged(UUID playerId) {
        scopeLifecycle.memberChanged(playerId);
    }

    Object lock(Object key) {
        return persistenceLocks.get(Math.floorMod(key.hashCode(), persistenceLocks.size()));
    }

    void runAsyncOrInline(Runnable task) {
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
        runtimeBinding.close();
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
}
