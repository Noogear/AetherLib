package com.aether.gui.menu;

import com.aether.item.GuiItems;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Scroll;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.WindowCloseReason;
import net.momirealms.sparrow.ui.window.WindowSession;
import net.momirealms.sparrow.ui.window.click.WindowOutsideClick;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Per-window or per-entry declarative session payload supporting:
 * <ul>
 *   <li>Parent-child inheritance (entry sessions inherit window context; child windows can inherit parent context)</li>
 *   <li>Strongly-typed {@link ContextKey} attributes</li>
 *   <li>Static and live-evaluated template variables (for {@link MenuCondition} and MiniMessage placeholders)</li>
 *   <li>Session-scoped reactive {@link Signal}s, {@link KeyedSignal}s, {@link VirtualInventory} slots,
 *       window customizers, and live {@link Page} bindings</li>
 * </ul>
 */
public final class MenuSession {

    public static final MenuSession EMPTY = new MenuSession(null, new TagResolver[0], Map.of());
    private static final String DEFAULT_PAGE_KEY = "__default__";

    private final @Nullable MenuSession parent;
    private final @Nullable String contextTag;
    private final TagResolver[] staticResolvers;
    private final Map<String, Object> attributes;
    private final Map<String, String> rawVars;
    private final Map<String, List<String>> multiLineLore;
    private final @Nullable BiConsumer<Player, VarSink> liveVarProvider;
    private final List<Signal<?>> signals;
    private final List<KeyedSignal<UUID, ?>> viewerSignals;
    private final Map<String, VirtualInventory> virtualInventories;
    private final @Nullable Consumer<NormalWindow.Builder> windowCustomizer;
    private final int initialPage;
    private final WindowSession.Kind sessionKind;
    private final boolean offhandFrozen;
    private final @Nullable Consumer<WindowOutsideClick> outsideClickHandler;
    private final @Nullable Consumer<WindowCloseReason> sessionEndHandler;
    private final ConcurrentHashMap<String, Page<?>> boundPages;
    private final ConcurrentHashMap<String, Tab<?>> boundTabs;
    private final ConcurrentHashMap<String, Scroll<?>> boundScrolls;

    public MenuSession(
            @Nullable String contextTag,
            TagResolver[] resolvers,
            Map<String, Object> attributes
    ) {
        this(null, contextTag, resolvers, attributes, Map.of(), Map.of(), null,
                List.of(), List.of(), Map.of(), null, 0,
                WindowSession.Kind.RETAINED_STACK, true, null, null, null, null, null);
    }

