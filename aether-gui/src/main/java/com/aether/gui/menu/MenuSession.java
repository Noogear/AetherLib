package com.aether.gui.menu;

import com.aether.item.GuiItems;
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
import java.util.function.Supplier;

/**
 * Per-window or per-entry declarative session payload supporting parent-child inheritance,
 * strongly-typed {@link ContextKey} attributes, static/live variables, reactive signals,
 * and window bindings (delegated to {@link MenuSessionBindings} &amp; {@link MenuSessionRenderSupport}).
 */
public final class MenuSession {

    public static final MenuSession EMPTY = new MenuSession(null, new TagResolver[0], Map.of());
    public static final ContextKey<Runnable> BACK_HANDLER = ContextKey.of("aether:back-handler", Runnable.class);
    private static final Tag EMPTY_ARGUMENT = Tag.inserting(Component.empty());
    private static final TagResolver MISSING_ARGUMENTS = new TagResolver() {
        @Override public @Nullable Tag resolve(String name, ArgumentQueue args, Context context) {
            return has(name) ? EMPTY_ARGUMENT : null;
        }
        @Override public boolean has(String name) { return MenuSessionRenderSupport.isArgumentKey(name); }
    };

    private final MenuSessionBindings bindings;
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

    public MenuSession(@Nullable String contextTag, TagResolver[] resolvers, Map<String, Object> attributes) {
        this(null, contextTag, resolvers, attributes, Map.of(), Map.of(), null, null, null,
                List.of(), List.of(), Map.of(), null, 0, null,
                WindowSession.Kind.RETAINED_STACK, true, null, null, new MenuSessionBindings(null, null), false);
    }

    private MenuSession(
            @Nullable MenuSession parent, @Nullable String contextTag, TagResolver[] staticResolvers,
            Map<String, Object> attributes, Map<String, String> rawVars, Map<String, List<String>> multiLineLore,
            @Nullable String[] args, @Nullable TagResolver argumentTags, @Nullable BiConsumer<Player, VarSink> liveVarProvider,
            List<Signal<?>> signals, List<KeyedSignal<UUID, ?>> viewerSignals, Map<String, VirtualInventory> virtualInventories,
            Consumer<NormalWindow.Builder> windowCustomizer, int initialPage, @Nullable String initialTab,
            WindowSession.Kind sessionKind, boolean offhandFrozen, Consumer<WindowOutsideClick> outsideClickHandler,
            Consumer<WindowCloseReason> sessionEndHandler, MenuSessionBindings bindings, boolean trustedImmutable
    ) {
        this.parent = parent;
        this.contextTag = contextTag;
        this.staticResolvers = trustedImmutable ? staticResolvers : (staticResolvers != null ? staticResolvers.clone() : new TagResolver[0]);
        this.attributes = trustedImmutable ? attributes : copyMap(attributes);
        this.rawVars = trustedImmutable ? rawVars : copyMap(rawVars);
        this.multiLineLore = trustedImmutable ? multiLineLore : copyMap(multiLineLore);
        this.args = args;
        this.argumentTags = argumentTags;
        this.liveVarProvider = liveVarProvider;
        this.signals = trustedImmutable ? signals : (signals != null && !signals.isEmpty() ? List.copyOf(signals) : List.of());
        this.viewerSignals = trustedImmutable ? viewerSignals : (viewerSignals != null && !viewerSignals.isEmpty() ? List.copyOf(viewerSignals) : List.of());
        this.virtualInventories = trustedImmutable ? virtualInventories : copyMap(virtualInventories);
        this.windowCustomizer = windowCustomizer;
        this.initialPage = Math.max(0, initialPage);
        this.initialTab = (initialTab != null && !initialTab.isBlank()) ? initialTab.trim().toLowerCase(Locale.ROOT) : null;
        this.sessionKind = sessionKind != null ? sessionKind : WindowSession.Kind.RETAINED_STACK;
        this.offhandFrozen = offhandFrozen;
        this.outsideClickHandler = outsideClickHandler;
        this.sessionEndHandler = sessionEndHandler;
        this.bindings = bindings;
    }

    private static <V> Map<String, V> copyMap(@Nullable Map<String, V> source) {
        return (source != null && !source.isEmpty()) ? Collections.unmodifiableMap(new LinkedHashMap<>(source)) : Map.of();
    }

    MenuSession forWindow() {
        return new MenuSession(parent, contextTag, staticResolvers, attributes, rawVars, multiLineLore, args, argumentTags,
                liveVarProvider, signals, viewerSignals, virtualInventories, windowCustomizer, initialPage,
                initialTab, sessionKind, offhandFrozen, outsideClickHandler, sessionEndHandler,
                bindings.copyForWindow(), true);
    }

    void invalidateRenderFrame() {
        bindings.invalidateRenderFrame();
        if (parent != null) parent.invalidateRenderFrame();
    }

