package com.aether.gui.menu;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.ResourceProvider;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.gui.dialog.InteractionPromptService;
import com.aether.gui.dialog.PromptThemeParser;
import com.aether.gui.dialog.PromptThemeSpec;
import com.aether.dialog.QuickDialogs;
import com.aether.dialog.DialogPresenter;
import com.aether.dialog.ScreenOpener;
import com.aether.runtime.hub.AetherServiceHub;
import net.momirealms.sparrow.ui.SparrowUI;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Unified declarative menu runtime host combining {@link MenuRegistry}, {@link MenuModule}
 * composition, optional {@link MenuDirectoryLoader} hot-reload + validation logging,
 * and shared interaction prompts.
 */
public final class DeclarativeMenuHost {

    public static void setupSparrowUi(Plugin owner) {
        AetherServiceHub.forPlugin(owner).engine(SparrowUI.class, host -> {
            var ui = SparrowUI.getInstance();
            ui.setUp(host);
            return ui;
        });
    }

    private final @Nullable Plugin plugin;
    private final MenuRegistry registry;
    private final @Nullable MenuDirectoryLoader loader;
    private final @Nullable DialogPresenter dialogAdapter;
    private final @Nullable InteractionPromptService prompts;
    private final @Nullable Path promptsFile;
    private final @Nullable ConfigManager promptsConfigManager;
    private final @Nullable ResourceProvider promptsResourceProvider;
    private final @Nullable String defaultPromptsResource;
    private final @Nullable UnaryOperator<PromptThemeSpec> promptThemeOverride;
    private final java.util.Map<String, MountedSource> mountedSources = new java.util.concurrent.ConcurrentHashMap<>();

    private record MountedSource(
            String sourceId,
            MenuDirectoryLoader loader,
            java.util.Set<String> loadedMenuIds,
            @Nullable AutoCloseable messageNamespaceHandle
    ) {
    }

    private DeclarativeMenuHost(
            @Nullable Plugin plugin,
            MenuRegistry registry,
            @Nullable MenuDirectoryLoader loader,
            @Nullable DialogPresenter dialogAdapter,
            PromptThemeSpec initialTheme,
            @Nullable Path promptsFile,
            @Nullable ConfigManager promptsConfigManager,
            @Nullable ResourceProvider promptsResourceProvider,
            @Nullable String defaultPromptsResource,
            @Nullable UnaryOperator<PromptThemeSpec> promptThemeOverride
    ) {
        this.plugin = plugin;
        this.registry = registry;
        this.loader = loader;
        this.dialogAdapter = dialogAdapter;
        this.promptsFile = promptsFile;
        this.promptsConfigManager = promptsConfigManager;
        this.promptsResourceProvider = promptsResourceProvider;
        this.defaultPromptsResource = defaultPromptsResource;
        this.promptThemeOverride = promptThemeOverride;
        PromptThemeSpec safeTheme = applyOverride(initialTheme != null ? initialTheme : PromptThemeSpec.DEFAULT);
        this.registry.setPromptTheme(safeTheme);
        this.registry.bindDialogPresenter(dialogAdapter);
        this.prompts = plugin != null ? new InteractionPromptService(plugin, this.registry) : null;
        if (plugin != null && Bukkit.getServer() != null) {
            var handle = ScreenOpener.Registry.forPlugin(plugin).register(plugin, "menu", (player, id, values, back) -> {
                var session = MenuSession.builder().attr(MenuSession.BACK_HANDLER, back);
                values.forEach(session::var);
                return registry.open(id, player, session.build());
            }, id -> registry.menu(id) != null);
            AetherServiceHub.forPlugin(plugin).track(plugin, handle);
        }
    }

    private PromptThemeSpec applyOverride(PromptThemeSpec base) {
        if (promptThemeOverride == null) return base;
        PromptThemeSpec overridden = promptThemeOverride.apply(base);
        return overridden != null ? overridden : base;
    }

    public static Builder builder(@Nullable Plugin plugin) {
        return new Builder(plugin);
    }

    public @Nullable Plugin plugin() {
        return plugin;
    }

    public MenuRegistry registry() {
        return registry;
    }

