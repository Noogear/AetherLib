package com.aether.gui.papi;

import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.state.Signals;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * Bridges {@code LockFreePapiEngine} / {@link ExternalPlaceholderBackend} and
 * {@link CompiledPlaceholderTemplate} directly onto Sparrow UI {@link Signal}s:
 * evaluates token value arrays lock-free and suppresses redraws completely whenever
 * {@link CompiledPlaceholderTemplate#valuesEqual(String[], String[])} returns {@code true},
 * automatically stopping polls when windows close and evicting player partitions on quit.
 */
public final class PapiSignals {

    private static final String[] EMPTY = new String[0];

    private PapiSignals() {
    }

    public static Signal<String[]> watch(
            CompiledPlaceholderTemplate template,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            Executor executor,
            long periodTicks
    ) {
        Objects.requireNonNull(template, "template");
        Objects.requireNonNull(executor, "executor");
        if (template.isStatic() || backend == null || !backend.isAvailable()) {
            return Signal.of(EMPTY);
        }
        long clampedPeriod = Math.max(1L, periodTicks);
        String[] initial = template.evaluateTokenValues(backend, owner, viewer);
        return Signal.polling(
                initial,
                executor,
                () -> template.evaluateTokenValues(backend, owner, viewer),
                clampedPeriod,
                CompiledPlaceholderTemplate::valuesEqual
        );
    }

    public static Signal<String[]> watchText(
            String rawTemplate,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            Executor executor,
            long periodTicks
    ) {
        CompiledPlaceholderTemplate compiled = CompiledPlaceholderTemplate.compileCached(rawTemplate);
        return watch(compiled, AetherText.externalPlaceholderBackend(), owner, viewer, executor, periodTicks);
    }

    /**
     * Attaches automatic player-quit eviction to a UUID-keyed {@link KeyedSignal},
     * preventing memory leaks on long-running servers.
     */
    public static <T> KeyedSignal<UUID, T> trackPerPlayer(KeyedSignal<UUID, T> signal) {
        Objects.requireNonNull(signal, "signal");
        try {
            Signals.evictOnQuit(signal);
        } catch (Throwable ignored) {
            // Headless unit test environments without Bukkit server running
        }
        return signal;
    }
}
