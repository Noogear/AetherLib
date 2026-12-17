package com.aether.kernel;

import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Optional;
import java.util.logging.Level;

/**
 * BetterGUI-style component-driven plugin base class for every Aether plugin (including {@code AetherLib} itself).
 * Subclasses declare autonomous components via {@link #components()} and resolve typed services via
 * {@link #get(Class)} / {@link #find(Class)} without mutable state bags or cyclic setter wiring.
 */
public abstract class AetherPlugin extends JavaPlugin {

    private ComponentContainer container;

    /** Optional hook invoked during Paper's {@link #onLoad()} phase (e.g., CraftEngine early registration). */
    protected void onPluginLoad() {}

    /** Optional hook invoked right after creating this plugin's {@link ComponentContainer} and before component start. */
    protected void onBeforeContainerStart() {}

    /** Declares the ordered autonomous components owned by this plugin. */
    protected abstract List<Object> components();

    public final ComponentContainer container() {
        ComponentContainer current = container;
        if (current == null) {
            throw new IllegalStateException(getName() + " container is not active");
        }
        return current;
    }

    public final <T> T get(Class<T> type) {
        return container().get(type);
    }

    public final <T> Optional<T> find(Class<T> type) {
        return container().find(type);
    }

    public final ReloadCoordinator reloader() {
        return container().reloader();
    }

    @Override
    public final void onLoad() {
        onPluginLoad();
    }

    @Override
    public final void onEnable() {
        if (!AetherServiceHub.validateEnvironment(this)) return;
        AetherServiceHub shared = AetherServiceHub.shared();
        ComponentContainer parent = (shared != null && shared.host() != this
                && shared.serviceHost() instanceof ComponentContainer root)
                ? root
                : null;
        DiagnosticsRegistry diagnostics = shared != null ? shared.findEngine(DiagnosticsRegistry.class) : null;
        container = parent != null
                ? parent.createChild(getName(), this)
                : ComponentContainer.root(getName(), this, diagnostics,
                        error -> getLogger().log(Level.SEVERE, "Component cleanup failed", error));
        try {
            onBeforeContainerStart();
            if (diagnostics == null) {
                DiagnosticsRegistry localDiag = DiagnosticsRegistry.sharedOrLocal(this);
                container.register(DiagnosticsRegistry.class, localDiag);
            }
            container.start(components());
        } catch (RuntimeException | Error failure) {
            onDisable();
            throw failure;
        }
    }

    @Override
    public final void onDisable() {
        ComponentContainer current = container;
        if (current == null) return;
        container = null;
        try {
            current.close();
        } finally {
            AetherServiceHub.closePluginScope(this);
        }
    }
}
