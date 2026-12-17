package com.aether.gui.menu;

import com.aether.config.paper.MessageBundle;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Stores menu symbol reactive {@link Signal}s, per-viewer {@link KeyedSignal}s,
 * and per-locale lang pre-processors for a {@link MenuRegistry}.
 */
final class MenuSignalHub {

    private final ConcurrentHashMap<String, Signal<?>[]> symbolSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KeyedSignal<UUID, ?>[]> viewerSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Locale, UnaryOperator<String>> langPre = new ConcurrentHashMap<>();

    void bindSignals(String menuId, char symbol, AetherSignal<?>... signals) {
        Signal<?>[] unwrapped = new Signal<?>[signals != null ? signals.length : 0];
        if (signals != null) {
            for (int i = 0; i < signals.length; i++) {
                unwrapped[i] = signals[i].unwrap();
            }
        }
        symbolSignals.put(signalKey(menuId, symbol), unwrapped);
    }

    @SafeVarargs
    final void bindViewerSignals(String menuId, char symbol, KeyedAetherSignal<UUID, ?>... signals) {
        @SuppressWarnings("unchecked")
        KeyedSignal<UUID, ?>[] unwrapped = (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[signals != null ? signals.length : 0];
        if (signals != null) {
            for (int i = 0; i < signals.length; i++) {
                unwrapped[i] = signals[i].unwrap();
            }
        }
        viewerSignals.put(signalKey(menuId, symbol), unwrapped);
    }

    UnaryOperator<String> langPre(@Nullable Locale locale, Supplier<@Nullable MessageBundle> messagesSupplier) {
        Locale key = locale != null ? locale : Locale.ROOT;
        return langPre.computeIfAbsent(key, loc -> text ->
                MenuLocalization.expand(text, loc == Locale.ROOT ? null : loc, messagesSupplier.get()));
    }

    Signal<?>[] signalsForSymbol(String menuId, char symbol) {
        Signal<?>[] found = symbolSignals.get(signalKey(menuId, symbol));
        return found != null ? found : new Signal<?>[0];
    }

    @SuppressWarnings("unchecked")
    KeyedSignal<UUID, ?>[] viewerSignalsForSymbol(String menuId, char symbol) {
        KeyedSignal<UUID, ?>[] found = viewerSignals.get(signalKey(menuId, symbol));
        return found != null ? found : (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[0];
    }

    private static String signalKey(String menuId, char symbol) {
        return menuId.toLowerCase(Locale.ROOT) + ":" + symbol;
    }
}