    Object periodicSnapshot(int slot) { return bindings.periodicSnapshot(slot); }
    void periodicSnapshot(int slot, Object snapshot) { bindings.periodicSnapshot(slot, snapshot); }

    boolean hasLiveRenderInputs() {
        return liveVarProvider != null || !multiLineLore.isEmpty()
                || bindings.hasBoundPagesOrTabs()
                || (parent != null && parent.hasLiveRenderInputs());
    }

    boolean answerDialog() { return bindings.answerDialog(); }
    @Nullable SlotStateController slotState() { return bindings.slotState(); }
    SlotStateController slotState(Window window, @Nullable Plugin plugin) { return bindings.slotState(window, plugin); }

    public static Builder builder() { return new Builder(null); }

    public Builder child() { return new Builder(this); }
    public @Nullable MenuSession parent() { return parent; }
    public @Nullable String contextTag() { return contextTag != null ? contextTag : (parent != null ? parent.contextTag() : null); }
    public TagResolver[] resolvers() { return resolveResolvers(null); }

    public Map<String, Object> attributes() {
        if (parent == null) return attributes;
        Map<String, Object> merged = new LinkedHashMap<>(parent.attributes());
        merged.putAll(attributes);
        return Collections.unmodifiableMap(merged);
    }

    Map<String, Object> exportVariables(@Nullable Player viewer) {
        Map<String, Object> merged = parent == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parent.exportVariables(viewer));
        attributes.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        rawVars.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        if (liveVarProvider != null && viewer != null) {
            MenuSessionRenderSupport.liveVars(this, viewer).rawVars.forEach((k, v) -> { if (v != null) merged.put(k, v); });
        }
        return merged;
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T attribute(String key) {
        if (key == null) return null;
        Object local = attributes.get(key);
        if (local != null) return (T) local;
        String lower = key.toLowerCase(Locale.ROOT);
        if (!lower.equals(key)) {
            local = attributes.get(lower);
            if (local != null) return (T) local;
        }
        return parent != null ? parent.attribute(key) : null;
    }

    public <T> @Nullable T get(ContextKey<T> key) {
        Objects.requireNonNull(key, "key");
        Object raw = attributes.get(key.name());
        if (raw != null) return key.cast(raw);
        return parent != null ? parent.get(key) : null;
    }

    public boolean has(ContextKey<?> key) { return get(key) != null; }

    public <T> T require(ContextKey<T> key) {
        T val = get(key);
        if (val == null) throw new IllegalStateException("Missing required MenuSession ContextKey: " + key);
        return val;
    }

    List<Signal<?>> signals() {
        return parent == null ? signals : MenuSessionRenderSupport.mergeLists(parent.signals(), signals);
    }

    List<KeyedSignal<UUID, ?>> viewerSignals() {
        return parent == null ? viewerSignals : MenuSessionRenderSupport.mergeLists(parent.viewerSignals(), viewerSignals);
    }

    VirtualInventory virtualInventory(@Nullable String id) {
        String key = (id == null || id.isBlank()) ? "default" : id.trim().toLowerCase(Locale.ROOT);
        VirtualInventory found = virtualInventories.get(key);
        if (found != null) return found;
        if (virtualInventories.size() == 1 && "default".equals(key)) return virtualInventories.values().iterator().next();
        return parent != null ? parent.virtualInventory(id) : null;
    }

    Consumer<NormalWindow.Builder> windowCustomizer() { return windowCustomizer; }
    public int initialPage() { return initialPage; }

    public @Nullable String initialTab() {
        if (initialTab != null) return initialTab;
        Object attr = attribute("initialLayout");
        if (attr == null) attr = attribute("initialTab");
        if (attr != null) {
            String s = String.valueOf(attr).trim();
            if (!s.isEmpty()) return s.toLowerCase(Locale.ROOT);
        }
        return parent != null ? parent.initialTab() : null;
    }

    public @Nullable String initialLayout() { return initialTab(); }
    WindowSession.Kind sessionKind() { return sessionKind; }
    public boolean offhandFrozen() { return offhandFrozen; }
    Consumer<WindowOutsideClick> outsideClickHandler() { return outsideClickHandler; }
    Consumer<WindowCloseReason> sessionEndHandler() { return sessionEndHandler; }

    public boolean hasPerOpenBindings() {
        if (!signals.isEmpty() || !viewerSignals.isEmpty() || !virtualInventories.isEmpty() || bindings.hasBoundTabs()) {
            return true;
        }
        return parent != null && parent.hasPerOpenBindings();
    }

    void bindTab(@Nullable String tabId, Tab<?> tab) { bindings.bindTab(tabId, tab); }