    public com.aether.dialog.DeclarativeDialogHost mountConfirmDialog(Path directory, ResourceProvider resources,
                                                                    MessageBundle messages) {
        var owner = Objects.requireNonNull(plugin, "Confirmation dialogs require a plugin");
        Path file = directory.resolve("confirm.yml");
        if (!java.nio.file.Files.exists(file)) {
            try (var source = resources.open("dialogs/confirm.yml")) {
                if (source == null) throw new IllegalArgumentException("Missing bundled dialogs/confirm.yml");
                java.nio.file.Files.createDirectories(directory);
                java.nio.file.Files.copy(source, file);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        var dialogs = com.aether.dialog.DialogModule.host(owner, directory, messages);
        dialogs.registry().requireDialog("confirm");
        dialogs.registry().registerActionHandle("menu:confirm", context -> {
            if (!(context.value("confirm") instanceof Runnable action)) {
                String key = (messages != null && messages.hasKey(context.locale(), "aether.gui.confirm_expired"))
                        ? "aether.gui.confirm_expired" : "<lang:commands.failed>";
                return com.aether.action.ActionResult.fail("NO_CONFIRMATION", key);
            }
            context.back();
            action.run();
            return com.aether.action.ActionResult.CONTINUE;
        });
        dialogs.registry().registerActionHandle("menu:sound", context -> {
            String argument = context.variable("row.argument");
            if (argument != null && !argument.isBlank()) {
                GuiReactionCompiler.executeAction(
                        GuiReactionCompiler.compileAction("sound: " + argument, registry),
                        null, context.player(), MenuSession.EMPTY, registry);
            }
            return com.aether.action.ActionResult.CONTINUE;
        });
        var diagnostics = dialogs.reload();
        if (diagnostics.hasErrors()) {
            dialogs.close();
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        return dialogs;
    }

    public @Nullable MenuDirectoryLoader loader() {
        return loader;
    }

    public @Nullable DialogPresenter dialogAdapter() {
        return dialogAdapter;
    }

    public InteractionPromptService prompts() {
        return Objects.requireNonNull(prompts, "A plugin is required to open prompts");
    }

    public PromptThemeSpec promptTheme() {
        return registry.promptTheme();
    }

    public void reloadPromptTheme() {
        PromptThemeSpec base = (promptsFile != null && promptsConfigManager != null)
                ? PromptThemeParser.loadOrDefault(promptsFile, promptsConfigManager, promptsResourceProvider, defaultPromptsResource)
                : PromptThemeSpec.DEFAULT;
        PromptThemeSpec effective = applyOverride(base);
        registry.setPromptTheme(effective);
    }

    public DeclarativeMenuHost install(MenuModule... modules) {
        registry.install(modules);
        return this;
    }

    public DeclarativeMenuHost installAll(Collection<? extends MenuModule> modules) {
        registry.installAll(modules);
        return this;
    }

    /**
     * Mounts an additional addon/module menu directory (and optional namespaced {@link MessageBundle})
     * onto this shared {@link DeclarativeMenuHost}, returning an {@link AutoCloseable} handle that
     * cleanly unregisters only the menus and message namespace owned by this source.
     */
    public AutoCloseable mountMenuSource(
            String sourceId,
            Path addonMenusDir,
            ConfigManager configManager,
            @Nullable ResourceProvider resourceProvider,
            Collection<String> defaultMenuResources,
            @Nullable MessageBundle addonMessages
    ) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(addonMenusDir, "addonMenusDir");
        Objects.requireNonNull(configManager, "configManager");
        String normId = sourceId.trim().toLowerCase(Locale.ROOT);
        AutoCloseable msgHandle = null;
        MessageBundle hostMessages = registry.messages();
        if (hostMessages != null && addonMessages != null) {
            msgHandle = hostMessages.mountNamespace(normId, addonMessages);
        }
        MenuDirectoryLoader extraLoader = new MenuDirectoryLoader(
                addonMenusDir,
                configManager,
                registry,
                resourceProvider != null ? resourceProvider : name -> null,
                defaultMenuResources
        );
        java.util.Set<String> ownedMenus = java.util.concurrent.ConcurrentHashMap.newKeySet();
        var previous = registry.menusSnapshot();
        try {
            MenuDirectoryLoader.LoadReport report = extraLoader.loadAll(false);
            validate(report.errors());
            ownedMenus.addAll(report.menuIds());
        } catch (RuntimeException failure) {
            restore(previous);
            closeNamespace(msgHandle);
            throw failure;
        }
        MountedSource mounted = new MountedSource(normId, extraLoader, ownedMenus, msgHandle);
        mountedSources.put(normId, mounted);
        return () -> {
            if (mountedSources.remove(normId, mounted)) {
                for (String menuId : mounted.loadedMenuIds()) {
                    registry.unregisterMenu(menuId);
                }
                closeNamespace(mounted.messageNamespaceHandle());
            }
        };
    }

    /**
     * Reloads YAML menus from the primary {@link MenuDirectoryLoader} and all mounted addon sources,
     * logging any parse errors or menu validation warnings to the plugin logger.
     */
    public MenuDirectoryLoader.@Nullable LoadReport reload() {
        reloadPromptTheme();
        if (loader == null && mountedSources.isEmpty()) {
            return null;
        }
        var previous = registry.menusSnapshot();
        List<String> allLoaded = new ArrayList<>();
        List<String> allErrors = new ArrayList<>();
        var sourceReports = new java.util.LinkedHashMap<MountedSource, MenuDirectoryLoader.LoadReport>();
        try {
            if (loader != null) {
                MenuDirectoryLoader.LoadReport report = loader.loadAll(true);
                allLoaded.addAll(report.menuIds());
                allErrors.addAll(report.errors());
            } else {
                registry.clearMenus();
            }
            for (MountedSource source : mountedSources.values()) {
                var report = source.loader().loadAll(false);
                sourceReports.put(source, report);
                allLoaded.addAll(report.menuIds());
                allErrors.addAll(report.errors());
            }
            validate(allErrors);
            sourceReports.forEach((source, report) -> {
                source.loadedMenuIds().clear();
                source.loadedMenuIds().addAll(report.menuIds());
            });
            return new MenuDirectoryLoader.LoadReport(allLoaded.size(), allLoaded, List.of());
        } catch (RuntimeException failure) {
            restore(previous);
            throw failure;
        }
    }

    public void compileSpecs(Collection<MenuSpec> specs, @Nullable MessageBundle refreshedMessages) {
        var previous = registry.menusSnapshot();
        MessageBundle previousMessages = registry.messages();
        if (refreshedMessages != null) registry.bindMessages(refreshedMessages);
        try {
            registry.clearMenus();
            for (MenuSpec spec : specs) registry.compile(spec);
            validate(List.of());
        } catch (RuntimeException failure) {
            restore(previous);
            if (refreshedMessages != null) registry.bindMessages(previousMessages);
            throw failure;
        }
    }

    private void validate(List<String> errors) {
        List<String> issues = new ArrayList<>(errors);
        issues.addAll(registry.validateMenus());
        if (!issues.isEmpty()) {
            throw new IllegalArgumentException("Invalid menus:\n" + String.join("\n", issues));
        }
    }

    private void restore(java.util.Map<String, CompiledMenu> previous) {
        registry.clearMenus();
        previous.forEach(registry::restoreMenu);
    }

    private static void closeNamespace(@Nullable AutoCloseable handle) {
        if (handle == null) return;
        try {
            handle.close();
        } catch (Exception ignored) {
        }
    }

    public @Nullable MenuSpec menuSpec(String id) {
        return registry.menuSpec(id);
    }

    public boolean open(String menuId, Player player) {
        return registry.open(menuId, player);
    }

    public boolean open(String menuId, Player player, MenuSession session) {
        return registry.open(menuId, player, session);
    }

    public boolean openOrNavigate(String menuId, @Nullable GuiWindow parent, Player player, MenuSession session) {
        return registry.openOrNavigate(menuId, parent, player, session);
    }

    public static final class Builder {

        private final @Nullable Plugin plugin;
        private boolean setupSparrowUi;
        private @Nullable MenuParser.MenuDefaults menuDefaults;
        private @Nullable MessageBundle messages;
        private @Nullable Function<Player, Locale> localeResolver;
        private @Nullable Path menusDir;
        private @Nullable ConfigManager configManager;
        private @Nullable ResourceProvider resourceProvider;
        private List<String> defaultMenuResources = List.of();
        private @Nullable PromptThemeSpec promptTheme;
        private @Nullable Path promptsFile;
        private @Nullable ConfigManager promptsConfigManager;
        private @Nullable ResourceProvider promptsResourceProvider;
        private @Nullable String defaultPromptsResource;
        private @Nullable UnaryOperator<PromptThemeSpec> promptThemeOverride;
        private final List<MenuModule> modules = new ArrayList<>();

        private Builder(@Nullable Plugin plugin) {
            this.plugin = plugin;
        }

        public Builder setupSparrowUi() {
            this.setupSparrowUi = true;
            return this;
        }

        public Builder menuDefaults(@Nullable MenuParser.MenuDefaults defaults) {
            this.menuDefaults = defaults;
            return this;
        }

        public Builder messages(@Nullable MessageBundle messages) {
            this.messages = messages;
            return this;
        }

        public Builder messages(@Nullable MessageBundle messages, @Nullable Function<Player, Locale> localeResolver) {
            this.messages = messages;
            this.localeResolver = localeResolver;
            return this;
        }

        public Builder menusDirectory(
                Path menusDir,
                @Nullable ConfigManager configManager,
                Collection<String> defaultMenuResources
        ) {
            ResourceProvider provider = plugin != null ? PaperDiagnostics.resourceProvider(plugin) : name -> null;
            return menusDirectory(menusDir, configManager, provider, defaultMenuResources);
        }

        public Builder menusDirectory(
                Path menusDir,
                @Nullable ConfigManager configManager,
                @Nullable ResourceProvider resourceProvider,
                Collection<String> defaultMenuResources
        ) {
            this.menusDir = Objects.requireNonNull(menusDir, "menusDir");
            this.configManager = configManager;
            this.resourceProvider = resourceProvider;
            this.defaultMenuResources = defaultMenuResources != null ? List.copyOf(defaultMenuResources) : List.of();
            return this;
        }

        public Builder promptTheme(@Nullable PromptThemeSpec theme) {
            this.promptTheme = theme;
            return this;
        }

        public Builder promptsFile(
                @Nullable Path promptsFile,
                @Nullable ConfigManager configManager,
                @Nullable String defaultPromptsResource
        ) {
            ResourceProvider provider = plugin != null ? PaperDiagnostics.resourceProvider(plugin) : name -> null;
            return promptsFile(promptsFile, configManager, provider, defaultPromptsResource);
        }

        public Builder promptsFile(
                @Nullable Path promptsFile,
                @Nullable ConfigManager configManager,
                @Nullable ResourceProvider resourceProvider,
                @Nullable String defaultPromptsResource
        ) {
            this.promptsFile = promptsFile;
            this.promptsConfigManager = configManager;
            this.promptsResourceProvider = resourceProvider;
            this.defaultPromptsResource = defaultPromptsResource;
            return this;
        }

        public Builder promptThemeOverride(@Nullable UnaryOperator<PromptThemeSpec> override) {
            this.promptThemeOverride = override;
            return this;
        }

        public Builder install(MenuModule... modules) {
            if (modules != null) {
                for (MenuModule module : modules) {
                    if (module != null) {
                        this.modules.add(module);
                    }
                }
            }
            return this;
        }

        public Builder installAll(Collection<? extends MenuModule> modules) {
            if (modules != null) {
                for (MenuModule module : modules) {
                    if (module != null) {
                        this.modules.add(module);
                    }
                }
            }
            return this;
        }

        public DeclarativeMenuHost build() {
            if (setupSparrowUi && plugin != null && Bukkit.getServer() != null) {
                DeclarativeMenuHost.setupSparrowUi(plugin);
            }
            MenuRegistry registry = new MenuRegistry(plugin);
            if (menuDefaults != null) {
                registry.setMenuDefaults(menuDefaults);
            }
            if (messages != null) {
                registry.bindMessages(messages, localeResolver);
            }
            registry.installAll(modules);

            DialogPresenter adapter = plugin != null ? QuickDialogs.paper() : null;

            MenuDirectoryLoader loader = null;
            if (menusDir != null && configManager != null) {
                loader = new MenuDirectoryLoader(
                        menusDir,
                        configManager,
                        registry,
                        resourceProvider,
                        defaultMenuResources
                );
            }

            PromptThemeSpec effectiveTheme = promptTheme;
            if (effectiveTheme == null && promptsFile != null && promptsConfigManager != null) {
                effectiveTheme = PromptThemeParser.loadOrDefault(
                        promptsFile, promptsConfigManager, promptsResourceProvider, defaultPromptsResource
                );
            }
            if (effectiveTheme == null) {
                effectiveTheme = PromptThemeSpec.DEFAULT;
            }

            return new DeclarativeMenuHost(
                    plugin, registry, loader, adapter, effectiveTheme,
                    promptsFile, promptsConfigManager, promptsResourceProvider, defaultPromptsResource,
                    promptThemeOverride
            );
        }

        public DeclarativeMenuHost buildAndLoad() {
            DeclarativeMenuHost host = build();
            host.reload();
            return host;
        }
    }
}
