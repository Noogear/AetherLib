package com.aether.gui.menu;

import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.DeclarativePackLoader;
import com.aether.config.paper.MessageBundle;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.dialog.DialogPresenter;
import com.aether.dialog.ScreenOpener;
import com.aether.gui.dialog.PromptThemeSpec;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.aether.text.AetherText;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Central registry compiling and caching declarative menus, delegating catalog storage to
 * {@link MenuCatalog}, extensions to {@link MenuExtensionRegistry}, reactive signal/pane wiring
 * to {@link MenuSignalHub}, and static validation to {@link MenuValidator}.
 */
public final class MenuRegistry {

    private static final DeclarativePackLoader<MenuSpec> DRAFT_LOADER =
            new DeclarativePackLoader<>(ConfigManager.builder().format(YamlFormat.create()).build(), "menus");

    private final MenuCatalog catalog = new MenuCatalog();
    private final MenuExtensionRegistry extensionRegistry = new MenuExtensionRegistry();
    private final MenuSignalHub signalHub = new MenuSignalHub();
    private final MenuValidator validator = new MenuValidator(this);
    private final GuiSharedCache sharedCache = new GuiSharedCache();
    private final ConcurrentHashMap<String, ActionEntry> actionHandlers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MenuDataSource<?>> dataSources = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Object, MenuCondition> compiledConditions = new ConcurrentHashMap<>();
    private final Set<String> loggedMissingContextWarnings = ConcurrentHashMap.newKeySet();

    private volatile ActionRegistry actionRegistry;
    private volatile @Nullable Plugin plugin;
    private volatile @Nullable MessageBundle messages;
    private volatile Function<Player, Locale> localeResolver = Player::locale;
    private volatile MenuParser.MenuDefaults menuDefaults = MenuParser.MenuDefaults.DEFAULT;
    private volatile @Nullable BiPredicate<Player, String> soundPresetPlayer;
    private volatile PromptThemeSpec promptTheme = PromptThemeSpec.DEFAULT;
    private volatile @Nullable DialogPresenter dialogAdapter;

    public MenuRegistry() { this((Plugin) null); }
    public MenuRegistry(@Nullable Plugin plugin) { this(plugin, ActionRegistry.sharedOrLocal(plugin)); }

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

