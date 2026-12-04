package com.aether.hook.placeholder;

import com.aether.text.AetherText;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.hook.DeferredPluginHook;
import me.clip.placeholderapi.PlaceholderAPIPlugin;
import me.clip.placeholderapi.events.ExpansionRegisterEvent;
import me.clip.placeholderapi.events.ExpansionUnregisterEvent;
import me.clip.placeholderapi.events.ExpansionsLoadedEvent;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.clip.placeholderapi.expansion.Relational;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free PlaceholderAPI runtime engine built strictly on PlaceholderAPI's public API.
 *
 * <p>PlaceholderAPI's {@code LocalExpansionManager.getExpansion(String)} acquires a global
 * {@code ReentrantLock} and re-lowercases identifiers on every single placeholder token, and
 * {@code PlaceholderAPI.setRelationalPlaceholders} compiles a fresh {@code Pattern} inside a loop
 * via {@code String.replaceAll}. This engine mirrors registered expansions in a lock-free
 * {@link ConcurrentHashMap} synchronized via PAPI's public lifecycle events
 * ({@link ExpansionRegisterEvent}, {@link ExpansionUnregisterEvent}, {@link ExpansionsLoadedEvent}),
 * exposing direct O(1) handle-pinned invocation for both standard and {@link Relational} placeholders.
 *
 * <p>All {@code me.clip.placeholderapi.*} class references are strictly isolated inside
 * {@link PapiLiveMirror} so this class loads safely when PlaceholderAPI is absent.
 */
public final class LockFreePapiEngine implements ExternalPlaceholderBackend {

    private static final LockFreePapiEngine INSTANCE = new LockFreePapiEngine();

    private final ConcurrentHashMap<String, Object> expansions = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong(1L);
    private final ConcurrentHashMap<Plugin, AutoCloseable> attachedHooks = new ConcurrentHashMap<>();

    private volatile @Nullable Object liveMirror;
    private volatile boolean papiActive;

    private LockFreePapiEngine() {
    }

    public static LockFreePapiEngine instance() {
        return INSTANCE;
    }

    /**
     * Attaches this engine to a plugin's lifecycle using {@link DeferredPluginHook}.
     * Idempotent per plugin; safely detaches when the plugin or PlaceholderAPI disables.
     */
    public AutoCloseable attach(Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        return attachedHooks.computeIfAbsent(owner, plugin -> DeferredPluginHook.whenEnabled(
                plugin,
                "PlaceholderAPI",
                () -> {
                    ensureMirrorBound(plugin);
                    AetherText.setExternalPlaceholderBackend(this);
                },
                this::onPlaceholderApiDisabled
        ));
    }

    public void detach(Plugin owner) {
        if (owner == null) {
            return;
        }
        AutoCloseable handle = attachedHooks.remove(owner);
        if (handle != null) {
            try {
                handle.close();
            } catch (Throwable ignored) {
            }
        }
        if (attachedHooks.isEmpty()) {
            unbindMirror();
        }
    }

    @Override
    public long generation() {
        return papiActive ? generation.get() : 0L;
    }

