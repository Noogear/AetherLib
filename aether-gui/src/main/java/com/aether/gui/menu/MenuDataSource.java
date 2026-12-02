package com.aether.gui.menu;

import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;

/**
 * Declarative bulk/list data provider registered in {@link MenuRegistry} and referenced from YAML
 * via {@code source: <id>}. Supports static lists, live {@link Signal} lists, per-viewer reactive
 * {@link KeyedSignal} lists, and non-blocking async paginated DB/IO queries.
 */
public sealed interface MenuDataSource<T> permits
        MenuDataSource.ListSource,
        MenuDataSource.SignalSource,
        MenuDataSource.ViewerReactiveSource,
        MenuDataSource.AsyncSource {

    @FunctionalInterface
    interface EntryProjector<T> {
        EntryData project(Player viewer, MenuSession windowSession, T item);
    }

    @FunctionalInterface
    interface AsyncPageFetcher<T> {
        List<T> fetch(Player viewer, MenuSession windowSession, int pageIndex, int pageSize);
    }

    @FunctionalInterface
    interface AsyncCountSupplier {
        int count(Player viewer, MenuSession windowSession);
    }

    EntryProjector<T> projector();

    static <T> MenuDataSource<T> ofList(
            BiFunction<Player, MenuSession, List<T>> loader,
            EntryProjector<T> projector
    ) {
        return new ListSource<>(
                Objects.requireNonNull(loader, "loader"),
                Objects.requireNonNull(projector, "projector")
        );
    }

    static <T> MenuDataSource<T> ofSignal(
            BiFunction<Player, MenuSession, Signal<List<T>>> signalFactory,
            EntryProjector<T> projector
    ) {
        return new SignalSource<>(
                Objects.requireNonNull(signalFactory, "signalFactory"),
                Objects.requireNonNull(projector, "projector")
        );
    }

    static <T> MenuDataSource<T> ofViewerSignal(
            KeyedSignal<UUID, ?> viewerSignal,
            BiFunction<Player, MenuSession, List<T>> loader,
            EntryProjector<T> projector
    ) {
        return new ViewerReactiveSource<>(
                Objects.requireNonNull(viewerSignal, "viewerSignal"),
                Objects.requireNonNull(loader, "loader"),
                Objects.requireNonNull(projector, "projector")
        );
    }

    static <T> MenuDataSource<T> ofAsync(
            BiFunction<Player, MenuSession, Executor> executorProvider,
            AsyncPageFetcher<T> pageFetcher,
            AsyncCountSupplier countSupplier,
            boolean prefetchNext,
            EntryProjector<T> projector
    ) {
        return new AsyncSource<>(
                Objects.requireNonNull(executorProvider, "executorProvider"),
                Objects.requireNonNull(pageFetcher, "pageFetcher"),
                Objects.requireNonNull(countSupplier, "countSupplier"),
                prefetchNext,
                Objects.requireNonNull(projector, "projector")
        );
    }

    record ListSource<T>(
            BiFunction<Player, MenuSession, List<T>> loader,
            EntryProjector<T> projector
    ) implements MenuDataSource<T> {
    }

    record SignalSource<T>(
            BiFunction<Player, MenuSession, Signal<List<T>>> signalFactory,
            EntryProjector<T> projector
    ) implements MenuDataSource<T> {
    }

    record ViewerReactiveSource<T>(
            KeyedSignal<UUID, ?> viewerSignal,
            BiFunction<Player, MenuSession, List<T>> loader,
            EntryProjector<T> projector
    ) implements MenuDataSource<T> {
    }

    record AsyncSource<T>(
            BiFunction<Player, MenuSession, Executor> executorProvider,
            AsyncPageFetcher<T> pageFetcher,
            AsyncCountSupplier countSupplier,
            boolean prefetchNext,
            EntryProjector<T> projector
    ) implements MenuDataSource<T> {
    }
}