    public ActionRegistry actionRegistry() { return actionRegistry; }
    public @Nullable Plugin plugin() { return plugin; }
    public @Nullable MessageBundle messages() { return messages; }
    public MenuParser.MenuDefaults menuDefaults() { return menuDefaults; }
    public PromptThemeSpec promptTheme() { return promptTheme; }
    public GuiSharedCache sharedCache() { return sharedCache; }
    @Nullable DialogPresenter dialogAdapter() { return dialogAdapter; }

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
        for (CompiledMenu menu : catalog.values()) {
            menu.clearLocalizedCaches();
        }
    }

    public @Nullable Locale resolveLocale(@Nullable Player viewer) {
        if (viewer != null) {
            try {
                Locale loc = localeResolver.apply(viewer);
                if (loc != null) return loc;
            } catch (Throwable ignored) {}
        }
        MessageBundle bundle = this.messages;
        return bundle != null ? bundle.defaultLocale() : null;
    }

    public MenuRegistry setMenuDefaults(@Nullable MenuParser.MenuDefaults defaults) {
        this.menuDefaults = defaults != null ? defaults : MenuParser.MenuDefaults.DEFAULT;
        return this;
    }

    public MenuRegistry setSoundPresetPlayer(@Nullable BiPredicate<Player, String> soundPresetPlayer) {
        this.soundPresetPlayer = soundPresetPlayer;
        return this;
    }

    public MenuRegistry setPromptTheme(@Nullable PromptThemeSpec promptTheme) {
        this.promptTheme = promptTheme != null ? promptTheme : PromptThemeSpec.DEFAULT;
        return this;
    }

    MenuRegistry bindDialogPresenter(@Nullable DialogPresenter adapter) {
        this.dialogAdapter = adapter;
        return this;
    }

    UnaryOperator<String> langPre(@Nullable Locale locale) {
        return signalHub.langPre(locale, () -> this.messages);
    }

    public boolean playSoundPreset(@Nullable Player player, @Nullable String presetKey) {
        BiPredicate<Player, String> handler = this.soundPresetPlayer;
        if (handler == null || player == null || presetKey == null || presetKey.isBlank()) return false;
        return handler.test(player, presetKey.trim());
    }

    public AutoCloseable registerActionType(ActionType type) { return actionRegistry.register(type); }

    public AutoCloseable registerCondition(ConditionType type) {
        AutoCloseable handle = actionRegistry.register(type);
        compiledConditions.clear();
        return () -> {
            handle.close();
            compiledConditions.clear();
        };
    }

    public void invalidateConditionCache() { compiledConditions.clear(); }

    public MenuRegistry install(MenuModule... modules) {
        if (modules != null) {
            for (MenuModule module : modules) {
                if (module != null) module.register(this);
            }
        }
        return this;
    }

    public MenuRegistry installAll(Collection<? extends MenuModule> modules) {
        if (modules != null) {
            for (MenuModule module : modules) {
                if (module != null) module.register(this);
            }
        }
        return this;
    }

    public MenuRegistry registerValidationStubs(
            @Nullable Collection<String> dataSourceIds,
            @Nullable Collection<String> actionIds
    ) {
        if (dataSourceIds != null) {
            for (String src : dataSourceIds) {
                if (src != null && !src.isBlank()) {
                    registerDataSource(src, MenuDataSource.ofList((_, _) -> List.of(), (_, _, _) -> null));
                }
            }
        }
        if (actionIds != null) {
            for (String action : actionIds) {
                if (action != null && !action.isBlank()) {
                    registerAction(action, _ -> ActionResult.CONTINUE);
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
        List<ContextKey<?>> req = (requiredKeys != null && requiredKeys.length > 0) ? List.of(requiredKeys) : List.of();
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

    public AutoCloseable registerMenuExtension(String targetMenuId, MenuExtensionItem item) {
        return extensionRegistry.register(targetMenuId, item);
    }

    public int unregisterMenuExtensions(@Nullable String ownerId) {
        return extensionRegistry.unregisterByOwner(ownerId);
    }

    public List<MenuExtensionItem> menuExtensions(@Nullable String targetMenuId) {
        return extensionRegistry.list(targetMenuId);
    }

    public Optional<MenuExtensionItem> findMenuExtension(@Nullable String targetMenuId, @Nullable String extensionId) {
        return extensionRegistry.find(targetMenuId, extensionId);
    }

    public boolean unregisterMenu(@Nullable String menuId) { return catalog.remove(menuId); }

    <T> T withPlaceholders(Supplier<T> render) {
        var bundle = messages;
        var backend = bundle == null ? AetherText.externalPlaceholderBackend(plugin)
                : bundle.externalPlaceholderBackend();
        return AetherText.withPlaceholderBackend(backend, render);
    }

    public boolean evaluateCondition(@Nullable Object expression, @Nullable Player player, MenuSession session) {
        if (expression == null || expression instanceof String text && text.isBlank()) return true;
        MenuCondition compiled = compiledConditions.computeIfAbsent(
                expression, expr -> MenuCondition.compile(expr, actionRegistry));
        return withPlaceholders(() -> compiled.test(player, session != null ? session : MenuSession.EMPTY));
    }

    public MenuRegistry bindSignals(String menuId, char symbol, AetherSignal<?>... signals) {
        signalHub.bindSignals(menuId, symbol, signals);
        return this;
    }

    @SafeVarargs
    public final MenuRegistry bindViewerSignals(String menuId, char symbol, KeyedAetherSignal<UUID, ?>... signals) {
        signalHub.bindViewerSignals(menuId, symbol, signals);
        return this;
    }

    public CompiledMenu loadAndCompile(String id, ConfigSection section) {
        return compile(MenuParser.parse(id, section, menuDefaults));
    }

    public CompiledMenu compile(MenuSpec spec) {
        CompiledMenu compiled = new CompiledMenu(spec, this);
        catalog.put(spec.id(), compiled);
        return compiled;
    }

    public @Nullable CompiledMenu menu(String id) { return catalog.get(id); }

    public @Nullable MenuSpec menuSpec(String id) {
        CompiledMenu compiled = menu(id);
        return compiled != null ? compiled.spec() : null;
    }

    public Map<String, CompiledMenu> menusSnapshot() { return catalog.snapshot(); }
    public Set<String> menuIds() { return catalog.ids(); }
    public Set<String> actionHandlerIds() { return Set.copyOf(actionHandlers.keySet()); }
    public Set<String> dataSourceIds() { return Set.copyOf(dataSources.keySet()); }

    public CompiledMenu compileDraftYaml(String id, String yamlContent) {
        String safeId = (id == null || id.isBlank()) ? "studio_preview" : id.trim();
        MenuSpec spec = DRAFT_LOADER.parseDraft(safeId, yamlContent == null ? "" : yamlContent,
                (menuId, section) -> MenuParser.parse(menuId, section, menuDefaults));
        return new CompiledMenu(spec, this);
    }

    public boolean openDialogConfirmation(@Nullable GuiWindow parent, Player player, MenuSession session) {
        return openDialogConfirmationRaw(GuiWindow.unwrap(parent), null, player, session);
    }

    boolean openDialogConfirmationRaw(Window parent, ItemClick click, Player player, MenuSession session) {
        if (plugin == null || Bukkit.getServer() == null) return false;
        Runnable back = parent == null ? session.get(MenuSession.BACK_HANDLER) : () -> {
            if (player.isOnline()) parent.open();
        };
        String action = session.resolveConditionValue("0", player);
        List<String> actionTokens = action == null ? List.of() : GuiReactionCompiler.splitTokens(action);
        String actionId = actionTokens.isEmpty() ? "" : actionTokens.getFirst().toLowerCase(Locale.ROOT);
        List<String> actionArgs = actionTokens.size() > 1 ? List.copyOf(actionTokens.subList(1, actionTokens.size())) : List.of();
        var variables = new HashMap<String, Object>(session.exportVariables(player));
        variables.put("0", action == null ? "" : action);
        variables.put("1", GuiItems.mmWithPlaceholders(player, player, "{1}", session.resolveResolvers(player)));
        variables.put("2", GuiItems.mmWithPlaceholders(player, player, "{2}", session.resolveResolvers(player)));
        variables.put("3", session.resolveConditionValue("3", player));
        variables.put("confirm", (Runnable) () -> {
            if (!actionId.isEmpty()) invokeActionNormalized(actionId, actionArgs, click, player, session);
        });
        return ScreenOpener.Registry.forPlugin(plugin).open(plugin, player, "dialog", "confirm", variables, back);
    }

    public boolean open(String menuId, Player player) { return open(menuId, player, MenuSession.EMPTY); }

    public boolean open(String menuId, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) return false;
        menu.open(player, session);
        return true;
    }

    public boolean openOrNavigate(String menuId, @Nullable GuiWindow parent, Player player, MenuSession session) {
        return openOrNavigateRaw(menuId, GuiWindow.unwrap(parent), player, session);
    }

    boolean openOrNavigateRaw(String menuId, Window parent, Player player, MenuSession session) {
        CompiledMenu menu = menu(menuId);
        if (menu == null) return false;
        menu.openOrNavigateRaw(parent, player, session);
        return true;
    }

    public void clearMenus() {
        catalog.clear();
        sharedCache.clear();
        compiledConditions.clear();
        loggedMissingContextWarnings.clear();
    }

    void restoreMenu(String menuId, CompiledMenu compiled) { catalog.put(menuId, compiled); }

    public List<String> validateMenus() {
        List<String> warnings = new ArrayList<>();
        Set<String> knownIds = catalog.ids();
        for (CompiledMenu compiled : catalog.values()) {
            validator.validateMenuSpec(compiled.spec(), knownIds, warnings);
        }
        return List.copyOf(warnings);
    }

    public List<String> validateMenuSpec(MenuSpec spec, Set<String> knownMenuIds) {
        List<String> warnings = new ArrayList<>();
        validator.validateMenuSpec(spec, knownMenuIds != null ? knownMenuIds : catalog.ids(), warnings);
        return List.copyOf(warnings);
    }

    @Nullable ActionEntry findActionEntryNormalized(String normalizedId) { return actionHandlers.get(normalizedId); }

    ActionResult invokeActionNormalized(
            String normalizedId, List<String> args, @Nullable ItemClick click, @Nullable Player player, MenuSession session
    ) {
        ActionEntry entry = actionHandlers.get(normalizedId);
        if (entry == null) return ActionResult.SKIPPED;
        MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
        for (ContextKey<?> required : entry.requiredKeys()) {
            if (!safeSession.has(required)) {
                String warnKey = normalizedId + "|" + required.name() + "|" + safeSession.contextTag();
                if (loggedMissingContextWarnings.add(warnKey) && plugin != null) {
                    plugin.getComponentLogger().warn(
                            "Skipped menu action '{}' (context='{}'): missing required ContextKey '{}'",
                            normalizedId, safeSession.contextTag(), required.name());
                }
                return ActionResult.SKIPPED;
            }
        }
        Player actor = player != null ? player : (click != null ? click.player() : null);
        if (actor == null) return ActionResult.SKIPPED;
        ActionResult res = entry.handler().apply(new ActionContext(click, actor, safeSession, this, args));
        return res != null ? res : ActionResult.CONTINUE;
    }

    Item sharedStaticItem(@Nullable GuiItemSpec spec) {
        if (spec == null) return Item.EMPTY;
        Item cached = sharedCache.staticItem(spec, Material.GRAY_STAINED_GLASS_PANE);
        return cached != null ? cached : Item.EMPTY;
    }

    Signal<?>[] signalsForSymbol(String menuId, char symbol) { return signalHub.signalsForSymbol(menuId, symbol); }
    KeyedSignal<UUID, ?>[] viewerSignalsForSymbol(String menuId, char symbol) { return signalHub.viewerSignalsForSymbol(menuId, symbol); }

    record ActionEntry(Function<ActionContext, ActionResult> handler, List<ContextKey<?>> requiredKeys) {}
}
