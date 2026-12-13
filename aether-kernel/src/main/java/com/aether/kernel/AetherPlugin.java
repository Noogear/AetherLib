package com.aether.kernel;

import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.logging.Level;

/**
 * Standard microkernel base class for every Aether plugin (including {@code AetherLib} itself).
 * Handles ABI validation, DAG module startup with automatic LIFO rollback on failure, two-phase
 * atomic reload coordination, unified diagnostics registration, and deterministic teardown.
 */
public abstract class AetherPlugin extends JavaPlugin {
    private PluginKernel kernel;

    /** Optional hook invoked during Paper's {@link #onLoad()} phase (e.g., CraftEngine early registration). */
    protected void onPluginLoad() {}

    /** Optional hook invoked right before {@link PluginKernel} initialization (e.g., installing AetherServiceHub). */
    protected void onBeforeKernelStart() {}

    protected abstract void installModules(ModuleGraph graph);

    public final PluginKernel kernel() {
        return kernel;
    }

    public final ReloadCoordinator reloader() {
        PluginKernel current = kernel;
        if (current == null) {
            throw new IllegalStateException(getName() + " kernel is not active");
        }
        return current.reloader();
    }

    @Override
    public final void onLoad() {
        onPluginLoad();
    }

    @Override
    public final void onEnable() {
        if (!AetherServiceHub.validateEnvironment(this)) return;
        onBeforeKernelStart();
        var diagnostics = DiagnosticsRegistry.sharedOrLocal(this);
        kernel = new PluginKernel(this, error -> getLogger().log(Level.SEVERE, "Module cleanup failed", error), diagnostics);
        try {
            var graph = new ModuleGraph();
            installModules(graph);
            kernel.start(graph);
        } catch (RuntimeException | Error failure) {
            onDisable();
            throw failure;
        }
    }

    @Override
    public final void onDisable() {
        var current = kernel;
        if (current == null) return;
        kernel = null;
        try {
            current.close();
        } finally {
            AetherServiceHub.closePluginScope(this);
        }
    }
}
