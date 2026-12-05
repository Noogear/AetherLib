package com.aether.gui.menu;

import com.aether.config.paper.MessageBundle;
import com.aether.config.view.ConfigSection;
import com.aether.economy.AetherEconomySPI;
import com.aether.item.GuiItemSpec;
import com.aether.text.MiniMessageLinter;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Central registry compiling and caching declarative menus, globally shared {@link GuiSharedCache}
 * structures &amp; static items, scoped/global sub-{@link Pane}s, pre-compiled icon action chains,
 * typed {@code call:} actions with {@link ContextKey} contracts, {@link MenuDataSource} providers,
 * {@link MessageBundle} localization, reactive {@link Signal} bindings, and custom conditions.
 */
public final class MenuRegistry {

    private final ConcurrentHashMap<String, CompiledMenu> menus = new ConcurrentHashMap<>();
    private final GuiSharedCache sharedCache = new GuiSharedCache();
    private final ConcurrentHashMap<Character, Pane> sharedSubPanes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Pane> scopedSubPanes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ActionEntry> actionHandlers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiFunction<String, MenuRegistry, MenuAction>> actionPrefixes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MenuDataSource<?>> dataSources = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, BiPredicate<Player, String>> conditionEvaluators = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MenuCondition> compiledConditions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<MenuIconSpec, CompiledIconActions> compiledIconActions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Signal<?>[]> symbolSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KeyedSignal<UUID, ?>[]> viewerSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<MenuExtensionItem>> menuExtensions = new ConcurrentHashMap<>();
    private final Set<String> loggedMissingContextWarnings = ConcurrentHashMap.newKeySet();
    private volatile @Nullable Plugin plugin;
    private volatile @Nullable MessageBundle messages;
    private volatile @Nullable AetherEconomySPI economySpi;
    private volatile Function<Player, Locale> localeResolver = Player::locale;
    private volatile MenuParser.MenuDefaults menuDefaults = MenuParser.MenuDefaults.DEFAULT;
    private volatile @Nullable BiPredicate<Player, String> soundPresetPlayer;

    public MenuRegistry() {
    }

    public MenuRegistry(@Nullable Plugin plugin) {
        this.plugin = plugin;
    }

    public MenuRegistry bindPlugin(@Nullable Plugin plugin) {
        this.plugin = plugin;
        return this;
    }

    public @Nullable Plugin plugin() {
        return plugin;
    }

    public MenuRegistry bindEconomy(@Nullable AetherEconomySPI economySpi) {
        this.economySpi = economySpi;
        return this;
    }

    public @Nullable AetherEconomySPI economySpi() {
        return economySpi;
    }

    public MenuRegistry bindMessages(@Nullable MessageBundle messages) {
        this.messages = messages;
        invalidateLocalizedCaches();
        return this;
    }

    public MenuRegistry bindMessages(@Nullable MessageBundle messages, @Nullable Function<Player, Locale> localeResolver) {
        this.messages = messages;
        this.localeResolver = localeResolver != null ? localeResolver : Player::locale;
        invalidateLocalizedCaches();
        return this;
    }

    public void invalidateLocalizedCaches() {
        for (CompiledMenu menu : menus.values()) {
            menu.clearLocalizedCaches();
        }
    }

    public @Nullable MessageBundle messages() {
        return messages;
    }

    public @Nullable Locale resolveLocale(@Nullable Player viewer) {
        if (viewer != null) {
            try {
                Locale loc = localeResolver.apply(viewer);
                if (loc != null) {
                    return loc;
                }
            } catch (Throwable ignored) {
            }
        }
        MessageBundle bundle = this.messages;
        return bundle != null ? bundle.defaultLocale() : null;
    }

    public MenuRegistry setMenuDefaults(@Nullable MenuParser.MenuDefaults defaults) {
        this.menuDefaults = defaults != null ? defaults : MenuParser.MenuDefaults.DEFAULT;
        return this;
    }

    public MenuParser.MenuDefaults menuDefaults() {
        return menuDefaults;
    }

