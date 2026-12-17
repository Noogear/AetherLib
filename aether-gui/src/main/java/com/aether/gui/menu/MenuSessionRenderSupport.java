package com.aether.gui.menu;

import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Condition variable lookup, frame-scoped placeholder evaluation, and {@link MenuSession.ResolvedRender}
 * assembly for {@link MenuSession}.
 */
final class MenuSessionRenderSupport {

    private static final Function<Page<?>, String> PAGE_CUR = p -> String.valueOf(p.page().get() + 1);
    private static final Function<Page<?>, String> PAGE_TOTAL = p -> String.valueOf(Math.max(1, p.count().get()));
    private static final Function<Page<?>, String> PAGE_HAS_PREV = p -> String.valueOf(p.page().get() > 0);
    private static final Function<Page<?>, String> PAGE_HAS_NEXT = p -> String.valueOf(p.page().get() + 1 < Math.max(1, p.count().get()));

    private static final Map<String, Function<Page<?>, String>> PAGE_VAR_RESOLVERS = Map.ofEntries(
            Map.entry("page.current", PAGE_CUR),
            Map.entry("page_current", PAGE_CUR),
            Map.entry("page", PAGE_CUR),
            Map.entry("current", PAGE_CUR),
            Map.entry("page.total", PAGE_TOTAL),
            Map.entry("page_total", PAGE_TOTAL),
            Map.entry("total_pages", PAGE_TOTAL),
            Map.entry("total", PAGE_TOTAL),
            Map.entry("page.has_prev", PAGE_HAS_PREV),
            Map.entry("page_has_prev", PAGE_HAS_PREV),
            Map.entry("page.has_next", PAGE_HAS_NEXT),
            Map.entry("page_has_next", PAGE_HAS_NEXT)
    );

    private static final Set<String> TAB_VAR_KEYS = Set.of("layout", "tab", "tab.active", "tab_active");

    private record FrameRenderKey(MenuSession session, @Nullable UUID viewerId, boolean liveOnly) {}
    private record ResolvedRenderKey(MenuSession session, @Nullable UUID viewerId, int page, int total, @Nullable Object activeTab) {}

    private MenuSessionRenderSupport() {}

    static <T> T withRenderScope(MenuSession session, MenuSessionBindings bindings, Player viewer, Supplier<T> action) {
        if (session == MenuSession.EMPTY) {
            return PlaceholderEvalScope.call(action);
        }
        UUID viewerId = viewer.getUniqueId();
        int tick = viewer.getTicksLived();
        MenuSessionBindings.TickEvalFrame frame = bindings.tickEvalFrame();
        if (frame == null || frame.tick() != tick || !frame.viewer().equals(viewerId)) {
            frame = new MenuSessionBindings.TickEvalFrame(viewerId, tick, new PlaceholderEvalScope());
            bindings.tickEvalFrame(frame);
        }
        return PlaceholderEvalScope.callWith(frame.scope(), action);
    }

    static MenuSession.VarSink liveVars(MenuSession session, Player viewer) {
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        return scope == null ? session.computeLiveVars(viewer) : scope.computeFrameAttr(
                new FrameRenderKey(session, viewer.getUniqueId(), true), () -> session.computeLiveVars(viewer));
    }

    static MenuSession.ResolvedRender resolveRender(MenuSession session, @Nullable Player viewer) {
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        if (scope != null) {
            Page<?> primary = session.page(null);
            int cur = primary != null ? primary.page().get() : -1;
            int total = primary != null ? primary.count().get() : -1;
            Tab<?> primaryTab = session.tab(null);
            Object activeTab = primaryTab != null ? primaryTab.selected().get() : null;
            var key = new ResolvedRenderKey(session, viewer != null ? viewer.getUniqueId() : null, cur, total, activeTab);
            return scope.computeFrameAttr(key, () -> computeResolvedRender(session, viewer));
        }
        return computeResolvedRender(session, viewer);
    }

    private static MenuSession.ResolvedRender computeResolvedRender(MenuSession session, @Nullable Player viewer) {
        List<TagResolver> resolvers = new ArrayList<>(16);
        Map<String, List<String>> loreMap = new LinkedHashMap<>();
        if (viewer != null) resolvers.add(Placeholder.unparsed("player", viewer.getName()));
        session.collectRender(viewer, resolvers, loreMap, true);

        Page<?> primary = session.page(null);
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
        Tab<?> primaryTab = session.tab(null);
        if (primaryTab != null && primaryTab.selected().get() != null) {
            String activeTab = String.valueOf(primaryTab.selected().get());
            resolvers.add(Placeholder.unparsed("layout", activeTab));
            resolvers.add(Placeholder.unparsed("tab", activeTab));
            resolvers.add(Placeholder.unparsed("tab_active", activeTab));
        }
        return new MenuSession.ResolvedRender(
                resolvers.toArray(new TagResolver[0]),
                loreMap.isEmpty() ? Map.of() : loreMap
        );
    }

    static @Nullable String resolvePageVar(MenuSession session, String lowerKey) {
        Function<Page<?>, String> fn = PAGE_VAR_RESOLVERS.get(lowerKey);
        if (fn == null) return null;
        Page<?> p = session.page(null);
        return p == null ? null : fn.apply(p);
    }

    static @Nullable String resolveTabVar(MenuSession session, String lowerKey) {
        if (!TAB_VAR_KEYS.contains(lowerKey)) return null;
        Tab<?> t = session.tab(null);
        if (t == null) return null;
        Object selected = t.selected().get();
        return selected != null ? String.valueOf(selected) : "";
    }

    static @Nullable String findNormalizedConditionValue(
            MenuSession session, String key, @Nullable Player viewer,
            @Nullable String[] args, Map<String, String> rawVars, Map<String, Object> attributes,
            boolean hasLiveProvider, @Nullable MenuSession parent
    ) {
        if ("context".equals(key)) return session.contextTag();
        if (args != null && isArgumentKey(key)) {
            try {
                int index = Integer.parseInt(key);
                return index < args.length ? args[index] : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        String pageVal = resolvePageVar(session, key);
        if (pageVal != null) return pageVal;
        String tabVal = resolveTabVar(session, key);
        if (tabVal != null) return tabVal;
        if (hasLiveProvider && viewer != null) {
            String live = liveVars(session, viewer).rawVars.get(key);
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

    static <E> List<E> mergeLists(List<E> parentList, List<E> localList) {
        if (parentList.isEmpty()) return localList;
        if (localList.isEmpty()) return parentList;
        List<E> all = new ArrayList<>(parentList.size() + localList.size());
        all.addAll(parentList);
        all.addAll(localList);
        return all;
    }

    static boolean isArgumentKey(String key) {
        if (key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
