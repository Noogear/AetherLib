package com.aether.gui.menu;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.ResourceProvider;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.gui.dialog.GuiPrompts;
import com.aether.prompt.ChatPromptManager;
import com.aether.prompt.DialogAdapter;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.SparrowUI;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Unified declarative menu runtime host combining {@link MenuRegistry}, {@link MenuModule}
 * composition, optional {@link MenuDirectoryLoader} hot-reload + validation logging,
 * Paper 1.21.8+ {@link DialogAdapter}, and {@link ChatPromptManager} prompts.
 */
public final class DeclarativeMenuHost {

    private final @Nullable Plugin plugin;
    private final MenuRegistry registry;
    private final @Nullable MenuDirectoryLoader loader;
    private final @Nullable DialogAdapter dialogAdapter;
    private final @Nullable ChatPromptManager chatPrompts;
    private final boolean preferDialog;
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
            @Nullable DialogAdapter dialogAdapter,
            @Nullable ChatPromptManager chatPrompts,
            boolean preferDialog
    ) {
        this.plugin = plugin;
        this.registry = registry;
        this.loader = loader;
        this.dialogAdapter = dialogAdapter;
        this.chatPrompts = chatPrompts;
        this.preferDialog = preferDialog;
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

    public @Nullable MenuDirectoryLoader loader() {
        return loader;
    }

    public @Nullable DialogAdapter dialogAdapter() {
        return dialogAdapter;
    }

    public @Nullable ChatPromptManager chatPrompts() {
        return chatPrompts;
    }

    public boolean isDialogSupported() {
        return dialogAdapter != null;
    }

    public boolean preferDialog() {
        return preferDialog;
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
        MenuDirectoryLoader.LoadReport report = extraLoader.loadAll(false);
        ownedMenus.addAll(report.menuIds());
        if (plugin != null) {
            for (String error : report.errors()) {
                plugin.getComponentLogger().warn("Addon menu '{}' load error: {}", normId, error);
            }
        }
        MountedSource mounted = new MountedSource(normId, extraLoader, ownedMenus, msgHandle);
        mountedSources.put(normId, mounted);
        return () -> {
            if (mountedSources.remove(normId, mounted)) {
                for (String menuId : mounted.loadedMenuIds()) {
                    registry.unregisterMenu(menuId);
                }
                if (mounted.messageNamespaceHandle() != null) {
                    try {
                        mounted.messageNamespaceHandle().close();
                    } catch (Exception ignored) {
                    }
                }
            }
        };
    }

    /**
     * Reloads YAML menus from the primary {@link MenuDirectoryLoader} and all mounted addon sources,
     * logging any parse errors or menu validation warnings to the plugin logger.
     */
    public MenuDirectoryLoader.@Nullable LoadReport reload() {
        if (loader == null && mountedSources.isEmpty()) {
            return null;
        }
        List<String> allLoaded = new ArrayList<>();
        List<String> allErrors = new ArrayList<>();
        if (loader != null) {
            MenuDirectoryLoader.LoadReport report = loader.loadAll(true);
            allLoaded.addAll(report.menuIds());
            allErrors.addAll(report.errors());
        } else {
            registry.clearMenus();
        }
        for (MountedSource src : mountedSources.values()) {
            MenuDirectoryLoader.LoadReport extra = src.loader().loadAll(false);
            src.loadedMenuIds().clear();
            src.loadedMenuIds().addAll(extra.menuIds());
            allLoaded.addAll(extra.menuIds());
            allErrors.addAll(extra.errors());
        }
        if (plugin != null) {
            for (String error : allErrors) {
                plugin.getComponentLogger().warn("Menu load error: {}", error);
            }
        }
        logValidationWarnings();
        return new MenuDirectoryLoader.LoadReport(allLoaded.size(), allLoaded, allErrors);
    }

    /**
     * Recompiles an in-memory collection of {@link MenuSpec}s (e.g. loaded by a plugin's own
     * config manager), optionally refreshing the bound {@link MessageBundle}, and logs any
     * validation warnings.
     */
    public List<String> compileSpecs(Collection<MenuSpec> specs, @Nullable MessageBundle refreshedMessages) {
        if (refreshedMessages != null) {
            registry.bindMessages(refreshedMessages);
        }
        registry.clearMenus();
        if (specs != null) {
            for (MenuSpec spec : specs) {
                if (spec != null) {
                    registry.compile(spec);
                }
            }
        }
        return logValidationWarnings();
    }

    public List<String> logValidationWarnings() {
        List<String> warnings = registry.validateMenus();
        if (plugin != null) {
            for (String warning : warnings) {
                plugin.getComponentLogger().warn("Menu validation warning: {}", warning);
            }
        }
        return warnings;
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

    public boolean openOrNavigate(String menuId, @Nullable Window parent, Player player, MenuSession session) {
        return registry.openOrNavigate(menuId, parent, player, session);
    }

    public void openTextInput(
            Player player,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            Consumer<String> onSubmit
    ) {
        openTextInput(
                player, preferDialog, title, prompt, initial, submitLabel, cancelLabel,
                chatPromptMessage, chatCancelledMessage, null, onSubmit
        );
    }

    public void openTextInput(
            Player player,
            boolean preferDialog,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            Consumer<String> onSubmit
    ) {
        openTextInput(
                player, preferDialog, title, prompt, initial, submitLabel, cancelLabel,
                chatPromptMessage, chatCancelledMessage, null, onSubmit
        );
    }

    public void openTextInput(
            Player player,
            boolean preferDialog,
            Component title,
            Component prompt,
            String initial,
            Component submitLabel,
            Component cancelLabel,
            Component chatPromptMessage,
            Component chatCancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<String> onSubmit
    ) {
        if (plugin == null) {
            throw new IllegalStateException("DeclarativeMenuHost requires a Plugin to open text prompts");
        }
        if (chatPrompts == null) {
            throw new IllegalStateException("ChatPromptManager is not enabled on this DeclarativeMenuHost");
        }
        GuiPrompts.openTextInput(
                plugin,
                dialogAdapter,
                chatPrompts,
                preferDialog,
                player,
                title,
                prompt,
                initial,
                submitLabel,
                cancelLabel,
                chatPromptMessage,
                chatCancelledMessage,
                onCancel,
                onSubmit
        );
    }

    /**
     * Opens a Paper 1.21.8+ native Dialog text input when supported, otherwise falls back to
     * SparrowUI's Anvil text input inside the parent window's navigation tree.
     *
     * <p>{@code onSubmit} returns {@code true} when accepted (triggering {@code parent.backOrClose()}
     * in Anvil mode).
     */
    public void openAnvilOrDialog(
            @Nullable Window parent,
            Player player,
            Component title,
            Component prompt,
            String initialText,
            Component submitLabel,
            Component cancelLabel,
            List<Component> anvilConfirmLore,
            @Nullable Runnable onSubmitClick,
            Predicate<String> onSubmit
    ) {
        openAnvilOrDialog(
                parent, player, this.preferDialog, title, prompt, initialText,
                submitLabel, cancelLabel, anvilConfirmLore, onSubmitClick, onSubmit
        );
    }

    public void openAnvilOrDialog(
            @Nullable Window parent,
            Player player,
            boolean preferDialog,
            Component title,
            Component prompt,
            String initialText,
            Component submitLabel,
            Component cancelLabel,
            List<Component> anvilConfirmLore,
            @Nullable Runnable onSubmitClick,
            Predicate<String> onSubmit
    ) {
        if (preferDialog && dialogAdapter != null && plugin != null) {
            dialogAdapter.showTextInput(
                    plugin,
                    player,
                    title,
                    prompt,
                    initialText,
                    submitLabel,
                    cancelLabel,
                    typed -> {
                        if (onSubmitClick != null) {
                            onSubmitClick.run();
                        }
                        onSubmit.test(typed);
                    }
            );
            return;
        }
        GuiPrompts.openAnvilInput(
                parent,
                player,
                title,
                initialText,
                submitLabel,
                anvilConfirmLore,
                onSubmitClick,
                typed -> {
                    if (onSubmit.test(typed) && parent != null) {
                        parent.backOrClose();
                    }
                }
        );
    }

    public void openConfirm(
            Player player,
            boolean preferDialog,
            @Nullable MenuSpec confirmMenu,
            Material defaultFiller,
            long clickThrottleMs,
            Component title,
            Component body,
            Component yesLabel,
            Component noLabel,
            Runnable onConfirm
    ) {
        if (plugin == null) {
            throw new IllegalStateException("DeclarativeMenuHost requires a Plugin to open confirmation prompts");
        }
        GuiPrompts.openConfirm(
                plugin,
                dialogAdapter,
                preferDialog,
                player,
                confirmMenu,
                registry.sharedCache(),
                registry,
                defaultFiller,
                clickThrottleMs,
                title,
                body,
                yesLabel,
                noLabel,
                onConfirm
        );
    }

    public static final class Builder {

        private final @Nullable Plugin plugin;
        private boolean setupSparrowUi;
        private boolean enableDialog;
        private boolean preferDialog = true;
        private boolean enableChatPrompts;
        private boolean registerChatPromptListener = true;
        private @Nullable Collection<String> chatCancelKeywords;
        private @Nullable java.time.Duration chatPromptTimeout;
        private @Nullable MenuParser.MenuDefaults menuDefaults;
        private @Nullable MessageBundle messages;
        private @Nullable Function<Player, Locale> localeResolver;
        private @Nullable Path menusDir;
        private @Nullable ConfigManager configManager;
        private @Nullable ResourceProvider resourceProvider;
        private List<String> defaultMenuResources = List.of();
        private final List<MenuModule> modules = new ArrayList<>();

        private Builder(@Nullable Plugin plugin) {
            this.plugin = plugin;
        }

        public Builder setupSparrowUi() {
            this.setupSparrowUi = true;
            return this;
        }

        public Builder enableDialogPrompts() {
            this.enableDialog = true;
            return this;
        }

        public Builder preferDialog(boolean preferDialog) {
            this.preferDialog = preferDialog;
            return this;
        }

        public Builder enableChatPrompts() {
            this.enableChatPrompts = true;
            return this;
        }

        public Builder enableChatPrompts(boolean registerBukkitListener) {
            this.enableChatPrompts = true;
            this.registerChatPromptListener = registerBukkitListener;
            return this;
        }

        public Builder chatCancelKeywords(@Nullable Collection<String> keywords) {
            this.chatCancelKeywords = keywords;
            return this;
        }

        public Builder chatPromptTimeout(@Nullable java.time.Duration timeout) {
            this.chatPromptTimeout = timeout;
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
                SparrowUI.getInstance().setUp(plugin);
            }
            MenuRegistry registry = new MenuRegistry(plugin);
            if (menuDefaults != null) {
                registry.setMenuDefaults(menuDefaults);
            }
            if (messages != null) {
                registry.bindMessages(messages, localeResolver);
            }
            registry.installAll(modules);

            DialogAdapter adapter = enableDialog ? GuiPrompts.loadPaperDialogAdapter() : null;
            ChatPromptManager chatPrompts = null;
            if (enableChatPrompts && plugin != null) {
                chatPrompts = new ChatPromptManager(
                        plugin,
                        chatCancelKeywords != null ? chatCancelKeywords : ChatPromptManager.DEFAULT_CANCEL_KEYWORDS,
                        chatPromptTimeout != null ? chatPromptTimeout : ChatPromptManager.DEFAULT_TIMEOUT
                );
                if (registerChatPromptListener && Bukkit.getServer() != null) {
                    Bukkit.getPluginManager().registerEvents(chatPrompts, plugin);
                }
            }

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

            return new DeclarativeMenuHost(plugin, registry, loader, adapter, chatPrompts, preferDialog);
        }

        public DeclarativeMenuHost buildAndLoad() {
            DeclarativeMenuHost host = build();
            host.reload();
            return host;
        }
    }
}
