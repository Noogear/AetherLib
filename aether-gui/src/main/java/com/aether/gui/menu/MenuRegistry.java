package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.action.ReactionSpec;
import com.aether.config.paper.MessageBundle;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogPresenter;
import com.aether.gui.dialog.PromptThemeSpec;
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
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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
import java.util.function.UnaryOperator;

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
    private final ConcurrentHashMap<String, MenuDataSource<?>> dataSources = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Object, MenuCondition> compiledConditions = new ConcurrentHashMap<>();
    private volatile ActionRegistry actionRegistry;
    private final ConcurrentHashMap<Locale, UnaryOperator<String>> langPre = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Signal<?>[]> symbolSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, KeyedSignal<UUID, ?>[]> viewerSignals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<MenuExtensionItem>> menuExtensions = new ConcurrentHashMap<>();
    private final Set<String> loggedMissingContextWarnings = ConcurrentHashMap.newKeySet();
    private volatile @Nullable Plugin plugin;
    private volatile @Nullable MessageBundle messages;
    private volatile Function<Player, Locale> localeResolver = Player::locale;
    private volatile MenuParser.MenuDefaults menuDefaults = MenuParser.MenuDefaults.DEFAULT;
    private volatile @Nullable BiPredicate<Player, String> soundPresetPlayer;
    private volatile PromptThemeSpec promptTheme = PromptThemeSpec.DEFAULT;
    private volatile @Nullable DialogPresenter dialogAdapter;

    public MenuRegistry() {
        this((Plugin) null);
    }

    public MenuRegistry(@Nullable Plugin plugin) {
        this(plugin, ActionRegistry.sharedOrLocal(plugin));
    }

    public MenuRegistry(@Nullable Plugin plugin, ActionRegistry actionRegistry) {
        this.plugin = plugin;
        this.actionRegistry = Objects.requireNonNull(actionRegistry, "actionRegistry");
        GuiActionTypes.registerAll(this.actionRegistry);
    }

    public MenuRegistry bindPlugin(@Nullable Plugin plugin) {
        this.plugin = plugin;
        if (plugin != null) {
            this.actionRegistry = ActionRegistry.sharedOrLocal(plugin);
            GuiActionTypes.registerAll(this.actionRegistry);
            compiledConditions.clear();
        }
        return this;
    }

    public ActionRegistry actionRegistry() {
        return actionRegistry;
    }

    public @Nullable Plugin plugin() {
        return plugin;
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

    public MenuRegistry setPromptTheme(@Nullable PromptThemeSpec promptTheme) {
        this.promptTheme = promptTheme != null ? promptTheme : PromptThemeSpec.DEFAULT;
        return this;
    }

    public PromptThemeSpec promptTheme() {
        return promptTheme;
    }

    MenuRegistry bindDialogPresenter(@Nullable DialogPresenter adapter) {
        this.dialogAdapter = adapter;
        return this;
    }

    @Nullable DialogPresenter dialogAdapter() {
        return dialogAdapter;
    }

    UnaryOperator<String> langPre(@Nullable Locale locale) {
        Locale key = locale != null ? locale : Locale.ROOT;
        return langPre.computeIfAbsent(key, loc -> text ->
                MenuLocalization.expand(text, loc == Locale.ROOT ? null : loc, messages));
    }

    public boolean playSoundPreset(@Nullable Player player, @Nullable String presetKey) {
        BiPredicate<Player, String> handler = this.soundPresetPlayer;
        if (handler == null || player == null || presetKey == null || presetKey.isBlank()) {
            return false;
        }
        return handler.test(player, presetKey.trim());
    }

    public AutoCloseable registerActionType(ActionType type) {
        return actionRegistry.register(type);
    }

    public AutoCloseable registerCondition(ConditionType type) {
        AutoCloseable handle = actionRegistry.register(type);
        compiledConditions.clear();
        return () -> {
            handle.close();
            compiledConditions.clear();
        };
    }

    public void invalidateConditionCache() {
        compiledConditions.clear();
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
                    registerAction(action, ctx -> ActionResult.CONTINUE);
                }
            }
        }
        return this;
    }

    public MenuRegistry registerAction(String id, Consumer<ActionContext> handler, ContextKey<?>... requiredKeys) {
        Objects.requireNonNull(handler, "handler");
        return registerAction(id, ctx -> {
            handler.accept(ctx);
            return ActionResult.CONTINUE;
        }, requiredKeys);
    }

    public MenuRegistry registerAction(String id, Function<ActionContext, ActionResult> handler, ContextKey<?>... requiredKeys) {
        Objects.requireNonNull(handler, "handler");
        String norm = id.trim().toLowerCase(Locale.ROOT);
        List<ContextKey<?>> req = (requiredKeys != null && requiredKeys.length > 0)
                ? List.of(requiredKeys)
                : List.of();
        actionHandlers.put(norm, new ActionEntry(handler, req));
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
        return actionHandlers.remove(id.trim().toLowerCase(Locale.ROOT)) != null;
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

    <T> T withPlaceholders(java.util.function.Supplier<T> render) {
        var bundle = messages;
        var backend = bundle == null ? com.aether.text.AetherText.externalPlaceholderBackend(plugin)
                : bundle.externalPlaceholderBackend();
        return com.aether.text.AetherText.withPlaceholderBackend(backend, render);
    }

    public boolean evaluateCondition(@Nullable Object expression, @Nullable Player player, MenuSession session) {
        if (expression == null || expression instanceof String text && text.isBlank()) {
            return true;
        }
        MenuCondition compiled = compiledConditions.computeIfAbsent(
                expression,
                expr -> MenuCondition.compile(expr, actionRegistry)
        );
        return withPlaceholders(() -> compiled.test(player, session != null ? session : MenuSession.EMPTY));
    }

    public MenuRegistry bindSignals(String menuId, char symbol, AetherSignal<?>... signals) {
        Signal<?>[] unwrapped = new Signal<?>[signals != null ? signals.length : 0];
        if (signals != null) {
            for (int i = 0; i < signals.length; i++) {
                unwrapped[i] = signals[i].unwrap();
            }
        }
        symbolSignals.put(signalKey(menuId, symbol), unwrapped);
        return this;
    }

    @SafeVarargs
    public final MenuRegistry bindViewerSignals(String menuId, char symbol, KeyedAetherSignal<UUID, ?>... signals) {
        @SuppressWarnings("unchecked")
        KeyedSignal<UUID, ?>[] unwrapped = (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[signals != null ? signals.length : 0];
        if (signals != null) {
            for (int i = 0; i < signals.length; i++) {
                unwrapped[i] = signals[i].unwrap();
            }
        }
        viewerSignals.put(signalKey(menuId, symbol), unwrapped);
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

    public boolean openDialogConfirmation(@Nullable GuiWindow parent, Player player, MenuSession session) {
        return openDialogConfirmationRaw(GuiWindow.unwrap(parent), null, player, session);
    }

    boolean openDialogConfirmationRaw(Window parent, ItemClick click, Player player, MenuSession session) {
        if (plugin == null || org.bukkit.Bukkit.getServer() == null) return false;
        Runnable back = parent == null ? session.get(MenuSession.BACK_HANDLER) : () -> {
            if (player.isOnline()) parent.open();
        };
        String action = session.resolveConditionValue("0", player);
        List<String> actionTokens = action == null ? List.of() : GuiReactionCompiler.splitTokens(action);
        String actionId = actionTokens.isEmpty() ? "" : actionTokens.getFirst().toLowerCase(Locale.ROOT);
        List<String> actionArgs = actionTokens.size() > 1 ? List.copyOf(actionTokens.subList(1, actionTokens.size())) : List.of();
        var variables = new java.util.HashMap<String, Object>(session.exportVariables(player));
        variables.put("0", action == null ? "" : action);
        variables.put("1", com.aether.item.GuiItems.mmWithPlaceholders(player, player, "{1}", session.resolveResolvers(player)));
        variables.put("2", com.aether.item.GuiItems.mmWithPlaceholders(player, player, "{2}", session.resolveResolvers(player)));
        variables.put("3", session.resolveConditionValue("3", player));
        variables.put("confirm", (Runnable) () -> {
            if (!actionId.isEmpty()) invokeActionNormalized(actionId, actionArgs, click, player, session);
        });
        return com.aether.dialog.ScreenOpener.Registry.forPlugin(plugin).open(plugin, player, "dialog", "confirm", variables, back);
    }

    public @Nullable MenuSpec menuSpec(String id) {
        CompiledMenu compiled = menu(id);
        return compiled != null ? compiled.spec() : null;
    }

    public Map<String, CompiledMenu> menusSnapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(menus));
    }

    public Set<String> menuIds() {
        return Set.copyOf(menus.keySet());
    }

    public Set<String> actionHandlerIds() {
        return Set.copyOf(actionHandlers.keySet());
    }

    public Set<String> dataSourceIds() {
        return Set.copyOf(dataSources.keySet());
    }

    public CompiledMenu compileDraftYaml(String id, String yamlContent) {
        String safeId = (id == null || id.isBlank()) ? "studio_preview" : id.trim();
        String source = "preview:" + safeId;
        var diagnostics = new com.aether.config.diagnostic.ConfigDiagnostics();
        var node = com.aether.config.yaml.YamlFormat.create().parse(source, new java.io.StringReader(yamlContent == null ? "" : yamlContent), diagnostics);
        if (diagnostics.hasErrors()) {
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        var section = ConfigSection.ofNode(source, "", node, diagnostics, com.aether.config.codec.CodecRegistry.defaults());
        MenuSpec spec = MenuParser.parse(safeId, section, menuDefaults);
        if (diagnostics.hasErrors()) {
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        return new CompiledMenu(spec, this);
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

    public boolean openOrNavigate(String menuId, @Nullable GuiWindow parent, Player player, MenuSession session) {
        return openOrNavigateRaw(menuId, GuiWindow.unwrap(parent), player, session);
    }

    boolean openOrNavigateRaw(String menuId, Window parent, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) {
            return false;
        }
        menu.openOrNavigateRaw(parent, player, session);
        return true;
    }

    public void clearMenus() {
        menus.clear();
        sharedCache.clear();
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
        if (spec.renderType() == MenuSpec.RenderType.DIALOG) {
            MenuSpec.DialogSpec dialog = spec.dialog();
            if (dialog == null || !spec.icons().containsKey(dialog.yesIcon()) || !spec.icons().containsKey(dialog.noIcon())) {
                warnings.add("Menu '" + spec.id() + "' is missing dialog button icons");
            } else {
                validateLangTokens(spec.id(), "dialog.body", dialog.body(), warnings);
                lintMiniMessage(spec.id(), "dialog.body", dialog.body(), warnings);
            }
        }
        validateActionLines(spec.id(), "events.open", spec.openActions(), knownMenuIds, warnings);
        validateActionLines(spec.id(), "events.close", spec.closeActions(), knownMenuIds, warnings);
        MenuSpec.DialogSpec dialog = spec.renderType() == MenuSpec.RenderType.DIALOG ? spec.dialog() : null;
        for (MenuIconSpec icon : spec.icons().values()) {
            boolean isDialogButton = dialog != null
                    && (icon.symbol() == dialog.yesIcon() || icon.symbol() == dialog.noIcon());
            if (icon.hasActions() && !isDialogButton && (!spec.hasSymbol(icon.symbol()) || icon.isVirtualInventory()
                    || icon.isPinnedExtension() || icon.isExtensionSource() || sharedSubPane(spec.id(), icon.symbol()) != null)) {
                warnings.add("Menu '" + spec.id() + "' icon '" + icon.symbol() + "' cannot dispatch actions");
            }
            validateIconSpec(spec.id(), "icons." + icon.symbol(), icon, spec.icons(), knownMenuIds, warnings);
        }
    }

    private void validateIconSpec(
            String menuId,
            String pathPrefix,
            MenuIconSpec icon,
            Map<Character, MenuIconSpec> scopeIcons,
            Set<String> knownMenuIds,
            List<String> warnings
    ) {
        if (icon.display() != null) {
            validateLangTokens(menuId, pathPrefix + ".display.name", icon.display().name(), warnings);
            lintMiniMessage(menuId, pathPrefix + ".display.name", icon.display().name(), warnings);
            for (String line : icon.display().lore()) {
                validateLangTokens(menuId, pathPrefix + ".display.lore", line, warnings);
                lintMiniMessage(menuId, pathPrefix + ".display.lore", line, warnings);
            }
        }
        if (icon.source() != null && !hasDataSource(icon.source())) {
            warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") references unregistered source '" + icon.source() + "'");
        }
        if (icon.emptyIcon() != null && !scopeIcons.containsKey(icon.emptyIcon())) {
            warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") references undefined empty-icon '" + icon.emptyIcon() + "'");
        }
        for (Map.Entry<String, List<ReactionSpec>> e : icon.actions().entrySet()) {
            if (!"all".equalsIgnoreCase(e.getKey()) && GuiReactionCompiler.mapClickTypes(e.getKey()).isEmpty()) {
                warnings.add("Menu '" + menuId + "' (" + pathPrefix + ") has invalid click key '" + e.getKey() + "'");
            }
            validateActionLines(menuId, pathPrefix + "." + e.getKey(), e.getValue(), knownMenuIds, warnings);
        }
        for (MenuIconSpec sub : icon.subIcons()) {
            validateIconSpec(menuId, pathPrefix, sub, scopeIcons, knownMenuIds, warnings);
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

    private void validateActionLines(String menuId, String location, List<ReactionSpec> lines,
                                     Set<String> knownMenuIds, List<String> warnings) {
        String origin = "Menu '" + menuId + "' (" + location + ")";
        for (ReactionSpec reaction : lines) {
            if (reaction instanceof ReactionSpec.Conditional branch) {
                validateActionLines(menuId, location + ".actions", branch.actions(), knownMenuIds, warnings);
                validateActionLines(menuId, location + ".deny", branch.deny(), knownMenuIds, warnings);
                continue;
            }
            if (reaction instanceof ReactionSpec.WeightedRandom random) {
                for (var entry : random.entries()) validateActionLines(menuId, location, entry.actions(), knownMenuIds, warnings);
                continue;
            }
            if (reaction instanceof ReactionSpec.Targeted target) {
                validateActionLines(menuId, location, target.actions(), knownMenuIds, warnings);
                continue;
            }
            String raw = ((ReactionSpec.ActionLine) reaction).raw();
            validateLangTokens(menuId, location, raw, warnings);
            int colon = raw.indexOf(':');
            String prefix = (colon > 0 ? raw.substring(0, colon) : raw).trim().toLowerCase(Locale.ROOT);
            String payload = colon > 0 ? raw.substring(colon + 1).trim() : "";
            switch (prefix) {
                case "call" -> validateActionTarget(origin, payload, warnings);
                case "open" -> {
                    List<String> tokens = GuiReactionCompiler.splitTokens(payload);
                    String target = tokens.isEmpty() ? "" : tokens.getFirst().toLowerCase(Locale.ROOT);
                    if (target.startsWith("dialog:")) {
                        if (plugin != null) {
                            var openerRegistry = com.aether.dialog.ScreenOpener.Registry.forPlugin(plugin);
                            if (openerRegistry.hasChannel(plugin, "dialog")
                                    && !openerRegistry.exists(plugin, "dialog", target.substring(7))) {
                                warnings.add(origin + " opens unknown dialog '" + target.substring(7) + "'");
                            }
                        }
                        break;
                    }
                    boolean mountedConfirm = "confirm".equals(target) && (plugin == null
                            || com.aether.dialog.ScreenOpener.Registry.forPlugin(plugin).exists(plugin, "dialog", "confirm"));
                    if (!mountedConfirm && !hasAction("open:" + target) && !knownMenuIds.contains(target)) {
                        warnings.add(origin + " opens unknown menu '" + target + "'");
                    }
                    if ("confirm".equals(target)) {
                        if (tokens.size() < 4) warnings.add(origin + " requires confirm action, title and body arguments");
                        else validateActionTarget(origin, tokens.get(1), warnings);
                    }
                }
                case "state" -> {
                    if (GuiReactionCompiler.compileAction(raw, this) == Action.NOOP) warnings.add(origin + " has invalid state action");
                }
                default -> {
                    if (!actionRegistry.hasAction(prefix)) validateActionTarget(origin, raw, warnings);
                }
            }
        }
    }

    private void validateActionTarget(String origin, String expression, List<String> warnings) {
        List<String> tokens = GuiReactionCompiler.splitTokens(expression);
        String action = tokens.isEmpty() ? "" : tokens.getFirst().toLowerCase(Locale.ROOT);
        if (!action.contains("{") && !hasAction(action)) warnings.add(origin + " calls unregistered action '" + action + "'");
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
        return res != null ? res : ActionResult.CONTINUE;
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

}
