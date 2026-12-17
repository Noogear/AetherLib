package com.aether.kernel;

/**
 * BetterGUI-style autonomous component lifecycle interfaces managed by {@link ComponentContainer}.
 * Components may implement any subset of these hooks plus Bukkit {@link org.bukkit.event.Listener}
 * (auto-registered and auto-unregistered) and {@link AutoCloseable} (auto-tracked in LIFO scope).
 */
public final class ComponentLifecycle {

    private ComponentLifecycle() {}

    /** Phase 1: early initialization (config loading, registry setup, service publication). */
    @FunctionalInterface
    public interface Loadable {
        void load(ComponentContext ctx) throws Exception;
    }

    /** Phase 2: main activation (wiring dependencies via {@link ComponentContext#get(Class)}). */
    @FunctionalInterface
    public interface Enableable {
        void enable(ComponentContext ctx) throws Exception;
    }

    /** Phase 3: post-enable wiring (commands, PAPI hooks, cross-component bridges, manifest export). */
    @FunctionalInterface
    public interface PostEnableable {
        void postEnable(ComponentContext ctx) throws Exception;
    }

    /** Two-phase atomic reload participant automatically registered with {@link ReloadCoordinator}. */
    @FunctionalInterface
    public interface ReloadableComponent extends Reloadable {
        @Override
        ReloadPrepared prepareReload() throws Exception;
    }

    /** Deterministic teardown invoked in strict reverse (LIFO) declaration order on shutdown. */
    @FunctionalInterface
    public interface Disposable {
        void disable() throws Exception;
    }
}
