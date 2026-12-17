package com.aether.gui.menu;

import com.aether.text.placeholder.PlaceholderEvalScope;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mutable per-window binding and render-frame state owned by a {@link MenuSession}.
 */
final class MenuSessionBindings {

    static final String DEFAULT_PAGE_KEY = "__default__";

    record TickEvalFrame(UUID viewer, int tick, PlaceholderEvalScope scope) {}

    private volatile @Nullable SlotStateController slotState;
    private volatile @Nullable TickEvalFrame tickEvalFrame;
    private @Nullable Map<Integer, Object> periodicSnapshots;
    private boolean dialogAnswered;
    private volatile @Nullable ConcurrentHashMap<String, Page<?>> boundPages;
    private volatile @Nullable ConcurrentHashMap<String, Tab<?>> boundTabs;

    MenuSessionBindings(@Nullable ConcurrentHashMap<String, Page<?>> boundPages,
                        @Nullable ConcurrentHashMap<String, Tab<?>> boundTabs) {
        this.boundPages = boundPages;
        this.boundTabs = boundTabs;
    }

    MenuSessionBindings copyForWindow() {
        ConcurrentHashMap<String, Page<?>> pagesCopy = boundPages != null && !boundPages.isEmpty()
                ? new ConcurrentHashMap<>(boundPages) : null;
        ConcurrentHashMap<String, Tab<?>> tabsCopy = boundTabs != null && !boundTabs.isEmpty()
                ? new ConcurrentHashMap<>(boundTabs) : null;
        return new MenuSessionBindings(pagesCopy, tabsCopy);
    }

    void invalidateRenderFrame() { tickEvalFrame = null; }
    @Nullable TickEvalFrame tickEvalFrame() { return tickEvalFrame; }
    void tickEvalFrame(@Nullable TickEvalFrame frame) { this.tickEvalFrame = frame; }

    @Nullable Object periodicSnapshot(int slot) {
        return periodicSnapshots != null ? periodicSnapshots.get(slot) : null;
    }

    void periodicSnapshot(int slot, Object snapshot) {
        if (periodicSnapshots == null) periodicSnapshots = new HashMap<>(4);
        periodicSnapshots.put(slot, snapshot);
    }

    boolean hasBoundPagesOrTabs() {
        return (boundPages != null && !boundPages.isEmpty())
                || (boundTabs != null && !boundTabs.isEmpty());
    }

    boolean hasBoundTabs() {
        return boundTabs != null && !boundTabs.isEmpty();
    }

    boolean answerDialog() {
        if (dialogAnswered) return false;
        dialogAnswered = true;
        return true;
    }

    @Nullable SlotStateController slotState() { return slotState; }

    SlotStateController slotState(Window window, @Nullable Plugin plugin) {
        SlotStateController controller = slotState;
        if (controller == null) {
            controller = new SlotStateController(window, plugin);
            slotState = controller;
        }
        return controller;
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

    void bindTab(@Nullable String tabId, Tab<?> tab) {
        String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
        var map = tabsMap();
        map.put(key, Objects.requireNonNull(tab, "tab"));
        map.putIfAbsent(DEFAULT_PAGE_KEY, tab);
    }

    @Nullable Tab<?> localTab(@Nullable String tabId) {
        var map = boundTabs;
        if (map == null) return null;
        String key = (tabId == null || tabId.isBlank()) ? DEFAULT_PAGE_KEY : tabId.trim().toLowerCase(Locale.ROOT);
        return map.get(key);
    }

    void bindPage(@Nullable String layoutId, @Nullable String sourceId, Page<?> page) {
        String key = (sourceId == null || sourceId.isBlank())
                ? DEFAULT_PAGE_KEY : sourceId.trim().toLowerCase(Locale.ROOT);
        var map = pagesMap();
        map.put(key, page);
        map.putIfAbsent(DEFAULT_PAGE_KEY, page);
        if (layoutId != null && !layoutId.isBlank()) {
            map.putIfAbsent("__layout__:" + layoutId.trim().toLowerCase(Locale.ROOT), page);
        }
    }

    @Nullable Page<?> localPage(@Nullable String sourceId, @Nullable Tab<?> activeTab) {
        var map = boundPages;
        if (map == null) return null;
        if (sourceId == null || sourceId.isBlank()) {
            if (activeTab != null && activeTab.selected().get() != null) {
                String layoutKey = "__layout__:" + String.valueOf(activeTab.selected().get()).trim().toLowerCase(Locale.ROOT);
                Page<?> layoutPage = map.get(layoutKey);
                if (layoutPage != null) return layoutPage;
            }
            return map.get(DEFAULT_PAGE_KEY);
        }
        return map.get(sourceId.trim().toLowerCase(Locale.ROOT));
    }

    Map<String, Page<?>> mergedBoundPages(@Nullable MenuSession parent) {
        Map<String, Page<?>> local = boundPages != null ? boundPages : Map.of();
        if (parent == null) return local;
        Map<String, Page<?>> inherited = parent.boundPages();
        if (inherited.isEmpty()) return local;
        if (local.isEmpty()) return inherited;
        Map<String, Page<?>> merged = new LinkedHashMap<>(inherited);
        merged.putAll(local);
        return merged;
    }
}
