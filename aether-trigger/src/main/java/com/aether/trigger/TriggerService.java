package com.aether.trigger;

import com.aether.action.TargetResolver;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.database.AetherDatabase;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.builtin.BrewingOwnerTracker;
import com.aether.trigger.builtin.ExternalSignalChannel;
import com.aether.trigger.builtin.RepetitiveChannel;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.builtin.VanillaTriggerChannels;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerDispatcher;
import com.aether.trigger.filter.PlacedBlockTracker;
import com.aether.trigger.meta.TriggerType;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import com.aether.trigger.target.TargetSelector;
import com.aether.trigger.variable.VariableRegistry;
import java.util.Map;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Clock;
import java.util.concurrent.TimeUnit;

public final class TriggerService implements Listener, AutoCloseable {
    private final Plugin host;
    private final AetherServiceHub hub;
    private final TriggerBus bus;
    private final TriggerDispatcher dispatcher;
    private final ScopeRegistry scopes = new ScopeRegistry();
    private final TriggerActionLibrary actions;
    private final VariableRegistry variables = new VariableRegistry();
    private final TargetSelector targets;
    private final PlacedBlockTracker placed;
    private final BrewingOwnerTracker brewing;
    private final RepetitiveChannel repetitive;
    private final SpatialRegionChannel spatial;
    private volatile @Nullable ScopedStateStore state;
    private @Nullable ScheduledTask flushTask;
    private boolean closed;

    public static TriggerService sharedOrLocal(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        return hub.engine(TriggerService.class, host -> new TriggerService(hub, host));
    }

    private TriggerService(AetherServiceHub hub, Plugin host) {
        this.host = host;
        this.hub = hub;
        bus = new TriggerBus(hub, host);
        dispatcher = new TriggerDispatcher(bus, scopes);
        placed = new PlacedBlockTracker(host);
        brewing = new BrewingOwnerTracker(host, bus);
        spatial = new SpatialRegionChannel(host, bus);
        actions = new TriggerActionLibrary(host, bus, scopes, this::state, variables);
        bus.contextBridge(actions.contextBridge());
        targets = new TargetSelector(host, scopes, actions);
        actions.registry().targetResolver(targets);
        host.getServer().getServicesManager().register(TargetResolver.class, targets, host, ServicePriority.Normal);
        var channels = bus.registrar(host);
        VanillaTriggerChannels.register(channels, placed, brewing, this::state);
        var posFacts = Map.of("world", "string", "x", "number", "y", "number", "z", "number");
        channels.register(TriggerType.builder(RepetitiveChannel.PLAYER, "system")
                .owner("aether").modes(TriggerType.MODE_ALL).facts(posFacts).build());
        channels.register(TriggerType.builder(RepetitiveChannel.SERVER, "system")
                .owner("aether").modes(TriggerType.MODE_ALL).build());
        channels.register(TriggerType.builder(SpatialRegionChannel.REACH, "spatial")
                .owner("aether").modes(TriggerType.MODE_ALL)
                .extra(
                        ParamSpec.of("world", ParamType.WORLD, true),
                        ParamSpec.decimal("x", true, 0.0, null, null),
                        ParamSpec.decimal("y", true, 64.0, null, null),
                        ParamSpec.decimal("z", true, 0.0, null, null),
                        ParamSpec.decimal("radius", true, 16.0, 0.5, 512.0)
                )
                .facts(posFacts).build());
        channels.register(TriggerType.builder(SpatialRegionChannel.ENTER, "spatial")
                .owner("aether").modes(TriggerType.MODE_ALL)
                .extra(
                        ParamSpec.of("world", ParamType.WORLD, true),
                        ParamSpec.string("region", false),
                        ParamSpec.of("min", ParamType.LOCATION, false),
                        ParamSpec.of("max", ParamType.LOCATION, false)
                )
                .facts(posFacts).build());
        channels.register(TriggerType.builder(SpatialRegionChannel.LEAVE, "spatial")
                .owner("aether").modes(TriggerType.MODE_ALL)
                .extra(
                        ParamSpec.of("world", ParamType.WORLD, true),
                        ParamSpec.string("region", false),
                        ParamSpec.of("min", ParamType.LOCATION, false),
                        ParamSpec.of("max", ParamType.LOCATION, false)
                )
                .facts(posFacts).build());
        channels.register(TriggerType.builder(ExternalSignalChannel.ID, "external")
                .owner("aether").modes(TriggerType.MODE_ALL)
                .subject(ParamSpec.list("id", true, ParamType.STRING))
                .facts(Map.of("id", "string")).build());
        repetitive = new RepetitiveChannel(host, bus);
        host.getServer().getPluginManager().registerEvents(this, host);
    }

    public synchronized ScopedStateStore installState(Plugin owner, AetherDatabase database) throws SQLException {
        if (closed || state != null) throw new IllegalStateException("Scoped state cannot be installed");
        var store = new ScopedStateStore(database, Clock.systemUTC());
        var stateScheduler = new AetherScheduler(owner);
        flushTask = stateScheduler.runAsyncTimer(_ -> {
            try {
                store.flush();
            } catch (SQLException | RuntimeException error) {
                host.getSLF4JLogger().warn("Scoped state flush failed", error);
            }
        }, 5, 5, TimeUnit.SECONDS);
        state = store;
        hub.track(owner, () -> uninstallState(store));
        scopes.listen(owner, event -> {
            if (event.change() != ScopeRegistry.Change.DELETED && event.change() != ScopeRegistry.Change.RESET) {
                return;
            }
            long deleteSeq;
            try {
                deleteSeq = store.clearScopeInMemory(event.scope(), event.scopeKey());
            } catch (IllegalStateException alreadyClosed) {
                return;
            }
            stateScheduler.runAsync(() -> {
                try {
                    store.deleteScopeFromStorage(event.scope(), event.scopeKey(), deleteSeq);
                } catch (SQLException | RuntimeException error) {
                    host.getSLF4JLogger().warn("Failed to delete scoped state for {}", event, error);
                }
            });
        });
        return store;
    }

    private synchronized void uninstallState(ScopedStateStore store) throws SQLException {
        if (state != store) return;
        state = null;
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        store.close();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var playerId = event.getPlayer().getUniqueId();
        spatial.forget(playerId);
        var store = state;
        if (store != null) store.evictScope(ScopeType.PLAYER, playerId);
    }

    public TriggerBus bus() { return bus; }
    public TriggerDispatcher dispatcher() { return dispatcher; }
    public ScopeRegistry scopes() { return scopes; }
    public VariableRegistry variables() { return variables; }
    public TriggerActionLibrary actions() { return actions; }
    public PlacedBlockTracker placedBlocks() { return placed; }
    public BrewingOwnerTracker brewingOwners() { return brewing; }
    public @Nullable ScopedStateStore state() { return state; }
    public RepetitiveChannel repetitive() { return repetitive; }
    public SpatialRegionChannel spatial() { return spatial; }

    @Override
    public void close() throws SQLException {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        HandlerList.unregisterAll(this);
        host.getServer().getServicesManager().unregister(TargetResolver.class, targets);
        repetitive.close();
        spatial.close();
        brewing.close();
        bus.close();
        placed.close();
        var store = state;
        if (store != null) uninstallState(store);
    }
}
