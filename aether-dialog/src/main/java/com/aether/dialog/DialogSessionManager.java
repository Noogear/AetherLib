package com.aether.dialog;

import com.aether.action.ActionResult;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.dialog.ast.DialogSpec.After;
import com.aether.dialog.ast.DialogSpec.Gate;
import com.aether.dialog.ast.DialogSpec.Redraw;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.text.placeholder.PlaceholderEvalScope;
import io.papermc.paper.dialog.DialogResponseView;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class DialogSessionManager implements Listener, AutoCloseable {
    static final class Session {
        final Player player;
        final CompiledDialog compiled;
        final Map<String, Object> variables;
        final Map<String, Object> liveValues = new HashMap<>();
        Consumer<DialogSession.VarSink> liveVars;
        final Map<String, Integer> pages = new HashMap<>();
        final Map<String, Map<String, Component>> optionLabels = new HashMap<>();
        final Session parent;
        final Runnable returnScreen;
        final boolean forceClose;
        String page;
        Map<String, Object> draft = Map.of();
        DialogSubmission submitted = DialogSubmission.EMPTY;
        Component error;
        volatile View view;
        boolean aside;
        boolean pending;
        boolean textInput;
        boolean inFlight;
        boolean committing;
        boolean committed;
        boolean dismissed;
        boolean cancelled;
        volatile long lastClick;
        long deadlineNanos;
        boolean expiryScheduled;

        Session(Player player, CompiledDialog compiled, Map<String, ?> variables,
                Session parent, Runnable returnScreen, boolean forceClose) {
            this.player = player;
            this.compiled = compiled;
            this.variables = new HashMap<>(variables);
            this.parent = parent;
            this.returnScreen = returnScreen;
            this.forceClose = forceClose;
            page = compiled.spec().options().defaultPage();
        }
    }

    record View(Session session, AtomicBoolean consumed, long deadline) {}

    private final Plugin plugin;
    private final DialogRegistry registry;
    private final AetherScheduler scheduler;
    private final ScreenOpener.Registry screens;
    private final DialogPresentationPolicy presentation;
    private final DialogClickProcessor clickProcessor;
    private final ConcurrentHashMap<UUID, Session> active = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public DialogSessionManager(Plugin plugin, DialogRegistry registry, DialogPresentationPolicy presentation) {
        this.plugin = plugin;
        this.registry = registry;
        this.presentation = presentation;
        registry.bindPlugin(plugin);
        scheduler = new AetherScheduler(plugin);
        screens = ScreenOpener.Registry.forPlugin(plugin);
        clickProcessor = new DialogClickProcessor(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    Plugin plugin() { return plugin; }
    AetherScheduler scheduler() { return scheduler; }
    DialogRegistry registry() { return registry; }
    ScreenOpener.Registry screens() { return screens; }

    public ConfigDiagnostics reload(Path directory) { return registry.reload(directory); }

    public boolean open(Player player, String id, Map<String, ?> variables, Runnable back) {
        return open(player, id, variables, back, null);
    }

    boolean open(Player player, String id, Map<String, ?> variables, Runnable back, Consumer<DialogSession.VarSink> liveVars) {
        if (closed || registry.compiled(id) == null) return false;
        Map<String, Object> snapshot = copyNonNull(variables);
        scheduler.runHereOrForEntity(player, () -> begin(player, id, snapshot, null, back, liveVars), null);
        return true;
    }

    static Map<String, Object> copyNonNull(Map<String, ?> source) {
        if (source == null || source.isEmpty()) return Map.of();
        Map<String, Object> copy = new HashMap<>(source.size());
        source.forEach((k, v) -> { if (k != null && v != null) copy.put(k, v); });
        return copy;
    }

    public void redraw(Player player) {
        scheduler.runHereOrForEntity(player, () -> {
            var session = active.get(player.getUniqueId());
            if (session != null) render(session, false);
        }, null);
    }

    public void close(Player player) {
        scheduler.runHereOrForEntity(player, () -> {
            var session = active.get(player.getUniqueId());
            if (session != null) close(session, false);
        }, null);
    }

    private void begin(Player player, String id, Map<String, ?> variables, Session parent, Runnable back,
                       Consumer<DialogSession.VarSink> liveVars) {
        if (closed) return;
        var snapshot = registry.snapshot();
        var compiled = snapshot.dialogs().get(id);
        if (compiled == null) return;
        var capability = presentation.capability(player);
        while (capability != DialogPresentationPolicy.Capability.JAVA && compiled.spec().options().fallbackDialog() != null) {
            var proposed = new Session(player, compiled, variables, parent, back,
                    capability == DialogPresentationPolicy.Capability.BEDROCK);
            updateLiveVars(proposed, liveVars);
            if (!PaperDialogRenderer.allows(compiled.spec().gate(), context(proposed))) {
                event(proposed, "deny");
                return;
            }
            compiled = snapshot.dialogs().get(compiled.spec().options().fallbackDialog());
        }
        var session = new Session(player, compiled, variables, parent, back,
                capability == DialogPresentationPolicy.Capability.BEDROCK);
        session.liveVars = liveVars;
        updateLiveVars(session, liveVars);
        if (!PaperDialogRenderer.allows(compiled.spec().gate(), context(session))) {
            event(session, "deny");
            return;
        }
        String menu = compiled.spec().options().fallbackMenu();
        if (capability != DialogPresentationPolicy.Capability.JAVA && menu != null
                && screens.open(plugin, player, "menu", menu, variables, back)) return;
        if (parent != null) parent.aside = true;
        var previous = active.put(player.getUniqueId(), session);
        PresentedDialogs.show(player.getUniqueId(), session);
        if (previous != null && previous != parent) unwind(previous);
        event(session, "open");
        if (current(session)) render(session, true);
    }

    void render(Session session, boolean replace) {
        if (!current(session)) return;
        if (!replace && (session.aside || session.textInput && session.compiled.spec().options().redraw() == Redraw.SKIP_WHEN_HAS_TEXT_INPUT)) {
            session.pending = true;
            return;
        }
        var snapshot = registry.snapshot();
        if (snapshot.dialogs().get(session.compiled.spec().id()) != session.compiled) {
            closeStale(session);
            return;
        }
        try {
            session.pending = false;
            session.dismissed = false;
            if (!replace) updateLiveVars(session, session.liveVars);
            var compiled = session.compiled;
            if (compiled.tier() == CompiledDialog.Tier.STATIC_DIALOG && !session.forceClose) {
                var locale = session.player.locale();
                session.player.showDialog(compiled.localized(locale, () ->
                        new PaperDialogRenderer(registry, snapshot, context(session), locale, null).render(session.page).dialog()));
                expire(session, null);
                return;
            }
            View view = session.view;
            if (replace || view == null || view.consumed().get()) {
                view = new View(session, new AtomicBoolean(), System.nanoTime() + compiled.spec().options().lifetime().toNanos());
                session.view = view;
                expire(session, view);
            }
            var renderer = new PaperDialogRenderer(registry, snapshot, context(session), session.player.locale(), view);
            var rendered = PlaceholderEvalScope.call(() -> renderer.render(session.page));
            session.textInput = rendered.hasTextInput();
            session.player.showDialog(rendered.dialog());
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "Cannot open dialog " + session.compiled.spec().id(), error);
            close(session, false);
        }
    }

    private void expire(Session session, View view) {
        long lifetimeNanos = session.compiled.spec().options().lifetime().toNanos();
        session.deadlineNanos = view != null ? view.deadline() : System.nanoTime() + lifetimeNanos;
        if (session.expiryScheduled) return;
        session.expiryScheduled = true;
        scheduleExpiryCheck(session, lifetimeNanos);
    }

    private void scheduleExpiryCheck(Session session, long delayNanos) {
        long delayMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(delayNanos));
        long ticks = Math.max(1L, (delayMs + 49L) / 50L);
        scheduler.runForEntityLater(session.player, () -> {
            session.expiryScheduled = false;
            if (!current(session)) return;
            long remaining = session.deadlineNanos - System.nanoTime();
            if (remaining <= 0L) {
                if (!session.inFlight) close(session, false);
                else {
                    session.expiryScheduled = true;
                    scheduleExpiryCheck(session, TimeUnit.SECONDS.toNanos(1));
                }
            } else {
                session.expiryScheduled = true;
                scheduleExpiryCheck(session, remaining);
            }
        }, () -> session.expiryScheduled = false, ticks);
    }

    void closeStale(Session session) {
        Player player = session.player;
        close(session, false);
        if (player.isOnline()) {
            player.sendMessage(DialogMessages.resolve(registry.messages(), player, player.locale(),
                    DialogMessages.KEY_RELOADED, null, "", Map.of()));
        }
    }

    void dismissBeforeCommand(Session session, CompiledDialog compiled) {
        if (compiled.spec().options().after() == After.SEAMLESS && !session.forceClose
                && !session.dismissed && session.player.isOnline()) {
            session.dismissed = true;
            session.player.closeDialog();
        }
    }

    Session activateClickSession(Session session, CompiledDialog compiled, Player player, View view) {
        if (compiled == session.compiled) return session;
        Session target = new Session(player, compiled, session.variables, session, null, session.forceClose);
        target.liveVars = session.liveVars;
        target.view = view;
        session.aside = true;
        active.put(player.getUniqueId(), target);
        PresentedDialogs.show(player.getUniqueId(), target);
        return target;
    }

    void click(View view, CompiledDialog compiled, Audience audience, DialogResponseView response,
               List<FormValidationPipeline.InputLimits> limits, boolean validate, boolean cancel,
               Gate original, Gate variant, CompiledDialog.ButtonPlan plan, Map<String, Object> row,
               String binding, String argument) {
        clickProcessor.click(view, compiled, audience, response, limits, validate, cancel,
                original, variant, plan, row, binding, argument);
    }

    void resume(Session session, CompiledDialog compiled, long ticks, Runnable task) {
        if (!current(session)) return;
        var view = session.view;
        scheduler.runForEntityLater(session.player, () -> {
            if (current(session) && session.view == view && registry.compiled(compiled.spec().id()) == compiled
                    && registry.compiled(session.compiled.spec().id()) == session.compiled) {
                try { task.run(); }
                catch (RuntimeException failure) {
                    plugin.getLogger().log(Level.WARNING, "Dialog continuation failed for " + compiled.spec().id(), failure);
                    error(session, DialogMessages.KEY_ACTION_FAILED);
                }
            }
        }, null, ticks);
    }

    void redrawFromAction(Session session) { render(session, true); }

    void openChild(Session parent, String id, Map<String, ?> vars) {
        if (parent.committing) parent.committed = true;
        var inherited = new HashMap<String, Object>(parent.variables);
        inherited.putAll(vars);
        begin(parent.player, id, inherited, parent, null, parent.liveVars);
    }

    void openScreen(Session session, String reference) { clickProcessor.openScreen(session, reference); }
    void page(Session session, String value) { clickProcessor.page(session, value); }

    void back(Session session) {
        if (!current(session)) return;
        if (session.parent == null) {
            close(session, false);
            if (session.returnScreen != null) session.returnScreen.run();
            return;
        }
        if (active.replace(session.player.getUniqueId(), session, session.parent)) {
            PresentedDialogs.show(session.player.getUniqueId(), session.parent);
            finish(session, false);
            session.parent.aside = false;
            render(session.parent, true);
        }
    }

    <T> void submitAsync(Session session, Callable<T> work, BiConsumer<? super T, ? super Exception> completion) {
        if (!current(session) || session.inFlight) return;
        boolean commitOnSuccess = session.committing;
        session.inFlight = true;
        scheduler.runAsync(() -> {
            T value = null;
            Exception failure = null;
            try { value = work.call(); } catch (Exception err) { failure = err; }
            T result = value;
            Exception err = failure;
            scheduler.runForEntity(session.player, () -> {
                session.inFlight = false;
                if (!current(session)) return;
                if (err == null && commitOnSuccess) session.committed = true;
                try {
                    completion.accept(result, err);
                    if (current(session) && session.view != null && session.view.consumed().get()) render(session, true);
                } catch (RuntimeException problem) {
                    plugin.getLogger().log(Level.WARNING, "Async dialog completion failed for " + session.compiled.spec().id(), problem);
                    error(session, DialogMessages.KEY_ACTION_FAILED);
                }
            }, null);
        });
    }

    void error(Session session, String message) {
        var ctx = context(session);
        error(session, DialogMessages.resolveMessage(registry.messages(), session.player, session.player.locale(),
                message, ctx::value));
    }

    void error(Session session, Component message) {
        if (!current(session)) return;
        session.error = message;
        event(session, "error");
        render(session, true);
    }

    void close(Session session, boolean cancel) {
        if (!cancel && session.committing) session.committed = true;
        finishActive(session, cancel, true);
    }

    void finishActive(Session session, boolean cancel, boolean dismiss) {
        if (!active.remove(session.player.getUniqueId(), session)) return;
        if (PresentedDialogs.release(session.player.getUniqueId(), session) && dismiss && !session.dismissed && session.player.isOnline()) {
            session.dismissed = true;
            session.player.closeDialog();
        }
        if (cancel) cancel(session);
        unwind(session);
    }

    ActionResult dispatchConsole(Session session, CompiledDialog compiled, String command) {
        var completion = new java.util.concurrent.CompletableFuture<ActionResult>();
        var view = session.view;
        scheduler.runGlobal(() -> {
            ActionResult result;
            try {
                org.bukkit.Bukkit.dispatchCommand(org.bukkit.Bukkit.getConsoleSender(), command);
                result = ActionResult.CONTINUE;
            } catch (RuntimeException failure) {
                plugin.getLogger().log(Level.WARNING, "Dialog console action failed", failure);
                result = ActionResult.fail("CONSOLE_ACTION_FAILED", DialogMessages.KEY_ACTION_FAILED);
            }
            var outcome = result;
            scheduler.runForEntity(session.player, () -> {
                boolean valid = current(session) && session.view == view
                        && registry.compiled(compiled.spec().id()) == compiled;
                completion.complete(valid ? outcome : ActionResult.STOP);
            }, () -> completion.complete(ActionResult.STOP));
        });
        return new ActionResult.Pending(completion);
    }

    boolean current(Session session) {
        return !closed && active.get(session.player.getUniqueId()) == session
                && PresentedDialogs.owns(session.player.getUniqueId(), session);
    }

    DialogActionContext context(Session session) {
        return new DialogActionContext(this, session, session.compiled, session.player, session.submitted, Map.of());
    }

    static void updateLiveVars(Session session, Consumer<DialogSession.VarSink> provider) {
        if (provider == null) return;
        session.liveValues.clear();
        provider.accept((key, value) -> { if (value != null) session.liveValues.put(key, value); });
    }

    private void finish(Session session, boolean cancel) {
        if (cancel) cancel(session);
        event(session, "close");
    }

    void cancel(Session session) {
        if (session.cancelled) return;
        session.cancelled = true;
        event(session, "cancel");
    }

    private void unwind(Session session) {
        for (var frame = session; frame != null; frame = frame.parent) {
            finish(frame, frame.compiled.spec().options().atomic() && !frame.committed);
        }
    }

    void event(Session session, String name) {
        var plan = session.compiled.event(name);
        if (plan == null) return;
        try { plan.execute(context(session)); }
        catch (RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Dialog event failed for " + session.compiled.spec().id() + "." + name, failure);
        }
    }

    @EventHandler public void quit(PlayerQuitEvent event) { close(event.getPlayer()); }
    @EventHandler public void death(PlayerDeathEvent event) { close(event.getEntity()); }
    @EventHandler public void disable(org.bukkit.event.server.PluginDisableEvent event) {
        if (event.getPlugin() == plugin) close();
    }
    @EventHandler public void inventory(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            var session = active.get(player.getUniqueId());
            if (session != null && !session.aside) close(session, false);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        HandlerList.unregisterAll(this);
        for (var session : active.values()) {
            Runnable retired = () -> {
                PresentedDialogs.release(session.player.getUniqueId(), session);
                if (active.remove(session.player.getUniqueId(), session)) unwind(session);
            };
            if (org.bukkit.Bukkit.isOwnedByCurrentRegion(session.player) || plugin.isEnabled()) {
                scheduler.runHereOrForEntity(session.player, () -> close(session, true), retired);
            } else retired.run();
        }
    }
}
