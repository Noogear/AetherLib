package com.aether.config.core;

import com.aether.config.annotation.RequiresRestart;
import com.aether.config.bind.NamingStrategy;
import com.aether.config.bind.PropertySchema;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Thread-safe atomic configuration handle supporting non-destructive reload, rollback on error, and change listeners.
 */
public final class ConfigHandle<T> {

    private final ConfigManager manager;
    private final Class<T> type;
    private final Path file;
    private final @Nullable ResourceProvider resourceProvider;
    private final @Nullable String defaultResourcePath;
    private final @Nullable Object hookContext;

    private final AtomicReference<T> snapshot;
    private final AtomicReference<ConfigDiagnostics> lastDiagnostics;
    private final CopyOnWriteArrayList<BiConsumer<T, T>> reloadListeners = new CopyOnWriteArrayList<>();
    private final Object reloadLock = new Object();

    ConfigHandle(
            ConfigManager manager,
            Class<T> type,
            Path file,
            @Nullable ResourceProvider resourceProvider,
            @Nullable String defaultResourcePath,
            @Nullable Object hookContext,
            T initialValue,
            ConfigDiagnostics initialDiagnostics
    ) {
        this.manager = manager;
        this.type = type;
        this.file = file;
        this.resourceProvider = resourceProvider;
        this.defaultResourcePath = defaultResourcePath;
        this.hookContext = hookContext;
        this.snapshot = new AtomicReference<>(initialValue);
        this.lastDiagnostics = new AtomicReference<>(initialDiagnostics);
    }

    public T get() {
        return snapshot.get();
    }

    public Path file() {
        return file;
    }

    public ConfigDiagnostics lastDiagnostics() {
        return lastDiagnostics.get();
    }

    public ConfigHandle<T> onReload(BiConsumer<T, T> listener) {
        reloadListeners.add(listener);
        return this;
    }

    /**
     * Reloads from disk atomically. If parsing or strict validation fails, the previous valid snapshot is retained.
     */
    public ReloadResult<T> reload() {
        T previous;
        T next;
        ConfigDiagnostics diagnostics;
        synchronized (reloadLock) {
            previous = snapshot.get();
            ConfigManager.LoadOutcome<T> outcome = manager.loadInternal(
                    type, file, resourceProvider, defaultResourcePath, hookContext
            );
            diagnostics = outcome.diagnostics();
            lastDiagnostics.set(diagnostics);
            if (!outcome.applied() || outcome.value() == null) {
                return new ReloadResult<>(false, false, previous, diagnostics);
            }
            next = outcome.value();
            checkRestartRequiredChanges(previous, next, diagnostics);
            snapshot.set(next);
        }
        for (BiConsumer<T, T> listener : reloadListeners) {
            try {
                listener.accept(previous, next);
            } catch (Exception ex) {
                diagnostics.warn(
                        DiagnosticCategory.IO,
                        SourceSpan.ofSource(file.getFileName() != null ? file.getFileName().toString() : file.toString()),
                        "",
                        "Reload listener threw an exception: " + ex.getMessage()
                );
            }
        }
        return new ReloadResult<>(true, true, next, diagnostics);
    }

    public ReloadResult<T> smartReload() {
        synchronized (reloadLock) {
            if (manager.fileCache().isFresh(file)) {
                return new ReloadResult<>(true, false, snapshot.get(), new ConfigDiagnostics());
            }
            return reload();
        }
    }

    public CompletableFuture<ReloadResult<T>> reloadAsync() {
        return reloadAsync(ForkJoinPool.commonPool());
    }

    public CompletableFuture<ReloadResult<T>> reloadAsync(Executor executor) {
        return CompletableFuture.supplyAsync(this::reload, executor);
    }

    private void checkRestartRequiredChanges(@Nullable T previous, @Nullable T next, ConfigDiagnostics diagnostics) {
        if (previous == null || next == null) {
            return;
        }
        String source = file.getFileName() != null ? file.getFileName().toString() : file.toString();
        SourceSpan span = SourceSpan.ofSource(source);
        NamingStrategy naming = manager.options().naming();
        Set<Object> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        inspectRestartDiff("", previous, next, type, false, "", naming, span, diagnostics, visited);
    }

