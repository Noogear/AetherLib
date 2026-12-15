package com.aether.hologram;

import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.packet.PacketDispatcher;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Dual-mode compiled placeholder binder for {@link TextHologram}:
 * <ul>
 *   <li><b>Global / Owner mode</b> (when template has no viewer/relational tokens): evaluates external
 *       placeholders once, diffs the raw {@code String[]} value snapshot BEFORE running MiniMessage
 *       deserialization, and broadcasts a single zero-copy packet via {@link TextHologram#setText}.</li>
 *   <li><b>Per-viewer / Relational mode</b> (when template contains {@code %viewer:...%},
 *       {@code %rel_*%}, {@code <viewer_papi:...>}, {@code <rel_papi:...>}, or explicit viewer-default
 *       mode): installs a per-viewer provider caching each viewer's last {@code String[]} values so
 *       unchanged refreshes skip MiniMessage deserialization completely.</li>
 * </ul>
 */
public final class HologramTemplateBinder {

    private record CachedRender(@Nullable String[] values, Component component) {
    }

    private final CompiledPlaceholderTemplate template;
    private final boolean viewerMode;
    private final @Nullable org.bukkit.plugin.Plugin plugin;
    private final Supplier<@Nullable OfflinePlayer> ownerSupplier;
    private final @Nullable Function<@Nullable Player, TagResolver> localResolverFactory;

    private volatile @Nullable String[] lastGlobalValues;
    private volatile @Nullable Component lastGlobalComponent;
    private final ConcurrentHashMap<UUID, CachedRender> perViewerCache = new ConcurrentHashMap<>();

    public HologramTemplateBinder(
            CompiledPlaceholderTemplate template,
            boolean defaultPerViewer,
            @Nullable org.bukkit.plugin.Plugin plugin,
            Supplier<@Nullable OfflinePlayer> ownerSupplier,
            @Nullable Function<@Nullable Player, TagResolver> localResolverFactory
    ) {
        this.template = Objects.requireNonNull(template, "template");
        this.viewerMode = !template.isStatic() && (defaultPerViewer || template.requiresViewer());
        this.plugin = plugin;
        this.ownerSupplier = Objects.requireNonNull(ownerSupplier, "ownerSupplier");
        this.localResolverFactory = localResolverFactory;
    }

    public CompiledPlaceholderTemplate template() {
        return template;
    }

    public boolean isPerViewerMode() {
        return viewerMode;
    }

    public boolean isStatic() {
        return template.isStatic() && localResolverFactory == null;
    }

    /**
     * Attaches this binder to {@code hologram}, immediately configuring either static/owner text or
     * a per-viewer provider.
     */
    public synchronized void bind(TextHologram hologram, @Nullable PacketDispatcher dispatcher) {
        if (viewerMode) {
            hologram.setTextProvider(this::renderForViewer);
            hologram.addViewerRemovedListener(this::invalidateViewer);
        } else {
            refreshGlobal(hologram, dispatcher, true);
        }
    }

    /**
     * Refreshes {@code hologram} only if it currently has active viewers (zero CPU work when unseen).
     *
     * @return {@code true} if any update packet was emitted
     */
    public boolean refreshIfViewed(TextHologram hologram, PacketDispatcher dispatcher) {
        if (hologram.isDestroyed() || hologram.viewers().isEmpty()) {
            return false;
        }
        if (viewerMode) {
            return PlaceholderEvalScope.call(() -> {
                return hologram.refreshDynamic(dispatcher) > 0;
            });
        }
        return refreshGlobal(hologram, dispatcher, false);
    }

    /**
     * Refreshes global/owner hologram text, skipping MiniMessage deserialization whenever external
     * placeholder values have not changed and {@code forceLocalStateDirty} is {@code false}.
     */
    public boolean refreshGlobal(TextHologram hologram, @Nullable PacketDispatcher dispatcher, boolean forceLocalStateDirty) {
        ExternalPlaceholderBackend backend = com.aether.text.AetherText.externalPlaceholderBackend(plugin);
        OfflinePlayer owner = ownerSupplier.get();
        if (template.isStatic() || backend == null || !backend.isAvailable()) {
            if (!forceLocalStateDirty && lastGlobalComponent != null) {
                return false;
            }
            TagResolver local = localResolverFactory != null ? localResolverFactory.apply(null) : TagResolver.empty();
            Component rendered = template.renderComponent(null, owner, null, AetherText.miniMessage(), local);
            this.lastGlobalValues = null;
            this.lastGlobalComponent = rendered;
            return hologram.setText(rendered, dispatcher);
        }

        String[] nextValues = template.evaluateTokenValues(backend, owner, null);
        if (!forceLocalStateDirty && lastGlobalComponent != null
                && CompiledPlaceholderTemplate.valuesEqual(lastGlobalValues, nextValues)) {
            return false;
        }
        TagResolver local = localResolverFactory != null ? localResolverFactory.apply(null) : TagResolver.empty();
        Component rendered = template.renderComponentFromValues(nextValues, backend, owner, null, AetherText.miniMessage(), local);
        this.lastGlobalValues = nextValues;
        this.lastGlobalComponent = rendered;
        return hologram.setText(rendered, dispatcher);
    }

    public Component renderForViewer(Player viewer) {
        ExternalPlaceholderBackend backend = com.aether.text.AetherText.externalPlaceholderBackend(plugin);
        OfflinePlayer owner = ownerSupplier.get();
        UUID viewerId = viewer.getUniqueId();
        CachedRender prev = perViewerCache.get(viewerId);

        if (template.isStatic() || backend == null || !backend.isAvailable()) {
            if (prev != null && localResolverFactory == null) {
                return prev.component();
            }
            TagResolver local = localResolverFactory != null ? localResolverFactory.apply(viewer) : TagResolver.empty();
            Component rendered = template.renderComponent(null, owner, viewer, AetherText.miniMessage(viewer.locale()), local);
            if (localResolverFactory == null) {
                perViewerCache.put(viewerId, new CachedRender(null, rendered));
            }
            return rendered;
        }

        String[] nextValues = template.evaluateTokenValues(backend, owner, viewer);
        if (prev != null && localResolverFactory == null
                && CompiledPlaceholderTemplate.valuesEqual(prev.values(), nextValues)) {
            return prev.component();
        }
        TagResolver local = localResolverFactory != null ? localResolverFactory.apply(viewer) : TagResolver.empty();
        Component rendered = template.renderComponentFromValues(nextValues, backend, owner, viewer, AetherText.miniMessage(viewer.locale()), local);
        if (localResolverFactory == null) {
            perViewerCache.put(viewerId, new CachedRender(nextValues, rendered));
        }
        return rendered;
    }

    public void invalidateViewer(UUID viewerId) {
        perViewerCache.remove(viewerId);
    }

    public void invalidateAll() {
        lastGlobalValues = null;
        lastGlobalComponent = null;
        perViewerCache.clear();
    }
}