    public MenuRegistry setSoundPresetPlayer(@Nullable BiPredicate<Player, String> soundPresetPlayer) {
        this.soundPresetPlayer = soundPresetPlayer;
        return this;
    }

    public boolean playSoundPreset(@Nullable Player player, @Nullable String presetKey) {
        BiPredicate<Player, String> handler = this.soundPresetPlayer;
        if (handler == null || player == null || presetKey == null || presetKey.isBlank()) {
            return false;
        }
        return handler.test(player, presetKey.trim());
    }

    public MenuRegistry registerActionPrefix(
            String prefix,
            BiFunction<String, MenuRegistry, MenuAction> compiler
    ) {
        Objects.requireNonNull(prefix, "prefix");
        Objects.requireNonNull(compiler, "compiler");
        actionPrefixes.put(prefix.trim().toLowerCase(Locale.ROOT), compiler);
        compiledIconActions.clear();
        return this;
    }

    public @Nullable BiFunction<String, MenuRegistry, MenuAction> findActionPrefix(@Nullable String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        return actionPrefixes.get(prefix.trim().toLowerCase(Locale.ROOT));
    }

    public boolean hasActionPrefix(@Nullable String prefix) {
        return findActionPrefix(prefix) != null;
    }

    public GuiSharedCache sharedCache() {
        return sharedCache;
    }

    public MenuRegistry install(MenuModule... modules) {
        if (modules != null) {
            for (MenuModule module : modules) {
                if (module != null) {
                    module.register(this);
                }
            }
        }
        return this;
    }

    public MenuRegistry installAll(Collection<? extends MenuModule> modules) {
        if (modules != null) {
            for (MenuModule module : modules) {
                if (module != null) {
                    module.register(this);
                }
            }
        }
        return this;
    }

