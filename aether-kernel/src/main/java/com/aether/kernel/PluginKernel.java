package com.aether.kernel;

import com.aether.extension.ResourceScope;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Single-use DAG module lifecycle kernel. Failed starts unwind the partially started module first
 * and tear down all already-started modules in strict reverse topological order.
 */
public final class PluginKernel implements AutoCloseable {
    private final @Nullable Plugin plugin;
    private final Consumer<Throwable> errors;
    private final ResourceScope modules;
    private final ReloadCoordinator reloader = new ReloadCoordinator();
    private final @Nullable DiagnosticsRegistry diagnostics;
    private final List<String> startedModules = new ArrayList<>();
    private long startupMillis;
    private boolean started;

    public PluginKernel(Consumer<Throwable> errors) {
        this(null, errors, null);
    }

    public PluginKernel(@Nullable Plugin plugin, Consumer<Throwable> errors, @Nullable DiagnosticsRegistry diagnostics) {
        this.plugin = plugin;
        this.errors = errors;
        this.diagnostics = diagnostics;
        this.modules = new ResourceScope(errors);
    }

    public ReloadCoordinator reloader() {
        return reloader;
    }

    public List<String> startedModules() {
        return List.copyOf(startedModules);
    }

    public long startupMillis() {
        return startupMillis;
    }

    public Map<String, Object> kernelMetrics() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("modules", List.copyOf(startedModules));
        out.put("moduleCount", startedModules.size());
        out.put("startupMs", startupMillis);
        out.put("reloads", reloader.reloadCount());
        ReloadReport last = reloader.lastReport();
        if (last != null) {
            out.put("lastReload", last.isSuccess() ? "OK" : last.getClass().getSimpleName());
        }
        return out;
    }

    public synchronized void start(ModuleGraph graph) {
        if (started || modules.isClosed()) throw new IllegalStateException("Kernel already used");
        started = true;
        long startNanos = System.nanoTime();
        try {
            for (var module : graph.ordered()) {
                var scope = modules.track(new ResourceScope(errors));
                var ctx = new ModuleContext(module.id(), plugin, scope, reloader, diagnostics);
                try {
                    module.start().run(ctx);
                } catch (Exception failure) {
                    throw new IllegalStateException("Cannot start module " + module.id(), failure);
                }
                startedModules.add(module.id());
                if (modules.isClosed()) throw new IllegalStateException("Disabled during " + module.id());
            }
            startupMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            if (diagnostics != null && plugin != null) {
                modules.track(diagnostics.register(plugin.getName(), "kernel", this::kernelMetrics));
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    @Override
    public synchronized void close() {
        reloader.clear();
        modules.close();
    }
}