    private static void inspectRestartDiff(
            String prefix,
            @Nullable Object prev,
            @Nullable Object next,
            Class<?> schemaClass,
            boolean parentRequiresRestart,
            String parentReason,
            NamingStrategy naming,
            SourceSpan span,
            ConfigDiagnostics diagnostics,
            Set<Object> visited
    ) {
        if (prev == next || prev == null || next == null) {
            if (parentRequiresRestart && !Objects.equals(prev, next)) {
                emitRestartWarning(span, prefix, prev, next, parentReason, diagnostics);
            }
            return;
        }
        if (schemaClass.isPrimitive() || schemaClass.isEnum() || prev instanceof String || prev instanceof Number
                || prev instanceof Boolean || prev instanceof Character || prev instanceof java.time.Duration
                || prev instanceof java.util.Collection<?> || prev instanceof java.util.Map<?, ?>) {
            if (parentRequiresRestart && !Objects.equals(prev, next)) {
                emitRestartWarning(span, prefix, prev, next, parentReason, diagnostics);
            }
            return;
        }
        if (!visited.add(prev)) {
            return;
        }
        RequiresRestart typeAnn = schemaClass.getAnnotation(RequiresRestart.class);
        boolean typeRestart = parentRequiresRestart || typeAnn != null;
        String typeReason = (typeAnn != null && !typeAnn.value().isBlank()) ? typeAnn.value() : parentReason;

        if (!schemaClass.getName().startsWith("com.aether.") && !schemaClass.isRecord()) {
            if (typeRestart && !Objects.equals(prev, next)) {
                emitRestartWarning(span, prefix, prev, next, typeReason, diagnostics);
            }
            return;
        }

        for (PropertySchema prop : PropertySchema.forType(schemaClass)) {
            String key = prop.resolveKey(naming);
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            Object pv = prop.get(prev);
            Object nv = prop.get(next);
            RequiresRestart propAnn = prop.requiresRestart();
            boolean propRestart = typeRestart || propAnn != null;
            String reason = (propAnn != null && !propAnn.value().isBlank()) ? propAnn.value() : typeReason;
            Class<?> raw = prop.rawType();
            if (isNestedConfigType(raw)) {
                inspectRestartDiff(path, pv, nv, raw, propRestart, reason, naming, span, diagnostics, visited);
            } else if (propRestart && !Objects.equals(pv, nv)) {
                emitRestartWarning(span, path, pv, nv, reason, diagnostics);
            }
        }
    }

    private static boolean isNestedConfigType(Class<?> raw) {
        if (raw.isPrimitive() || raw.isEnum() || raw == String.class || Number.class.isAssignableFrom(raw)
                || raw == Boolean.class || raw == Character.class) {
            return false;
        }
        Package pkg = raw.getPackage();
        String pkgName = pkg != null ? pkg.getName() : "";
        return (raw.isRecord() || (!pkgName.startsWith("java.") && !pkgName.startsWith("javax.")))
                && !java.util.Collection.class.isAssignableFrom(raw)
                && !java.util.Map.class.isAssignableFrom(raw);
    }

    private static void emitRestartWarning(
            SourceSpan span,
            String path,
            @Nullable Object prev,
            @Nullable Object next,
            String reason,
            ConfigDiagnostics diagnostics
    ) {
        String base = "Setting '" + path + "' changed (" + prev + " -> " + next + ") and requires a full server restart to take effect.";
        String msg = (reason != null && !reason.isBlank()) ? base + " (" + reason + ")" : base;
        diagnostics.warn(DiagnosticCategory.VALIDATION, span, path, msg);
    }

    public void save() throws IOException {
        save(snapshot.get());
    }

    public void save(T value) throws IOException {
        synchronized (reloadLock) {
            manager.saveObject(value, file);
            snapshot.set(value);
        }
    }
}
