package com.aether.gui.menu;

import com.aether.item.GuiItems;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.Context;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowCloseReason;
import net.momirealms.sparrow.ui.window.WindowSession;
import net.momirealms.sparrow.ui.window.click.WindowOutsideClick;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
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
    public static final ContextKey<Runnable> BACK_HANDLER = ContextKey.of("aether:back-handler", Runnable.class);
    private static final String DEFAULT_PAGE_KEY = "__default__";
    private static final Tag EMPTY_ARGUMENT = Tag.inserting(Component.empty());
    private static final TagResolver MISSING_ARGUMENTS = new TagResolver() {
        @Override
        public @Nullable Tag resolve(String name, ArgumentQueue args, Context context) {
            return has(name) ? EMPTY_ARGUMENT : null;
        }

        @Override
        public boolean has(String name) {
            return isArgumentKey(name);
        }
    };

    private volatile @Nullable SlotStateController slotState;
    private volatile @Nullable TickEvalFrame tickEvalFrame;
    private @Nullable Map<Integer, Object> periodicSnapshots;

    void invalidateRenderFrame() {
        tickEvalFrame = null;
        if (parent != null) {
            parent.invalidateRenderFrame();
        }
    }

    Object periodicSnapshot(int slot) {
        return periodicSnapshots != null ? periodicSnapshots.get(slot) : null;
    }

    void periodicSnapshot(int slot, Object snapshot) {
        if (periodicSnapshots == null) {
            periodicSnapshots = new java.util.HashMap<>(4);
        }
        periodicSnapshots.put(slot, snapshot);
    }

    boolean hasLiveRenderInputs() {
        return liveVarProvider != null || !multiLineLore.isEmpty()
                || (boundPages != null && !boundPages.isEmpty())
                || (boundTabs != null && !boundTabs.isEmpty())
                || parent != null && parent.hasLiveRenderInputs();
    }
    private boolean dialogAnswered;
    private final @Nullable MenuSession parent;
    private final @Nullable String contextTag;
    private final TagResolver[] staticResolvers;
    private final Map<String, Object> attributes;
    private final Map<String, String> rawVars;
    private final @Nullable String[] args;
    private final @Nullable TagResolver argumentTags;
    private final Map<String, List<String>> multiLineLore;
    private final @Nullable BiConsumer<Player, VarSink> liveVarProvider;
    private final List<Signal<?>> signals;
    private final List<KeyedSignal<UUID, ?>> viewerSignals;
    private final Map<String, VirtualInventory> virtualInventories;
    private final Consumer<NormalWindow.Builder> windowCustomizer;
    private final int initialPage;
    private final @Nullable String initialTab;
    private final WindowSession.Kind sessionKind;
    private final boolean offhandFrozen;
    private final Consumer<WindowOutsideClick> outsideClickHandler;
    private final Consumer<WindowCloseReason> sessionEndHandler;
    private volatile ConcurrentHashMap<String, Page<?>> boundPages;
    private volatile ConcurrentHashMap<String, Tab<?>> boundTabs;

    public MenuSession(
            @Nullable String contextTag,
            TagResolver[] resolvers,
            Map<String, Object> attributes
    ) {
        this(null, contextTag, resolvers, attributes, Map.of(), Map.of(), null, null, null,
                List.of(), List.of(), Map.of(), null, 0, null,
                WindowSession.Kind.RETAINED_STACK, true, null, null, null, null, false);
    }

    private MenuSession(
            @Nullable MenuSession parent,
            @Nullable String contextTag,
            TagResolver[] staticResolvers,
            Map<String, Object> attributes,
            Map<String, String> rawVars,
            Map<String, List<String>> multiLineLore,
            @Nullable String[] args,
            @Nullable TagResolver argumentTags,
            @Nullable BiConsumer<Player, VarSink> liveVarProvider,
            List<Signal<?>> signals,
            List<KeyedSignal<UUID, ?>> viewerSignals,
            Map<String, VirtualInventory> virtualInventories,
            Consumer<NormalWindow.Builder> windowCustomizer,
            int initialPage,
            @Nullable String initialTab,
            WindowSession.Kind sessionKind,
            boolean offhandFrozen,
            Consumer<WindowOutsideClick> outsideClickHandler,
            Consumer<WindowCloseReason> sessionEndHandler,
            ConcurrentHashMap<String, Page<?>> boundPages,
            ConcurrentHashMap<String, Tab<?>> boundTabs,
            boolean trustedImmutable
    ) {
        this.parent = parent;
        this.contextTag = contextTag;
        this.staticResolvers = trustedImmutable ? staticResolvers : (staticResolvers != null ? staticResolvers.clone() : new TagResolver[0]);
        this.attributes = trustedImmutable ? attributes : (attributes != null && !attributes.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(attributes)) : Map.of());
        this.rawVars = trustedImmutable ? rawVars : (rawVars != null && !rawVars.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(rawVars)) : Map.of());
        this.multiLineLore = trustedImmutable ? multiLineLore : (multiLineLore != null && !multiLineLore.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(multiLineLore)) : Map.of());
        this.args = args;
        this.argumentTags = argumentTags;
        this.liveVarProvider = liveVarProvider;
        this.signals = trustedImmutable ? signals : (signals != null && !signals.isEmpty() ? List.copyOf(signals) : List.of());
        this.viewerSignals = trustedImmutable ? viewerSignals : (viewerSignals != null && !viewerSignals.isEmpty() ? List.copyOf(viewerSignals) : List.of());
        this.virtualInventories = trustedImmutable ? virtualInventories : (virtualInventories != null && !virtualInventories.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(virtualInventories)) : Map.of());
        this.windowCustomizer = windowCustomizer;
        this.initialPage = Math.max(0, initialPage);
        this.initialTab = (initialTab != null && !initialTab.isBlank()) ? initialTab.trim().toLowerCase(Locale.ROOT) : null;
        this.sessionKind = sessionKind != null ? sessionKind : WindowSession.Kind.RETAINED_STACK;
        this.offhandFrozen = offhandFrozen;
        this.outsideClickHandler = outsideClickHandler;
        this.sessionEndHandler = sessionEndHandler;
        this.boundPages = boundPages;
        this.boundTabs = boundTabs;
    }

    MenuSession forWindow() {
        ConcurrentHashMap<String, Page<?>> pagesCopy = boundPages != null && !boundPages.isEmpty() ? new ConcurrentHashMap<>(boundPages) : null;
        ConcurrentHashMap<String, Tab<?>> tabsCopy = boundTabs != null && !boundTabs.isEmpty() ? new ConcurrentHashMap<>(boundTabs) : null;
        return new MenuSession(parent, contextTag, staticResolvers, attributes, rawVars, multiLineLore, args, argumentTags,
                liveVarProvider, signals, viewerSignals, virtualInventories, windowCustomizer, initialPage,
                initialTab, sessionKind, offhandFrozen, outsideClickHandler, sessionEndHandler,
                pagesCopy, tabsCopy, true);
    }

    private ConcurrentHashMap<String, Page<?>> pagesMap() {
        ConcurrentHashMap<String, Page<?>> m = boundPages;
        if (m == null) {
            synchronized (this) {
                m = boundPages;
                if (m == null) boundPages = m = new ConcurrentHashMap<>(2);
            }
        }
        return m;
    }

    private ConcurrentHashMap<String, Tab<?>> tabsMap() {
        ConcurrentHashMap<String, Tab<?>> m = boundTabs;
        if (m == null) {
            synchronized (this) {
                m = boundTabs;
                if (m == null) boundTabs = m = new ConcurrentHashMap<>(2);
            }
        }
        return m;
    }

    boolean answerDialog() {
        if (dialogAnswered) return false;
        dialogAnswered = true;
        return true;
    }

    @Nullable SlotStateController slotState() {
        return slotState;
    }

    SlotStateController slotState(Window window, @Nullable Plugin plugin) {
        SlotStateController controller = slotState;
        if (controller == null) {
            controller = new SlotStateController(window, plugin);
            slotState = controller;
        }
        return controller;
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

    Map<String, Object> exportVariables(@Nullable Player viewer) {
        Map<String, Object> merged = parent == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parent.exportVariables(viewer));
        attributes.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        rawVars.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        if (liveVarProvider != null && viewer != null) {
            liveVars(viewer).rawVars.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        }
        return merged;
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

    List<Signal<?>> signals() {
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

    List<KeyedSignal<UUID, ?>> viewerSignals() {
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

    VirtualInventory virtualInventory(@Nullable String id) {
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

    Consumer<NormalWindow.Builder> windowCustomizer() {
        return windowCustomizer;
    }

    public int initialPage() {
        return initialPage;
    }

    public @Nullable String initialTab() {
        if (initialTab != null) {
            return initialTab;
        }
        Object attr = attribute("initialLayout");
        if (attr == null) attr = attribute("initialTab");
        if (attr != null) {
            String s = String.valueOf(attr).trim();
            if (!s.isEmpty()) return s.toLowerCase(Locale.ROOT);
        }
        return parent != null ? parent.initialTab() : null;
    }

    public @Nullable String initialLayout() {
        return initialTab();
    }

    WindowSession.Kind sessionKind() {
        return sessionKind;
    }

    public boolean offhandFrozen() {
        return offhandFrozen;
    }

    Consumer<WindowOutsideClick> outsideClickHandler() {
        return outsideClickHandler;
    }

    Consumer<WindowCloseReason> sessionEndHandler() {
        return sessionEndHandler;
    }

    public boolean hasPerOpenBindings() {
        if (!signals.isEmpty() || !viewerSignals.isEmpty() || !virtualInventories.isEmpty()
                || (boundTabs != null && !boundTabs.isEmpty())) {
            return true;
        }
        return parent != null && parent.hasPerOpenBindings();
    }

    void bindTab(@Nullable String tabId, Tab<?> tab) {
        String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
        var map = tabsMap();
        map.put(key, Objects.requireNonNull(tab, "tab"));
        map.putIfAbsent(DEFAULT_PAGE_KEY, tab);
    }

    Tab<?> tab(@Nullable String tabId) {
        var map = boundTabs;
        if (map != null) {
            String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
            Tab<?> t = map.get(key);
            if (t != null) return t;
        }
        return parent != null ? parent.tab(tabId) : null;
    }

    void bindPage(@Nullable String sourceId, Page<?> page) {
        bindPage(null, sourceId, page);
    }

    void bindPage(@Nullable String layoutId, @Nullable String sourceId, Page<?> page) {
        String key = (sourceId == null || sourceId.isBlank())
                ? DEFAULT_PAGE_KEY
                : sourceId.trim().toLowerCase(Locale.ROOT);
        var map = pagesMap();
        map.put(key, page);
        map.putIfAbsent(DEFAULT_PAGE_KEY, page);
        if (layoutId != null && !layoutId.isBlank()) {
            map.putIfAbsent("__layout__:" + layoutId.trim().toLowerCase(Locale.ROOT), page);
        }
    }

    Page<?> page(@Nullable String sourceId) {
        var map = boundPages;
        if (map != null) {
            if (sourceId == null || sourceId.isBlank()) {
                Tab<?> activeTab = tab(null);
                if (activeTab != null && activeTab.selected().get() != null) {
                    String layoutKey = "__layout__:" + String.valueOf(activeTab.selected().get()).trim().toLowerCase(Locale.ROOT);
                    Page<?> layoutPage = map.get(layoutKey);
                    if (layoutPage != null) return layoutPage;
                }
                Page<?> def = map.get(DEFAULT_PAGE_KEY);
                if (def != null) return def;
            } else {
                Page<?> p = map.get(sourceId.trim().toLowerCase(Locale.ROOT));
                if (p != null) return p;
            }
        }
        return parent != null ? parent.page(sourceId) : null;
    }

    Map<String, Page<?>> boundPages() {
        var local = boundPages != null ? boundPages : Map.<String, Page<?>>of();
        if (parent == null) return local;
        Map<String, Page<?>> inherited = parent.boundPages();
        if (inherited.isEmpty()) return local;
        if (local.isEmpty()) return inherited;
        Map<String, Page<?>> merged = new LinkedHashMap<>(inherited);
        merged.putAll(local);
        return merged;
    }

    public String resolveConditionValue(String key, @Nullable Player viewer) {
        return key == null ? "" : resolveNormalizedConditionValue(key.trim().toLowerCase(Locale.ROOT), viewer);
    }

    String resolveNormalizedConditionValue(String key, @Nullable Player viewer) {
        String found = findNormalizedConditionValue(key, viewer);
        return found != null ? found : "";
    }

    @Nullable String findNormalizedConditionValue(String key, @Nullable Player viewer) {
        if ("context".equals(key)) {
            return contextTag();
        }
        if (args != null && isArgumentKey(key)) {
            try {
                int index = Integer.parseInt(key);
                return index < args.length ? args[index] : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        String pageVal = resolvePageVar(key);
        if (pageVal != null) return pageVal;
        String tabVal = resolveTabVar(key);
        if (tabVal != null) return tabVal;

        if (liveVarProvider != null && viewer != null) {
            String live = liveVars(viewer).rawVars.get(key);
            if (live != null) return live;
        }
        String local = rawVars.get(key);
        if (local != null) return local;

        Object attr = attributes.get(key);
        if (attr != null) return String.valueOf(attr);
        if (parent != null) return parent.findNormalizedConditionValue(key, viewer);
        if (viewer != null) {
            if ("player".equals(key)) return viewer.getName();
            if ("uuid".equals(key)) return viewer.getUniqueId().toString();
        }
        return null;
    }

    <T> T withRenderScope(Player viewer, java.util.function.Supplier<T> action) {
        if (this == EMPTY) {
            return PlaceholderEvalScope.call(action);
        }
        UUID viewerId = viewer.getUniqueId();
        int tick = viewer.getTicksLived();
        TickEvalFrame frame = tickEvalFrame;
        if (frame == null || frame.tick() != tick || !frame.viewer().equals(viewerId)) {
            frame = new TickEvalFrame(viewerId, tick, new PlaceholderEvalScope());
            tickEvalFrame = frame;
        }
        return PlaceholderEvalScope.callWith(frame.scope(), action);
    }

    private VarSink liveVars(Player viewer) {
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        return scope == null ? computeLiveVars(viewer) : scope.computeFrameAttr(
                new FrameRenderKey(this, viewer.getUniqueId(), true), () -> computeLiveVars(viewer));
    }

    private VarSink computeLiveVars(Player viewer) {
        VarSink sink = new VarSink();
        liveVarProvider.accept(viewer, sink);
        return sink;
    }

    public ResolvedRender resolveRender(@Nullable Player viewer) {
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        if (scope != null) {
            Page<?> primary = page(null);
            int cur = primary != null ? primary.page().get() : -1;
            int total = primary != null ? primary.count().get() : -1;
            Tab<?> primaryTab = tab(null);
            Object activeTab = primaryTab != null ? primaryTab.selected().get() : null;
            var key = new ResolvedRenderKey(this, viewer != null ? viewer.getUniqueId() : null, cur, total, activeTab);
            return scope.computeFrameAttr(key, () -> computeResolvedRender(viewer));
        }
        return computeResolvedRender(viewer);
    }

    private ResolvedRender computeResolvedRender(@Nullable Player viewer) {
        List<TagResolver> resolvers = new ArrayList<>(16);
        Map<String, List<String>> loreMap = new LinkedHashMap<>();
        if (viewer != null) resolvers.add(Placeholder.unparsed("player", viewer.getName()));
        collectRender(viewer, resolvers, loreMap, true);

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
        Tab<?> primaryTab = tab(null);
        if (primaryTab != null && primaryTab.selected().get() != null) {
            String activeTab = String.valueOf(primaryTab.selected().get());
            resolvers.add(Placeholder.unparsed("layout", activeTab));
            resolvers.add(Placeholder.unparsed("tab", activeTab));
            resolvers.add(Placeholder.unparsed("tab_active", activeTab));
        }
        return new ResolvedRender(
                resolvers.toArray(new TagResolver[0]),
                loreMap.isEmpty() ? Map.of() : loreMap
        );
    }

    private record TickEvalFrame(UUID viewer, int tick, PlaceholderEvalScope scope) {}

    private record FrameRenderKey(MenuSession session, @Nullable UUID viewerId, boolean liveOnly) {}

    private record ResolvedRenderKey(MenuSession session, @Nullable UUID viewerId, int page, int total, @Nullable Object activeTab) {}

    public TagResolver[] resolveResolvers(@Nullable Player viewer) {
        return resolveRender(viewer).resolvers();
    }

    private void collectRender(@Nullable Player viewer, List<TagResolver> outResolvers,
                               Map<String, List<String>> outLore, boolean inheritArguments) {
        if (parent != null) {
            parent.collectRender(viewer, outResolvers, outLore, inheritArguments && argumentTags == null);
        }
        if (inheritArguments && argumentTags != null) outResolvers.add(argumentTags);
        for (TagResolver r : staticResolvers) {
            if (r != null) {
                outResolvers.add(r);
            }
        }
        if (!multiLineLore.isEmpty()) {
            outLore.putAll(multiLineLore);
        }
        if (liveVarProvider != null && viewer != null) {
            VarSink sink = liveVars(viewer);
            outResolvers.addAll(sink.resolvers);
            if (!sink.loreVars.isEmpty()) {
                outLore.putAll(sink.loreVars);
            }
        }
    }

    private @Nullable String resolvePageVar(String lowerKey) {
        switch (lowerKey) {
            case "page.current", "page_current", "page", "current", "page.total", "page_total", "total_pages",
                 "total", "page.has_prev", "page_has_prev", "page.has_next", "page_has_next" -> {}
            default -> { return null; }
        }
        Page<?> p = page(null);
        if (p == null) return null;
        return switch (lowerKey) {
            case "page.current", "page_current", "page", "current" -> String.valueOf(p.page().get() + 1);
            case "page.total", "page_total", "total_pages", "total" -> String.valueOf(Math.max(1, p.count().get()));
            case "page.has_prev", "page_has_prev" -> String.valueOf(p.page().get() > 0);
            case "page.has_next", "page_has_next" -> String.valueOf(p.page().get() + 1 < Math.max(1, p.count().get()));
            default -> null;
        };
    }

    private @Nullable String resolveTabVar(String lowerKey) {
        if (!"layout".equals(lowerKey) && !"tab".equals(lowerKey)
                && !"tab.active".equals(lowerKey) && !"tab_active".equals(lowerKey)) {
            return null;
        }
        Tab<?> t = tab(null);
        if (t == null) {
            return null;
        }
        Object selected = t.selected().get();
        return selected != null ? String.valueOf(selected) : "";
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

    private static boolean isArgumentKey(String key) {
        if (key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public static final class Builder {
        private final @Nullable MenuSession parent;
        private @Nullable String contextTag;
        private final List<TagResolver> resolvers = new ArrayList<>();
        private final Map<String, Object> attributes = new LinkedHashMap<>();
        private final Map<String, String> rawVars = new LinkedHashMap<>();
        private final Map<String, List<String>> loreVars = new LinkedHashMap<>();
        private @Nullable BiConsumer<Player, VarSink> liveVarProvider;
        private @Nullable String[] args;
        private @Nullable TagResolver argumentTags;
        private final List<Signal<?>> signals = new ArrayList<>();
        private final List<KeyedSignal<UUID, ?>> viewerSignals = new ArrayList<>();
        private final Map<String, VirtualInventory> virtualInventories = new LinkedHashMap<>();
        private Consumer<NormalWindow.Builder> windowCustomizer;
        private int initialPage = 0;
        private @Nullable String initialTab;
        private WindowSession.Kind sessionKind = WindowSession.Kind.RETAINED_STACK;
        private boolean offhandFrozen = true;
        private Consumer<WindowOutsideClick> outsideClickHandler;
        private Consumer<WindowCloseReason> sessionEndHandler;
        private final Map<String, Tab<?>> tabs = new LinkedHashMap<>();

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

        public Builder args(List<String> args) {
            return args(args, args);
        }

        Builder args(List<String> args, List<String> formatted) {
            this.args = args.toArray(String[]::new);
            TagResolver.Builder tags = TagResolver.builder().resolver(MISSING_ARGUMENTS);
            for (int i = 0; i < formatted.size(); i++) {
                tags.resolver(Placeholder.parsed(Integer.toString(i), GuiItems.normalizePlaceholders(formatted.get(i))));
            }
            this.argumentTags = tags.build();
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

        public Builder signal(@Nullable AetherSignal<?> signal) {
            if (signal != null) {
                this.signals.add(signal.unwrap());
            }
            return this;
        }

        public Builder viewerSignal(@Nullable KeyedAetherSignal<UUID, ?> viewerSignal) {
            if (viewerSignal != null) {
                this.viewerSignals.add(viewerSignal.unwrap());
            }
            return this;
        }

        public Builder virtualInventory(String id, com.aether.gui.inventory.GuiVirtualInventory inventory) {
            Objects.requireNonNull(inventory, "inventory");
            String key = (id == null || id.isBlank()) ? "default" : id.trim().toLowerCase(Locale.ROOT);
            this.virtualInventories.put(key, (VirtualInventory) inventory.rawHandle());
            return this;
        }

        public Builder onWindowOpen(@Nullable Consumer<GuiWindow> handler) {
            if (handler != null) {
                windowCustomizer(w -> w.addOpenHandler(opened -> handler.accept(GuiWindow.wrap(opened))));
            }
            return this;
        }

        public Builder onWindowClose(@Nullable Consumer<GuiWindow> handler) {
            if (handler != null) {
                windowCustomizer(w -> w.addCloseHandler((closed, reason) -> handler.accept(GuiWindow.wrap(closed))));
            }
            return this;
        }

        Builder windowCustomizer(Consumer<NormalWindow.Builder> customizer) {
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

        public Builder initialTab(@Nullable String initialTab) {
            this.initialTab = (initialTab != null && !initialTab.isBlank()) ? initialTab.trim().toLowerCase(Locale.ROOT) : null;
            return this;
        }

        Builder sessionKind(WindowSession.Kind sessionKind) {
            if (sessionKind != null) {
                this.sessionKind = sessionKind;
            }
            return this;
        }

        public Builder offhandFrozen(boolean offhandFrozen) {
            this.offhandFrozen = offhandFrozen;
            return this;
        }

        Builder outsideClickHandler(Consumer<WindowOutsideClick> handler) {
            this.outsideClickHandler = handler;
            return this;
        }

        public Builder sessionEndHandler(@Nullable Consumer<String> handler) {
            this.sessionEndHandler = handler == null ? null : reason -> handler.accept(reason != null ? reason.name() : "");
            return this;
        }

        Builder tab(String id, Tab<?> tab) {
            Objects.requireNonNull(tab, "tab");
            String key = (id == null || id.isBlank()) ? DEFAULT_PAGE_KEY : id.trim().toLowerCase(Locale.ROOT);
            this.tabs.put(key, tab);
            return this;
        }

        public MenuSession build() {
            ConcurrentHashMap<String, Tab<?>> tabMap = null;
            if (!tabs.isEmpty()) {
                tabMap = new ConcurrentHashMap<>(Math.max(2, tabs.size()));
                for (var e : tabs.entrySet()) {
                    tabMap.put(e.getKey(), e.getValue());
                    tabMap.putIfAbsent(DEFAULT_PAGE_KEY, e.getValue());
                }
            }
            return new MenuSession(
                    parent, contextTag, resolvers.toArray(new TagResolver[0]),
                    attributes, rawVars, loreVars, args, argumentTags, liveVarProvider,
                    signals, viewerSignals, virtualInventories, windowCustomizer,
                    initialPage, initialTab, sessionKind, offhandFrozen,
                    outsideClickHandler, sessionEndHandler, null, tabMap, false);
        }
    }
}