    private MenuSession(
            @Nullable MenuSession parent,
            @Nullable String contextTag,
            TagResolver[] staticResolvers,
            Map<String, Object> attributes,
            Map<String, String> rawVars,
            Map<String, List<String>> multiLineLore,
            @Nullable BiConsumer<Player, VarSink> liveVarProvider,
            List<Signal<?>> signals,
            List<KeyedSignal<UUID, ?>> viewerSignals,
            Map<String, VirtualInventory> virtualInventories,
            @Nullable Consumer<NormalWindow.Builder> windowCustomizer,
            int initialPage,
            WindowSession.Kind sessionKind,
            boolean offhandFrozen,
            @Nullable Consumer<WindowOutsideClick> outsideClickHandler,
            @Nullable Consumer<WindowCloseReason> sessionEndHandler,
            @Nullable ConcurrentHashMap<String, Page<?>> boundPages,
            @Nullable ConcurrentHashMap<String, Tab<?>> boundTabs,
            @Nullable ConcurrentHashMap<String, Scroll<?>> boundScrolls
    ) {
        this.parent = parent;
        this.contextTag = contextTag;
        this.staticResolvers = staticResolvers != null ? staticResolvers.clone() : new TagResolver[0];
        this.attributes = attributes != null && !attributes.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(attributes))
                : Map.of();
        this.rawVars = rawVars != null && !rawVars.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(rawVars))
                : Map.of();
        this.multiLineLore = multiLineLore != null && !multiLineLore.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(multiLineLore))
                : Map.of();
        this.liveVarProvider = liveVarProvider;
        this.signals = signals != null && !signals.isEmpty() ? List.copyOf(signals) : List.of();
        this.viewerSignals = viewerSignals != null && !viewerSignals.isEmpty() ? List.copyOf(viewerSignals) : List.of();
        this.virtualInventories = virtualInventories != null && !virtualInventories.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(virtualInventories))
                : Map.of();
        this.windowCustomizer = windowCustomizer;
        this.initialPage = Math.max(0, initialPage);
        this.sessionKind = sessionKind != null ? sessionKind : WindowSession.Kind.RETAINED_STACK;
        this.offhandFrozen = offhandFrozen;
        this.outsideClickHandler = outsideClickHandler;
        this.sessionEndHandler = sessionEndHandler;
        this.boundPages = boundPages != null ? boundPages : new ConcurrentHashMap<>(2);
        this.boundTabs = boundTabs != null ? boundTabs : new ConcurrentHashMap<>(2);
        this.boundScrolls = boundScrolls != null ? boundScrolls : new ConcurrentHashMap<>(2);
    }

    public static Builder builder() {
        return new Builder(null);
    }

    public static MenuSession of(TagResolver... resolvers) {
        return new MenuSession(null, resolvers, Map.of());
    }

    public static MenuSession ofContext(@Nullable String contextTag, TagResolver... resolvers) {
        return new MenuSession(contextTag, resolvers, Map.of());
    }

    public Builder child() {
        return new Builder(this);
    }

    public @Nullable MenuSession parent() {
        return parent;
    }

    public @Nullable String contextTag() {
        if (contextTag != null) {
            return contextTag;
        }
        return parent != null ? parent.contextTag() : null;
    }

    public TagResolver[] resolvers() {
        return resolveResolvers(null);
    }

    public Map<String, Object> attributes() {
        if (parent == null) {
            return attributes;
        }
        Map<String, Object> merged = new LinkedHashMap<>(parent.attributes());
        merged.putAll(attributes);
        return Collections.unmodifiableMap(merged);
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T attribute(String key) {
        if (key == null) return null;
        Object local = attributes.get(key);
        if (local != null) {
            return (T) local;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (!lower.equals(key)) {
            local = attributes.get(lower);
            if (local != null) {
                return (T) local;
            }
        }
        return parent != null ? parent.attribute(key) : null;
    }

    public <T> @Nullable T get(ContextKey<T> key) {
        Objects.requireNonNull(key, "key");
        Object raw = attributes.get(key.name());
        if (raw != null) {
            return key.cast(raw);
        }
        return parent != null ? parent.get(key) : null;
    }

    public boolean has(ContextKey<?> key) {
        return get(key) != null;
    }

    public <T> T require(ContextKey<T> key) {
        T val = get(key);
        if (val == null) {
            throw new IllegalStateException("Missing required MenuSession ContextKey: " + key);
        }
        return val;
    }

    public List<Signal<?>> signals() {
        if (parent == null) {
            return signals;
        }
        List<Signal<?>> parentSigs = parent.signals();
        if (parentSigs.isEmpty()) return signals;
        if (signals.isEmpty()) return parentSigs;
        List<Signal<?>> all = new ArrayList<>(parentSigs.size() + signals.size());
        all.addAll(parentSigs);
        all.addAll(signals);
        return all;
    }

    public List<KeyedSignal<UUID, ?>> viewerSignals() {
        if (parent == null) {
            return viewerSignals;
        }
        List<KeyedSignal<UUID, ?>> parentSigs = parent.viewerSignals();
        if (parentSigs.isEmpty()) return viewerSignals;
        if (viewerSignals.isEmpty()) return parentSigs;
        List<KeyedSignal<UUID, ?>> all = new ArrayList<>(parentSigs.size() + viewerSignals.size());
        all.addAll(parentSigs);
        all.addAll(viewerSignals);
        return all;
    }

    public @Nullable VirtualInventory virtualInventory(@Nullable String id) {
        String key = (id == null || id.isBlank()) ? "default" : id.trim().toLowerCase(Locale.ROOT);
        VirtualInventory found = virtualInventories.get(key);
        if (found != null) {
            return found;
        }
        if (found == null && virtualInventories.size() == 1 && "default".equals(key)) {
            return virtualInventories.values().iterator().next();
        }
        return parent != null ? parent.virtualInventory(id) : null;
    }

    public @Nullable Consumer<NormalWindow.Builder> windowCustomizer() {
        return windowCustomizer;
    }

    public int initialPage() {
        return initialPage;
    }

    public WindowSession.Kind sessionKind() {
        return sessionKind;
    }

    public boolean offhandFrozen() {
        return offhandFrozen;
    }

    public @Nullable Consumer<WindowOutsideClick> outsideClickHandler() {
        return outsideClickHandler;
    }

    public @Nullable Consumer<WindowCloseReason> sessionEndHandler() {
        return sessionEndHandler;
    }

    public boolean hasPerOpenBindings() {
        if (!signals.isEmpty() || !viewerSignals.isEmpty() || !virtualInventories.isEmpty()
                || !boundTabs.isEmpty() || !boundScrolls.isEmpty()) {
            return true;
        }
        return parent != null && parent.hasPerOpenBindings();
    }

    public void bindTab(@Nullable String tabId, Tab<?> tab) {
        String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
        boundTabs.put(key, Objects.requireNonNull(tab, "tab"));
        boundTabs.putIfAbsent(DEFAULT_PAGE_KEY, tab);
    }

    public @Nullable Tab<?> tab(@Nullable String tabId) {
        String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
        Tab<?> t = boundTabs.get(key);
        if (t != null) return t;
        return parent != null ? parent.tab(tabId) : null;
    }

    public void bindScroll(@Nullable String scrollId, Scroll<?> scroll) {
        String key = (scrollId == null || scrollId.isBlank()) ? DEFAULT_PAGE_KEY : scrollId.trim().toLowerCase(Locale.ROOT);
        boundScrolls.put(key, Objects.requireNonNull(scroll, "scroll"));
        boundScrolls.putIfAbsent(DEFAULT_PAGE_KEY, scroll);
    }

    public @Nullable Scroll<?> scroll(@Nullable String scrollId) {
        String key = (scrollId == null || scrollId.isBlank()) ? DEFAULT_PAGE_KEY : scrollId.trim().toLowerCase(Locale.ROOT);
        Scroll<?> s = boundScrolls.get(key);
        if (s != null) return s;
        return parent != null ? parent.scroll(scrollId) : null;
    }

    void bindPage(@Nullable String sourceId, Page<?> page) {
        String key = (sourceId == null || sourceId.isBlank())
                ? DEFAULT_PAGE_KEY
                : sourceId.trim().toLowerCase(Locale.ROOT);
        boundPages.put(key, page);
        boundPages.putIfAbsent(DEFAULT_PAGE_KEY, page);
    }

    public @Nullable Page<?> page(@Nullable String sourceId) {
        String key = (sourceId == null || sourceId.isBlank())
                ? DEFAULT_PAGE_KEY
                : sourceId.trim().toLowerCase(Locale.ROOT);
        Page<?> p = boundPages.get(key);
        if (p != null) {
            return p;
        }
        return parent != null ? parent.page(sourceId) : null;
    }

    Map<String, Page<?>> boundPages() {
        if (parent == null || parent.boundPages.isEmpty()) {
            return boundPages;
        }
        Map<String, Page<?>> merged = new LinkedHashMap<>(parent.boundPages());
        merged.putAll(boundPages);
        return merged;
    }

    public String resolveConditionValue(String key, @Nullable Player viewer) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        if ("context".equalsIgnoreCase(key)) {
            String tag = contextTag();
            return tag != null ? tag : "";
        }
        String lower = key.trim().toLowerCase(Locale.ROOT);
        String normalized = GuiItems.normalizeTagKey(lower);

        // Live page state variables (page.current, page.total, page.has_prev, page.has_next, etc.)
        String pageVal = resolvePageVar(lower);
        if (pageVal != null) {
            return pageVal;
        }

        // Live dynamic vars from provider
        if (liveVarProvider != null && viewer != null) {
            VarSink sink = new VarSink();
            liveVarProvider.accept(viewer, sink);
            String live = sink.rawVars.get(lower);
            if (live != null) return live;
            live = sink.rawVars.get(normalized);
            if (live != null) return live;
        }

        String local = rawVars.get(lower);
        if (local != null) return local;
        local = rawVars.get(normalized);
        if (local != null) return local;

        Object attr = attributes.get(key);
        if (attr == null) attr = attributes.get(lower);
        if (attr != null) {
            return String.valueOf(attr);
        }
        if (parent != null) {
            return parent.resolveConditionValue(key, viewer);
        }
        return "";
    }

    public ResolvedRender resolveRender(@Nullable Player viewer) {
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        if (scope != null) {
            FrameRenderKey key = new FrameRenderKey(this, viewer != null ? viewer.getUniqueId() : null);
            return scope.computeFrameAttr(key, () -> computeResolvedRender(viewer));
        }
        return computeResolvedRender(viewer);
    }

    private ResolvedRender computeResolvedRender(@Nullable Player viewer) {
        List<TagResolver> resolvers = new ArrayList<>(16);
        Map<String, List<String>> loreMap = new LinkedHashMap<>();
        collectRender(viewer, resolvers, loreMap);

        // Inject live page state placeholders if any page is bound
        Page<?> primary = page(null);
        if (primary != null) {
            int cur = primary.page().get() + 1;
            int total = Math.max(1, primary.count().get());
            String curStr = String.valueOf(cur);
            String totalStr = String.valueOf(total);
            resolvers.add(Placeholder.unparsed("page", curStr));
            resolvers.add(Placeholder.unparsed("total_pages", totalStr));
            resolvers.add(Placeholder.unparsed("current", curStr));
            resolvers.add(Placeholder.unparsed("total", totalStr));
            resolvers.add(Placeholder.unparsed("page_current", curStr));
            resolvers.add(Placeholder.unparsed("page_total", totalStr));
            resolvers.add(Placeholder.unparsed("page_has_prev", String.valueOf(cur > 1)));
            resolvers.add(Placeholder.unparsed("page_has_next", String.valueOf(cur < total)));
        }
        if (viewer != null) {
            resolvers.add(Placeholder.unparsed("player", viewer.getName()));
        }

        return new ResolvedRender(
                resolvers.toArray(new TagResolver[0]),
                loreMap.isEmpty() ? Map.of() : loreMap
        );
    }

    private static final class FrameRenderKey {
        final MenuSession session;
        final @Nullable UUID viewerId;

        FrameRenderKey(MenuSession session, @Nullable UUID viewerId) {
            this.session = session;
            this.viewerId = viewerId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof FrameRenderKey k && k.session == session && Objects.equals(k.viewerId, viewerId);
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(session) * 31 + Objects.hashCode(viewerId);
        }
    }

    public TagResolver[] resolveResolvers(@Nullable Player viewer) {
        return resolveRender(viewer).resolvers();
    }

    private void collectRender(@Nullable Player viewer, List<TagResolver> outResolvers, Map<String, List<String>> outLore) {
        if (parent != null) {
            parent.collectRender(viewer, outResolvers, outLore);
        }
        for (TagResolver r : staticResolvers) {
            if (r != null) {
                outResolvers.add(r);
            }
        }
        if (!multiLineLore.isEmpty()) {
            outLore.putAll(multiLineLore);
        }
        if (liveVarProvider != null && viewer != null) {
            VarSink sink = new VarSink();
            liveVarProvider.accept(viewer, sink);
            outResolvers.addAll(sink.resolvers);
            if (!sink.loreVars.isEmpty()) {
                outLore.putAll(sink.loreVars);
            }
        }
    }

    private @Nullable String resolvePageVar(String lowerKey) {
        Page<?> p = page(null);
        if (p == null) {
            return null;
        }
        return switch (lowerKey) {
            case "page.current", "page_current", "page", "current" -> String.valueOf(p.page().get() + 1);
            case "page.total", "page_total", "total_pages", "total" -> String.valueOf(Math.max(1, p.count().get()));
            case "page.has_prev", "page_has_prev" -> String.valueOf(p.page().get() > 0);
            case "page.has_next", "page_has_next" -> String.valueOf(p.page().get() + 1 < Math.max(1, p.count().get()));
            default -> null;
        };
    }

    public record ResolvedRender(TagResolver[] resolvers, Map<String, List<String>> multiLineLore) {
    }

    public static final class VarSink {
        final Map<String, String> rawVars = new LinkedHashMap<>();
        final List<TagResolver> resolvers = new ArrayList<>();
        final Map<String, List<String>> loreVars = new LinkedHashMap<>();

        public VarSink var(String key, @Nullable Object value) {
            String str = value != null ? String.valueOf(value) : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) {
                rawVars.put(tag, str);
            }
            resolvers.add(Placeholder.unparsed(tag, str));
            return this;
        }

        public VarSink parsedVar(String key, @Nullable String miniMessage) {
            String str = miniMessage != null ? miniMessage : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) {
                rawVars.put(tag, str);
            }
            resolvers.add(Placeholder.parsed(tag, GuiItems.normalizePlaceholders(str)));
            return this;
        }

        public VarSink componentVar(String key, @Nullable Component component) {
            String tag = GuiItems.normalizeTagKey(key);
            resolvers.add(Placeholder.component(tag, component != null ? component : Component.empty()));
            return this;
        }

        public VarSink resolver(TagResolver... extra) {
            if (extra != null) {
                for (TagResolver r : extra) {
                    if (r != null) resolvers.add(r);
                }
            }
            return this;
        }

        public VarSink loreVar(String key, @Nullable List<String> lines) {
            loreVars.put(GuiItems.normalizeTagKey(key), lines != null ? List.copyOf(lines) : List.of());
            return this;
        }
    }

    public static final class Builder {
        private final @Nullable MenuSession parent;
        private @Nullable String contextTag;
        private final List<TagResolver> resolvers = new ArrayList<>();
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private final Map<String, String> rawVars = new LinkedHashMap<>();
        private final Map<String, List<String>> loreVars = new LinkedHashMap<>();
        private @Nullable BiConsumer<Player, VarSink> liveVarProvider;
        private final List<Signal<?>> signals = new ArrayList<>();
        private final List<KeyedSignal<UUID, ?>> viewerSignals = new ArrayList<>();
        private final Map<String, VirtualInventory> virtualInventories = new LinkedHashMap<>();
        private @Nullable Consumer<NormalWindow.Builder> windowCustomizer;
        private int initialPage = 0;
        private WindowSession.Kind sessionKind = WindowSession.Kind.RETAINED_STACK;
        private boolean offhandFrozen = true;
        private @Nullable Consumer<WindowOutsideClick> outsideClickHandler;
        private @Nullable Consumer<WindowCloseReason> sessionEndHandler;
        private final Map<String, Tab<?>> tabs = new LinkedHashMap<>();
        private final Map<String, Scroll<?>> scrolls = new LinkedHashMap<>();

        private Builder(@Nullable MenuSession parent) {
            this.parent = parent;
        }

        public Builder contextTag(@Nullable String contextTag) {
            this.contextTag = contextTag;
            return this;
        }

        public <T> Builder attr(ContextKey<T> key, @Nullable T value) {
            Objects.requireNonNull(key, "key");
            if (value != null) {
                this.attributes.put(key.name(), value);
            }
            return this;
        }

        public Builder attr(String key, @Nullable Object value) {
            if (key != null && !key.isBlank() && value != null) {
                this.attributes.put(key, value);
            }
            return this;
        }

        public Builder var(String key, @Nullable Object value) {
            String str = value != null ? String.valueOf(value) : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) {
                rawVars.put(tag, str);
            }
            resolvers.add(Placeholder.unparsed(tag, str));
            return this;
        }

        public Builder parsedVar(String key, @Nullable String miniMessage) {
            String str = miniMessage != null ? miniMessage : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) {
                rawVars.put(tag, str);
            }
            resolvers.add(Placeholder.parsed(tag, GuiItems.normalizePlaceholders(str)));
            return this;
        }

        public Builder componentVar(String key, @Nullable Component component) {
            String tag = GuiItems.normalizeTagKey(key);
            resolvers.add(Placeholder.component(tag, component != null ? component : Component.empty()));
            return this;
        }

        public Builder resolver(TagResolver... extra) {
            if (extra != null) {
                for (TagResolver r : extra) {
                    if (r != null) resolvers.add(r);
                }
            }
            return this;
        }

        public Builder loreVar(String key, @Nullable List<String> lines) {
            loreVars.put(GuiItems.normalizeTagKey(key), lines != null ? List.copyOf(lines) : List.of());
            return this;
        }

        public Builder liveVars(BiConsumer<Player, VarSink> provider) {
            this.liveVarProvider = Objects.requireNonNull(provider, "provider");
            return this;
        }

        public Builder signal(Signal<?> signal) {
            if (signal != null) {
                this.signals.add(signal);
            }
            return this;
        }

        public Builder viewerSignal(KeyedSignal<UUID, ?> viewerSignal) {
            if (viewerSignal != null) {
                this.viewerSignals.add(viewerSignal);
            }
            return this;
        }

        public Builder virtualInventory(String id, VirtualInventory inventory) {
            Objects.requireNonNull(inventory, "inventory");
            String key = (id == null || id.isBlank()) ? "default" : id.trim().toLowerCase(Locale.ROOT);
            this.virtualInventories.put(key, inventory);
            return this;
        }

        public Builder windowCustomizer(@Nullable Consumer<NormalWindow.Builder> customizer) {
            if (customizer != null) {
                Consumer<NormalWindow.Builder> prev = this.windowCustomizer;
                this.windowCustomizer = prev == null ? customizer : prev.andThen(customizer);
            }
            return this;
        }

        public Builder initialPage(int initialPage) {
            this.initialPage = Math.max(0, initialPage);
            return this;
        }

        public Builder sessionKind(WindowSession.Kind sessionKind) {
            if (sessionKind != null) {
                this.sessionKind = sessionKind;
            }
            return this;
        }

        public Builder offhandFrozen(boolean offhandFrozen) {
            this.offhandFrozen = offhandFrozen;
            return this;
        }

        public Builder outsideClickHandler(@Nullable Consumer<WindowOutsideClick> handler) {
            this.outsideClickHandler = handler;
            return this;
        }

        public Builder sessionEndHandler(@Nullable Consumer<WindowCloseReason> handler) {
            this.sessionEndHandler = handler;
            return this;
        }

        public Builder tab(String id, Tab<?> tab) {
            Objects.requireNonNull(tab, "tab");
            String key = (id == null || id.isBlank()) ? DEFAULT_PAGE_KEY : id.trim().toLowerCase(Locale.ROOT);
            this.tabs.put(key, tab);
            return this;
        }

        public Builder scroll(String id, Scroll<?> scroll) {
            Objects.requireNonNull(scroll, "scroll");
            String key = (id == null || id.isBlank()) ? DEFAULT_PAGE_KEY : id.trim().toLowerCase(Locale.ROOT);
            this.scrolls.put(key, scroll);
            return this;
        }

        public MenuSession build() {
            ConcurrentHashMap<String, Tab<?>> tabMap = new ConcurrentHashMap<>(Math.max(2, tabs.size()));
            tabs.forEach((k, v) -> {
                tabMap.put(k, v);
                tabMap.putIfAbsent(DEFAULT_PAGE_KEY, v);
            });
            ConcurrentHashMap<String, Scroll<?>> scrollMap = new ConcurrentHashMap<>(Math.max(2, scrolls.size()));
            scrolls.forEach((k, v) -> {
                scrollMap.put(k, v);
                scrollMap.putIfAbsent(DEFAULT_PAGE_KEY, v);
            });
            return new MenuSession(
                    parent,
                    contextTag,
                    resolvers.toArray(new TagResolver[0]),
                    attributes,
                    rawVars,
                    loreVars,
                    liveVarProvider,
                    signals,
                    viewerSignals,
                    virtualInventories,
                    windowCustomizer,
                    initialPage,
                    sessionKind,
                    offhandFrozen,
                    outsideClickHandler,
                    sessionEndHandler,
                    null,
                    tabMap,
                    scrollMap
            );
        }
    }
}