    Tab<?> tab(@Nullable String tabId) {
        Tab<?> local = bindings.localTab(tabId);
        return local != null ? local : (parent != null ? parent.tab(tabId) : null);
    }

    void bindPage(@Nullable String sourceId, Page<?> page) { bindings.bindPage(null, sourceId, page); }
    void bindPage(@Nullable String layoutId, @Nullable String sourceId, Page<?> page) { bindings.bindPage(layoutId, sourceId, page); }

    Page<?> page(@Nullable String sourceId) {
        Page<?> local = bindings.localPage(sourceId, tab(null));
        return local != null ? local : (parent != null ? parent.page(sourceId) : null);
    }

    Map<String, Page<?>> boundPages() { return bindings.mergedBoundPages(parent); }

    public String resolveConditionValue(String key, @Nullable Player viewer) {
        return key == null ? "" : resolveNormalizedConditionValue(key.trim().toLowerCase(Locale.ROOT), viewer);
    }

    String resolveNormalizedConditionValue(String key, @Nullable Player viewer) {
        String found = findNormalizedConditionValue(key, viewer);
        return found != null ? found : "";
    }

    @Nullable String findNormalizedConditionValue(String key, @Nullable Player viewer) {
        return MenuSessionRenderSupport.findNormalizedConditionValue(
                this, key, viewer, args, rawVars, attributes, liveVarProvider != null, parent);
    }

    <T> T withRenderScope(Player viewer, Supplier<T> action) {
        return MenuSessionRenderSupport.withRenderScope(this, bindings, viewer, action);
    }

    VarSink computeLiveVars(Player viewer) {
        VarSink sink = new VarSink();
        liveVarProvider.accept(viewer, sink);
        return sink;
    }

    public ResolvedRender resolveRender(@Nullable Player viewer) {
        return MenuSessionRenderSupport.resolveRender(this, viewer);
    }

    public TagResolver[] resolveResolvers(@Nullable Player viewer) {
        return resolveRender(viewer).resolvers();
    }

    void collectRender(@Nullable Player viewer, List<TagResolver> outResolvers,
                       Map<String, List<String>> outLore, boolean inheritArguments) {
        if (parent != null) {
            parent.collectRender(viewer, outResolvers, outLore, inheritArguments && argumentTags == null);
        }
        if (inheritArguments && argumentTags != null) outResolvers.add(argumentTags);
        for (TagResolver r : staticResolvers) {
            if (r != null) outResolvers.add(r);
        }
        if (!multiLineLore.isEmpty()) outLore.putAll(multiLineLore);
        if (liveVarProvider != null && viewer != null) {
            VarSink sink = MenuSessionRenderSupport.liveVars(this, viewer);
            outResolvers.addAll(sink.resolvers);
            if (!sink.loreVars.isEmpty()) outLore.putAll(sink.loreVars);
        }
    }

    public record ResolvedRender(TagResolver[] resolvers, Map<String, List<String>> multiLineLore) {}

    public static final class VarSink {
        final Map<String, String> rawVars = new LinkedHashMap<>();
        final List<TagResolver> resolvers = new ArrayList<>();
        final Map<String, List<String>> loreVars = new LinkedHashMap<>();

        public VarSink var(String key, @Nullable Object value) {
            String str = value != null ? String.valueOf(value) : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) rawVars.put(tag, str);
            resolvers.add(Placeholder.unparsed(tag, str));
            return this;
        }

        public VarSink parsedVar(String key, @Nullable String miniMessage) {
            String str = miniMessage != null ? miniMessage : "";
            String lower = key.trim().toLowerCase(Locale.ROOT);
            String tag = GuiItems.normalizeTagKey(lower);
            rawVars.put(lower, str);
            if (!tag.equals(lower)) rawVars.put(tag, str);
            resolvers.add(Placeholder.parsed(tag, GuiItems.normalizePlaceholders(str)));
            return this;
        }