    /**
     * Registers no-op stub data sources and actions for headless static YAML validation tests.
     */
    public MenuRegistry registerValidationStubs(
            @Nullable Collection<String> dataSourceIds,
            @Nullable Collection<String> actionIds
    ) {
        if (dataSourceIds != null) {
            for (String src : dataSourceIds) {
                if (src != null && !src.isBlank()) {
                    registerDataSource(src, MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null));
                }
            }
        }
        if (actionIds != null) {
            for (String action : actionIds) {
                if (action != null && !action.isBlank()) {
                    registerAction(action, ctx -> ActionResult.OK);
                }
            }
        }
        return this;
    }

    public MenuRegistry registerAction(String id, BiConsumer<ItemClick, MenuSession> handler) {
        Objects.requireNonNull(handler, "handler");
        String norm = id.trim().toLowerCase(Locale.ROOT);
        actionHandlers.put(norm, new ActionEntry(ctx -> {
            if (ctx.click() != null) {
                handler.accept(ctx.click(), ctx.session());
            }
            return ActionResult.OK;
        }, List.of()));
        compiledIconActions.clear();
        return this;
    }

    public MenuRegistry registerAction(String id, Consumer<ActionContext> handler, ContextKey<?>... requiredKeys) {
        Objects.requireNonNull(handler, "handler");
        return registerAction(id, ctx -> {
            handler.accept(ctx);
            return ActionResult.OK;
        }, requiredKeys);
    }

    public MenuRegistry registerAction(String id, Function<ActionContext, ActionResult> handler, ContextKey<?>... requiredKeys) {
        Objects.requireNonNull(handler, "handler");
        String norm = id.trim().toLowerCase(Locale.ROOT);
        List<ContextKey<?>> req = (requiredKeys != null && requiredKeys.length > 0)
                ? List.of(requiredKeys)
                : List.of();
        actionHandlers.put(norm, new ActionEntry(handler, req));
        compiledIconActions.clear();
        return this;
    }

    public boolean hasAction(String id) {
        return id != null && actionHandlers.containsKey(id.trim().toLowerCase(Locale.ROOT));
    }

    public AutoCloseable registerActionHandle(String id, Function<ActionContext, ActionResult> handler, ContextKey<?>... requiredKeys) {
        String norm = id.trim().toLowerCase(Locale.ROOT);
        registerAction(norm, handler, requiredKeys);
        return () -> unregisterAction(norm);
    }

    public boolean unregisterAction(@Nullable String id) {
        if (id == null || id.isBlank()) return false;
        boolean removed = actionHandlers.remove(id.trim().toLowerCase(Locale.ROOT)) != null;
        if (removed) {
            compiledIconActions.clear();
        }
        return removed;
    }

    public <T> MenuRegistry registerDataSource(String id, MenuDataSource<T> source) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(source, "source");
        dataSources.put(id.trim().toLowerCase(Locale.ROOT), source);
        return this;
    }

    public <T> AutoCloseable registerDataSourceHandle(String id, MenuDataSource<T> source) {
        String norm = id.trim().toLowerCase(Locale.ROOT);
        registerDataSource(norm, source);
        return () -> dataSources.remove(norm, source);
    }

    public boolean unregisterDataSource(@Nullable String id) {
        if (id == null || id.isBlank()) return false;
        return dataSources.remove(id.trim().toLowerCase(Locale.ROOT)) != null;
    }

    public @Nullable MenuDataSource<?> dataSource(@Nullable String id) {
        if (id == null || id.isBlank()) return null;
        return dataSources.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public boolean hasDataSource(@Nullable String id) {
        if (id == null || id.isBlank()) return false;
        String norm = id.trim().toLowerCase(Locale.ROOT);
        return "extensions".equals(norm) || norm.startsWith("ext:") || dataSource(norm) != null;
    }

    public MenuRegistry registerCondition(String name, BiPredicate<Player, String> evaluator) {
        conditionEvaluators.put(name.trim().toLowerCase(Locale.ROOT), Objects.requireNonNull(evaluator, "evaluator"));
        compiledConditions.clear();
        return this;
    }

    public AutoCloseable registerConditionHandle(String name, BiPredicate<Player, String> evaluator) {
        String norm = name.trim().toLowerCase(Locale.ROOT);
        registerCondition(norm, evaluator);
        return () -> {
            if (conditionEvaluators.remove(norm, evaluator)) {
                compiledConditions.clear();
            }
        };
    }

    public boolean unregisterCondition(@Nullable String name) {
        if (name == null || name.isBlank()) return false;
        boolean removed = conditionEvaluators.remove(name.trim().toLowerCase(Locale.ROOT)) != null;
        if (removed) {
            compiledConditions.clear();
        }
        return removed;
    }

    /**
     * Registers a dynamic menu extension button into {@code targetMenuId} (e.g. {@code "main"}).
     * Returns an {@link AutoCloseable} handle for clean addon teardown.
     */
    public AutoCloseable registerMenuExtension(String targetMenuId, MenuExtensionItem item) {
        Objects.requireNonNull(targetMenuId, "targetMenuId");
        Objects.requireNonNull(item, "item");
        String normMenu = targetMenuId.trim().toLowerCase(Locale.ROOT);
        menuExtensions.compute(normMenu, (k, existing) -> {
            List<MenuExtensionItem> next = existing != null ? new ArrayList<>(existing) : new ArrayList<>(2);
            next.removeIf(e -> e.id().equals(item.id()));
            next.add(item);
            next.sort(java.util.Comparator
                    .comparingInt(MenuExtensionItem::priority).reversed()
                    .thenComparing(MenuExtensionItem::id));
            return List.copyOf(next);
        });
        return () -> menuExtensions.computeIfPresent(normMenu, (k, existing) -> {
            List<MenuExtensionItem> next = new ArrayList<>(existing.size());
            for (MenuExtensionItem e : existing) {
                if (e != item) {
                    next.add(e);
                }
            }
            return next.isEmpty() ? null : List.copyOf(next);
        });
    }

    public int unregisterMenuExtensions(@Nullable String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return 0;
        }
        int total = 0;
        for (String menuId : List.copyOf(menuExtensions.keySet())) {
            int[] removed = {0};
            menuExtensions.computeIfPresent(menuId, (k, existing) -> {
                List<MenuExtensionItem> next = new ArrayList<>(existing.size());
                for (MenuExtensionItem e : existing) {
                    if (ownerId.equals(e.ownerId())) {
                        removed[0]++;
                    } else {
                        next.add(e);
                    }
                }
                return next.isEmpty() ? null : List.copyOf(next);
            });
            total += removed[0];
        }
        return total;
    }

    public List<MenuExtensionItem> menuExtensions(@Nullable String targetMenuId) {
        if (targetMenuId == null || targetMenuId.isBlank()) {
            return List.of();
        }
        return menuExtensions.getOrDefault(targetMenuId.trim().toLowerCase(Locale.ROOT), List.of());
    }

    public java.util.Optional<MenuExtensionItem> findMenuExtension(@Nullable String targetMenuId, @Nullable String extensionId) {
        if (targetMenuId == null || targetMenuId.isBlank() || extensionId == null || extensionId.isBlank()) {
            return java.util.Optional.empty();
        }
        String normExt = extensionId.trim().toLowerCase(Locale.ROOT);
        for (MenuExtensionItem item : menuExtensions(targetMenuId)) {
            if (item.id().equals(normExt)) {
                return java.util.Optional.of(item);
            }
        }
        return java.util.Optional.empty();
    }

    public boolean unregisterMenu(@Nullable String menuId) {
        if (menuId == null || menuId.isBlank()) {
            return false;
        }
        return menus.remove(menuId.trim().toLowerCase(Locale.ROOT)) != null;
    }

    public boolean evaluateCondition(@Nullable String expression, @Nullable Player player, MenuSession session) {
        if (expression == null || expression.isBlank()) {
            return true;
        }
        MenuCondition compiled = compiledConditions.computeIfAbsent(
                expression.trim(),
                expr -> MenuCondition.compile(expr, conditionEvaluators())
        );
        return compiled.test(player, session != null ? session : MenuSession.EMPTY);
    }

    public MenuRegistry registerSharedSubPane(char symbol, Pane sharedPane) {
        sharedSubPanes.put(symbol, Objects.requireNonNull(sharedPane, "sharedPane"));
        return this;
    }

    public MenuRegistry registerSharedSubPane(String menuId, char symbol, Pane sharedPane) {
        scopedSubPanes.put(signalKey(menuId, symbol), Objects.requireNonNull(sharedPane, "sharedPane"));
        return this;
    }

    public MenuRegistry bindSignals(String menuId, char symbol, Signal<?>... signals) {
        symbolSignals.put(signalKey(menuId, symbol), signals != null ? signals : new Signal<?>[0]);
        return this;
    }

    @SafeVarargs
    public final MenuRegistry bindViewerSignals(String menuId, char symbol, KeyedSignal<UUID, ?>... signals) {
        @SuppressWarnings("unchecked")
        KeyedSignal<UUID, ?>[] safeSignals = signals != null ? signals : (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[0];
        viewerSignals.put(signalKey(menuId, symbol), safeSignals);
        return this;
    }

    public CompiledMenu loadAndCompile(String id, ConfigSection section) {
        return compile(MenuParser.parse(id, section, menuDefaults));
    }

    public CompiledMenu compile(MenuSpec spec) {
        CompiledMenu compiled = new CompiledMenu(spec, this);
        menus.put(spec.id().toLowerCase(Locale.ROOT), compiled);
        return compiled;
    }

    public @Nullable CompiledMenu menu(String id) {
        if (id == null) return null;
        return menus.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public @Nullable MenuSpec menuSpec(String id) {
        CompiledMenu compiled = menu(id);
        return compiled != null ? compiled.spec() : null;
    }

    public Map<String, CompiledMenu> menusSnapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(menus));
    }

    public boolean open(String menuId, Player player) {
        return open(menuId, player, MenuSession.EMPTY);
    }

    public boolean open(String menuId, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) {
            return false;
        }
        menu.open(player, session);
        return true;
    }

    public boolean openOrNavigate(String menuId, @Nullable Window parent, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) {
            return false;
        }
        menu.openOrNavigate(parent, player, session);
        return true;
    }

    public void clearMenus() {
        menus.clear();
        sharedCache.clear();
        compiledIconActions.clear();
        compiledConditions.clear();
        loggedMissingContextWarnings.clear();
    }

    void restoreMenu(String menuId, CompiledMenu compiled) {
        menus.put(menuId.toLowerCase(Locale.ROOT), compiled);
    }

    /**
     * Performs static validation across all loaded menus, returning human-readable warnings for
     * unknown {@code call:} actions, unknown {@code source:} data sources, missing {@code empty-icon}
     * references, or unknown {@code open:} menu targets.
     */
    public List<String> validateMenus() {
        List<String> warnings = new ArrayList<>();
        for (CompiledMenu compiled : menus.values()) {
            validateMenuSpec(compiled.spec(), menus.keySet(), warnings);
        }
        return List.copyOf(warnings);
    }

    /**
     * Headless-safe static validation of a single parsed {@link MenuSpec} against registered
     * actions, data sources, and known menu IDs (usable in unit tests without a running server).
     */
    public List<String> validateMenuSpec(MenuSpec spec, Set<String> knownMenuIds) {
        List<String> warnings = new ArrayList<>();
        validateMenuSpec(spec, knownMenuIds != null ? knownMenuIds : menus.keySet(), warnings);
        return List.copyOf(warnings);
    }

    private void validateMenuSpec(MenuSpec spec, Set<String> knownMenuIds, List<String> warnings) {
        if (!spec.hasValidLayout()) warnings.add(spec.layoutError());
        for (String t : spec.titles()) {
            validateLangTokens(spec.id(), "title", t, warnings);
            lintMiniMessage(spec.id(), "title", t, warnings);
        }
        validateActionLines(spec.id(), "events.open", spec.openActions(), knownMenuIds, warnings);
        validateActionLines(spec.id(), "events.close", spec.closeActions(), knownMenuIds, warnings);
        for (MenuIconSpec icon : spec.icons().values()) {
            if (icon.hasActions() && (!spec.hasSymbol(icon.symbol()) || icon.isVirtualInventory()
                    || icon.isPinnedExtension() || icon.isExtensionSource() || sharedSubPane(spec.id(), icon.symbol()) != null)) {
                warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' cannot dispatch actions");
            }
            validateIconSpec(spec, icon, knownMenuIds, warnings);
        }
    }

    private void validateIconSpec(MenuSpec spec, MenuIconSpec icon, Set<String> knownMenuIds, List<String> warnings) {
        if (icon.display() != null) {
            validateLangTokens(spec.id(), "icons." + icon.symbol() + ".display.name", icon.display().name(), warnings);
            lintMiniMessage(spec.id(), "icons." + icon.symbol() + ".display.name", icon.display().name(), warnings);
            for (String line : icon.display().lore()) {
                validateLangTokens(spec.id(), "icons." + icon.symbol() + ".display.lore", line, warnings);
                lintMiniMessage(spec.id(), "icons." + icon.symbol() + ".display.lore", line, warnings);
            }
        }
        if (icon.source() != null && !hasDataSource(icon.source())) {
            warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' references unregistered source '" + icon.source() + "'");
        }
        if (icon.emptyIcon() != null && spec.icon(icon.emptyIcon()) == null) {
            warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' references undefined empty-icon '" + icon.emptyIcon() + "'");
        }
        for (Map.Entry<String, List<String>> e : icon.actions().entrySet()) {
            if (!"all".equals(e.getKey()) && MenuAction.mapClickTypes(e.getKey()).isEmpty()) {
                warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' has unknown click type '" + e.getKey() + "'");
            }
            validateActionLines(spec.id(), "icons." + icon.symbol() + "." + e.getKey(), e.getValue(), knownMenuIds, warnings);
        }
        for (MenuIconSpec sub : icon.subIcons()) {
            validateIconSpec(spec, sub, knownMenuIds, warnings);
        }
    }

    private static void lintMiniMessage(String menuId, String location, @Nullable String text, List<String> warnings) {
        if (text == null || text.isEmpty() || text.indexOf('<') < 0) {
            return;
        }
        // Strip <lang:...> tokens before linting since they expand at render time
        String stripped = text.replaceAll("(?i)<lang:[^>]+>", "placeholder");
        List<MiniMessageLinter.LintIssue> issues = MiniMessageLinter.lint(stripped);
        for (MiniMessageLinter.LintIssue issue : issues) {
            warnings.add("Menu '" + menuId + "' (" + location + ") invalid MiniMessage markup: " + issue.message());
        }
    }

    private void validateLangTokens(String menuId, String location, @Nullable String text, List<String> warnings) {
        MessageBundle bundle = this.messages;
        if (bundle == null || text == null || !MenuLocalization.containsLangToken(text)) {
            return;
        }
        int len = text.length();
        int i = 0;
        while (i < len) {
            char open = text.charAt(i);
            if ((open == '<' || open == '{') && i + 6 < len && text.regionMatches(true, i + 1, "lang:", 0, 5)) {
                char close = open == '<' ? '>' : '}';
                int keyStart = i + 6;
                int keyEnd = text.indexOf(close, keyStart);
                if (keyEnd > keyStart) {
                    String key = text.substring(keyStart, keyEnd).trim();
                    if (!key.isEmpty() && !key.contains("{") && !key.contains("<")) {
                        List<Locale> missing = bundle.missingLocales(key);
                        if (!missing.isEmpty()) {
                            warnings.add("Menu '" + menuId + "' (" + location + ") references missing lang key '"
                                    + key + "' in " + missing);
                        }
                    }
                    i = keyEnd + 1;
                    continue;
                }
            }
            i++;
        }
    }

    private void validateActionLines(String menuId, String location, List<String> lines, Set<String> knownMenuIds, List<String> warnings) {
        for (String raw : lines) {
            if (raw == null || raw.isBlank()) continue;
            String trimmed = raw.trim();
            if (trimmed.regionMatches(true, 0, "[IF ", 0, 4)) {
                int close = trimmed.indexOf(']');
                if (close > 4 && close + 1 < trimmed.length()) {
                    trimmed = trimmed.substring(close + 1).trim();
                }
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if ("close".equals(lower) || "back".equals(lower) || "refresh".equals(lower)) continue;
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                if (!hasAction(lower)) {
                    warnings.add("Menu '" + menuId + "' (" + location + ") calls unregistered action '" + trimmed + "'");
                }
                continue;
            }
            String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String payload = trimmed.substring(colon + 1).trim();
            switch (prefix) {
                case "call" -> {
                    List<String> tokens = MenuAction.splitTokens(payload);
                    if (!tokens.isEmpty()) {
                        String actionId = tokens.getFirst().toLowerCase(Locale.ROOT);
                        if (!hasAction(actionId)) {
                            warnings.add("Menu '" + menuId + "' (" + location + ") calls unregistered action '" + actionId + "'");
                        }
                    }
                }
                case "open" -> {
                    String target = payload.toLowerCase(Locale.ROOT);
                    if (!hasAction("open:" + target) && !knownMenuIds.contains(target)) {
                        warnings.add("Menu '" + menuId + "' (" + location + ") opens unknown menu '" + target + "'");
                    }
                }
                case "sound", "tell", "actionbar", "title", "page", "tab", "scroll", "cost", "delay", "command", "console" -> {}
                default -> {
                    if (!hasActionPrefix(prefix) && !hasAction(lower)) {
                        warnings.add("Menu '" + menuId + "' (" + location + ") calls unregistered action '" + trimmed + "'");
                    }
                }
            }
        }
    }

    CompiledIconActions compiledActionsFor(MenuIconSpec icon) {
        return compiledIconActions.computeIfAbsent(icon, i -> CompiledIconActions.compile(i, this));
    }

    @Nullable ActionEntry findActionEntryNormalized(String normalizedId) {
        return actionHandlers.get(normalizedId);
    }

    ActionResult invokeActionNormalized(
            String normalizedId,
            List<String> args,
            @Nullable ItemClick click,
            @Nullable Player player,
            MenuSession session
    ) {
        ActionEntry entry = actionHandlers.get(normalizedId);
        if (entry == null) {
            return ActionResult.SKIPPED;
        }
        MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
        for (ContextKey<?> required : entry.requiredKeys()) {
            if (!safeSession.has(required)) {
                String warnKey = normalizedId + "|" + required.name() + "|" + safeSession.contextTag();
                if (loggedMissingContextWarnings.add(warnKey) && plugin != null) {
                    plugin.getComponentLogger().warn(
                            "Skipped menu action '{}' (context='{}'): missing required ContextKey '{}'",
                            normalizedId, safeSession.contextTag(), required.name()
                    );
                }
                return ActionResult.SKIPPED;
            }
        }
        Player actor = player != null ? player : (click != null ? click.player() : null);
        if (actor == null) {
            return ActionResult.SKIPPED;
        }
        ActionResult res = entry.handler().apply(new ActionContext(click, actor, safeSession, this, args));
        return res != null ? res : ActionResult.OK;
    }

    Item sharedStaticItem(@Nullable GuiItemSpec spec) {
        if (spec == null) {
            return Item.EMPTY;
        }
        Item cached = sharedCache.staticItem(spec, Material.GRAY_STAINED_GLASS_PANE);
        return cached != null ? cached : Item.EMPTY;
    }

    @Nullable Pane sharedSubPane(String menuId, char symbol) {
        Pane scoped = scopedSubPanes.get(signalKey(menuId, symbol));
        return scoped != null ? scoped : sharedSubPanes.get(symbol);
    }

    @Nullable Pane sharedSubPane(char symbol) {
        return sharedSubPanes.get(symbol);
    }

    Map<Character, Pane> sharedSubPanes() {
        return Collections.unmodifiableMap(sharedSubPanes);
    }

    Map<String, BiPredicate<Player, String>> conditionEvaluators() {
        return Collections.unmodifiableMap(conditionEvaluators);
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

    record ActionEntry(
            Function<ActionContext, ActionResult> handler,
            List<ContextKey<?>> requiredKeys
    ) {
    }

    record CompiledIconActions(
            List<MenuAction> allActions,
            EnumMap<ClickType, List<MenuAction>> byClickType
    ) {
        static CompiledIconActions compile(MenuIconSpec icon, MenuRegistry registry) {
            List<MenuAction> all = compileList(icon.actions().get("all"), registry);
            EnumMap<ClickType, List<MenuAction>> byClick = new EnumMap<>(ClickType.class);
            for (Map.Entry<String, List<String>> entry : icon.actions().entrySet()) {
                if ("all".equalsIgnoreCase(entry.getKey())) continue;
                List<MenuAction> compiled = compileList(entry.getValue(), registry);
                if (compiled.isEmpty()) continue;
                for (ClickType ct : MenuAction.mapClickTypes(entry.getKey())) {
                    byClick.merge(ct, compiled, (a, b) -> {
                        List<MenuAction> merged = new ArrayList<>(a.size() + b.size());
                        merged.addAll(a);
                        merged.addAll(b);
                        return List.copyOf(merged);
                    });
                }
            }
            return new CompiledIconActions(all, byClick);
        }

        private static List<MenuAction> compileList(@Nullable List<String> lines, MenuRegistry registry) {
            if (lines == null || lines.isEmpty()) return List.of();
            List<MenuAction> out = new ArrayList<>(lines.size());
            for (String line : lines) {
                MenuAction action = MenuAction.compile(line, registry);
                if (action != MenuAction.NOOP) {
                    out.add(action);
                }
            }
            return List.copyOf(out);
        }
    }
}