    @Override
    public boolean isAvailable() {
        if (papiActive) {
            return true;
        }
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return false;
        }
        tryAutoBind();
        return papiActive;
    }

    @Override
    public @Nullable Object lookupHandle(String identifier) {
        if (!isAvailable() || identifier == null || identifier.isEmpty()) {
            return null;
        }
        Object cached = expansions.get(identifier);
        if (cached != null) {
            return cached;
        }
        Object mirror = this.liveMirror;
        if (mirror != null) {
            Object fetched = PapiLiveMirror.fetchFallback(mirror, identifier);
            if (fetched != null) {
                expansions.putIfAbsent(identifier, fetched);
                return fetched;
            }
        }
        return null;
    }

    @Override
    public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
        Object handle = lookupHandle(identifier);
        return handle != null ? resolveWithHandle(handle, target, params) : null;
    }

    @Override
    public @Nullable String resolveRelational(
            @Nullable Player viewer,
            @Nullable Player target,
            String identifier,
            String params
    ) {
        Object handle = lookupHandle(identifier);
        return handle != null ? resolveRelationalWithHandle(handle, viewer, target, params) : null;
    }

    @Override
    public @Nullable String resolveWithHandle(Object handle, @Nullable OfflinePlayer target, String params) {
        if (!papiActive || handle == null) {
            return null;
        }
        return PapiLiveMirror.invokeStandard(handle, target, params);
    }

    @Override
    public @Nullable String resolveRelationalWithHandle(
            Object handle,
            @Nullable Player viewer,
            @Nullable Player target,
            String params
    ) {
        if (!papiActive || handle == null || viewer == null || target == null) {
            return null;
        }
        return PapiLiveMirror.invokeRelational(handle, viewer, target, params);
    }

    private synchronized void ensureMirrorBound(Plugin owner) {
        if (!owner.isEnabled() || Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return;
        }
        if (this.liveMirror != null && this.papiActive) {
            PapiLiveMirror.reseed(this.liveMirror);
            return;
        }
        try {
            PapiLiveMirror mirror = new PapiLiveMirror(this);
            Bukkit.getPluginManager().registerEvents(mirror, owner);
            mirror.seedAll();
            this.liveMirror = mirror;
            this.papiActive = true;
            this.generation.incrementAndGet();
        } catch (Throwable ignored) {
            this.papiActive = false;
        }
    }

    private void tryAutoBind() {
        for (Plugin p : attachedHooks.keySet()) {
            if (p.isEnabled()) {
                ensureMirrorBound(p);
                if (papiActive) {
                    return;
                }
            }
        }
        if (Bukkit.getServer() != null) {
            for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
                if (p.isEnabled()) {
                    ensureMirrorBound(p);
                    if (papiActive) {
                        return;
                    }
                }
            }
        }
    }

    private synchronized void onPlaceholderApiDisabled() {
        unbindMirror();
    }

    private synchronized void unbindMirror() {
        Object prev = this.liveMirror;
        this.liveMirror = null;
        this.papiActive = false;
        this.expansions.clear();
        this.generation.incrementAndGet();
        if (prev != null) {
            try {
                PapiLiveMirror.unregister(prev);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Strictly isolated inner class holding all {@code me.clip.placeholderapi.*} bytecode references.
     */
    private static final class PapiLiveMirror implements Listener {

        private final LockFreePapiEngine engine;

        private PapiLiveMirror(LockFreePapiEngine engine) {
            this.engine = engine;
        }

        void seedAll() {
            PlaceholderAPIPlugin papi = PlaceholderAPIPlugin.getInstance();
            if (papi == null) {
                return;
            }
            Collection<PlaceholderExpansion> all = papi.getLocalExpansionManager().getExpansions();
            engine.expansions.clear();
            for (PlaceholderExpansion exp : all) {
                if (exp != null && exp.getIdentifier() != null) {
                    engine.expansions.put(exp.getIdentifier().toLowerCase(Locale.ROOT), exp);
                }
            }
            engine.generation.incrementAndGet();
        }

        static void reseed(Object mirrorObj) {
            ((PapiLiveMirror) mirrorObj).seedAll();
        }

        static void unregister(Object mirrorObj) {
            HandlerList.unregisterAll((PapiLiveMirror) mirrorObj);
        }

        static @Nullable Object fetchFallback(Object mirrorObj, String lowerId) {
            try {
                PlaceholderAPIPlugin papi = PlaceholderAPIPlugin.getInstance();
                if (papi == null) {
                    return null;
                }
                return papi.getLocalExpansionManager().getExpansion(lowerId);
            } catch (Throwable ignored) {
                return null;
            }
        }

        static @Nullable String invokeStandard(Object handle, @Nullable OfflinePlayer target, String params) {
            try {
                return ((PlaceholderExpansion) handle).onRequest(target, params);
            } catch (Throwable ignored) {
                return null;
            }
        }

        static @Nullable String invokeRelational(Object handle, Player viewer, Player target, String params) {
            if (!(handle instanceof Relational rel)) {
                return null;
            }
            try {
                return rel.onPlaceholderRequest(viewer, target, params);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onRegister(ExpansionRegisterEvent event) {
            PlaceholderExpansion exp = event.getExpansion();
            if (exp != null && exp.getIdentifier() != null) {
                engine.expansions.put(exp.getIdentifier().toLowerCase(Locale.ROOT), exp);
                engine.generation.incrementAndGet();
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onUnregister(ExpansionUnregisterEvent event) {
            PlaceholderExpansion exp = event.getExpansion();
            if (exp != null && exp.getIdentifier() != null) {
                engine.expansions.remove(exp.getIdentifier().toLowerCase(Locale.ROOT), exp);
                engine.generation.incrementAndGet();
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onLoaded(ExpansionsLoadedEvent event) {
            for (PlaceholderExpansion exp : event.getExpansions()) {
                if (exp != null && exp.getIdentifier() != null) {
                    engine.expansions.put(exp.getIdentifier().toLowerCase(Locale.ROOT), exp);
                }
            }
            engine.generation.incrementAndGet();
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPluginDisable(PluginDisableEvent event) {
            if ("PlaceholderAPI".equalsIgnoreCase(event.getPlugin().getName())) {
                engine.onPlaceholderApiDisabled();
            }
        }
    }
}