        public VarSink componentVar(String key, @Nullable Component component) {
            resolvers.add(Placeholder.component(GuiItems.normalizeTagKey(key), component != null ? component : Component.empty()));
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
        private final VarSink vars = new VarSink();
        private final Map<String, Object> attributes = new LinkedHashMap<>();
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

        private Builder(@Nullable MenuSession parent) { this.parent = parent; }

        public Builder contextTag(@Nullable String contextTag) { this.contextTag = contextTag; return this; }

        public <T> Builder attr(ContextKey<T> key, @Nullable T value) {
            Objects.requireNonNull(key, "key");
            if (value != null) this.attributes.put(key.name(), value);
            return this;
        }

        public Builder attr(String key, @Nullable Object value) {
            if (key != null && !key.isBlank() && value != null) this.attributes.put(key, value);
            return this;
        }

        public Builder args(List<String> args) { return args(args, args); }

        Builder args(List<String> args, List<String> formatted) {
            this.args = args.toArray(String[]::new);
            TagResolver.Builder tags = TagResolver.builder().resolver(MISSING_ARGUMENTS);
            for (int i = 0; i < formatted.size(); i++) {
                tags.resolver(Placeholder.parsed(Integer.toString(i), GuiItems.normalizePlaceholders(formatted.get(i))));
            }
            this.argumentTags = tags.build();
            return this;
        }

        public Builder var(String key, @Nullable Object value) { vars.var(key, value); return this; }
        public Builder parsedVar(String key, @Nullable String miniMessage) { vars.parsedVar(key, miniMessage); return this; }
        public Builder componentVar(String key, @Nullable Component component) { vars.componentVar(key, component); return this; }
        public Builder resolver(TagResolver... extra) { vars.resolver(extra); return this; }
        public Builder loreVar(String key, @Nullable List<String> lines) { vars.loreVar(key, lines); return this; }

        public Builder liveVars(BiConsumer<Player, VarSink> provider) {
            this.liveVarProvider = Objects.requireNonNull(provider, "provider");
            return this;
        }

        public Builder signal(@Nullable AetherSignal<?> signal) {
            if (signal != null) this.signals.add(signal.unwrap());
            return this;
        }

        public Builder viewerSignal(@Nullable KeyedAetherSignal<UUID, ?> viewerSignal) {
            if (viewerSignal != null) this.viewerSignals.add(viewerSignal.unwrap());
            return this;
        }

        public Builder virtualInventory(String id, com.aether.gui.inventory.GuiVirtualInventory inventory) {
            Objects.requireNonNull(inventory, "inventory");
            String key = (id == null || id.isBlank()) ? "default" : id.trim().toLowerCase(Locale.ROOT);
            this.virtualInventories.put(key, (VirtualInventory) inventory.rawHandle());
            return this;
        }

        public Builder onWindowOpen(@Nullable Consumer<GuiWindow> handler) {
            if (handler != null) windowCustomizer(w -> w.addOpenHandler(opened -> handler.accept(GuiWindow.wrap(opened))));
            return this;
        }

        public Builder onWindowClose(@Nullable Consumer<GuiWindow> handler) {
            if (handler != null) windowCustomizer(w -> w.addCloseHandler((closed, _) -> handler.accept(GuiWindow.wrap(closed))));
            return this;
        }

        Builder windowCustomizer(Consumer<NormalWindow.Builder> customizer) {
            if (customizer != null) {
                Consumer<NormalWindow.Builder> prev = this.windowCustomizer;
                this.windowCustomizer = prev == null ? customizer : prev.andThen(customizer);
            }
            return this;
        }

        public Builder initialPage(int initialPage) { this.initialPage = Math.max(0, initialPage); return this; }

        public Builder initialTab(@Nullable String initialTab) {
            this.initialTab = (initialTab != null && !initialTab.isBlank()) ? initialTab.trim().toLowerCase(Locale.ROOT) : null;
            return this;
        }

        Builder sessionKind(WindowSession.Kind sessionKind) {
            if (sessionKind != null) this.sessionKind = sessionKind;
            return this;
        }

        public Builder offhandFrozen(boolean offhandFrozen) { this.offhandFrozen = offhandFrozen; return this; }
        Builder outsideClickHandler(Consumer<WindowOutsideClick> handler) { this.outsideClickHandler = handler; return this; }

        public Builder sessionEndHandler(@Nullable Consumer<String> handler) {
            this.sessionEndHandler = handler == null ? null : reason -> handler.accept(reason != null ? reason.name() : "");
            return this;
        }

        Builder tab(String id, Tab<?> tab) {
            Objects.requireNonNull(tab, "tab");
            String key = (id == null || id.isBlank()) ? MenuSessionBindings.DEFAULT_PAGE_KEY : id.trim().toLowerCase(Locale.ROOT);
            this.tabs.put(key, tab);
            return this;
        }

        public MenuSession build() {
            ConcurrentHashMap<String, Tab<?>> tabMap = null;
            if (!tabs.isEmpty()) {
                tabMap = new ConcurrentHashMap<>(Math.max(2, tabs.size()));
                for (var e : tabs.entrySet()) {
                    tabMap.put(e.getKey(), e.getValue());
                    tabMap.putIfAbsent(MenuSessionBindings.DEFAULT_PAGE_KEY, e.getValue());
                }
            }
            return new MenuSession(
                    parent, contextTag, vars.resolvers.toArray(new TagResolver[0]),
                    attributes, vars.rawVars, vars.loreVars, args, argumentTags, liveVarProvider,
                    signals, viewerSignals, virtualInventories, windowCustomizer,
                    initialPage, initialTab, sessionKind, offhandFrozen,
                    outsideClickHandler, sessionEndHandler, new MenuSessionBindings(null, tabMap), false);
        }
    }
}
