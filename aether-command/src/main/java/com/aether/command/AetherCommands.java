package com.aether.command;

import com.aether.command.annotation.Command;
import com.aether.command.annotation.ExecThread;
import com.aether.command.argument.ArgumentRegistry;
import com.aether.command.argument.ArgumentTypeAdapter;
import com.aether.command.argument.Suggest;
import com.aether.command.argument.SuggestionSource;
import com.aether.command.dsl.CommandSpec;
import com.aether.command.help.CommandMeta;
import com.aether.command.help.HelpRenderer;
import com.aether.command.pipeline.CommandTreeCompiler;
import com.aether.command.pipeline.ConfirmManager;
import com.aether.command.pipeline.ContextResolver;
import com.aether.command.pipeline.DynamicBranchProxy;
import com.aether.command.pipeline.MethodHandleInvoker;
import com.aether.command.spi.CommandAbortException;
import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.ConfirmUiProvider;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.spi.DefaultCommandMessages;
import com.aether.command.spi.PermissionChecker;
import com.aether.command.spi.ResultRenderer;
import com.aether.common.cooldown.CooldownManager;
import com.aether.text.AetherTagPack;
import com.aether.text.TagArgs;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Unified Paper 26.3+ / Folia command framework entry point.
 *
 * <p>Combines:
 * <ul>
 *   <li>Zero-reflection compile-once annotation frontend ({@link Command} / {@code @Sub})</li>
 *   <li>Concise Route DSL frontend ({@link CommandSpec#route})</li>
 *   <li>Named extensible root slots ({@link #defineRootSlot}) with predicate broadcast attachment
 *       ({@link #attachToSlots}) and ClassLoader-leak-free hot-unload via {@link DynamicBranchProxy}</li>
 *   <li>Automatic root permission OR-aggregation, optional-argument expansion, interactive MiniMessage
 *       paginated {@code help}, cooldowns, confirmation gates, and Folia thread dispatch</li>
 * </ul>
 */
public final class AetherCommands {

    private static final Object[] EMPTY_ARGS = {};
    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);

    private record RootSlotDef(
            String slotId,
            String primaryLabel,
            List<String> aliases,
            @Nullable String description,
            @Nullable String explicitPermission,
            @Nullable String helpPath,
            int helpPageSize,
            String ownerId,
            Map<Class<?>, Object> slotAttributes
    ) {
    }

    private record SlotAttachment(
            Predicate<String> slotFilter,
            CommandSpec spec,
            String ownerId,
            List<AutoCloseable> permissionHandles
    ) {
    }

    private record IndexedHelp(String branchKey, CommandMeta meta) {
    }

    private record SlotHelpIndex(List<IndexedHelp> entries, Map<String, List<IndexedHelp>> categories) {
    }

    private record CompiledArg(String name, ArgumentTypeAdapter<?> adapter, @Nullable SuggestionSource suggester) {
    }

    private final @Nullable Plugin plugin;
    private final ArgumentRegistry argumentRegistry;
    private final Map<Class<?>, ContextResolver<?>> contextResolvers = new ConcurrentHashMap<>();
    private final Map<String, String> stringProperties = new ConcurrentHashMap<>();
    private final Map<String, List<String>> listProperties = new ConcurrentHashMap<>();
    private final List<ResultRenderer> resultRenderers = new CopyOnWriteArrayList<>();

    private final Map<String, RootSlotDef> rootSlots = new ConcurrentHashMap<>();
    private final List<SlotAttachment> attachments = new CopyOnWriteArrayList<>();
    private volatile Map<String, SlotHelpIndex> helpCache = new ConcurrentHashMap<>();
    private final Map<String, List<RegistrationHandle>> ownerRegistrations = new java.util.HashMap<>();
    private final Map<String, DynamicBranchProxy> activeProxies = new ConcurrentHashMap<>();

    private final CooldownManager cooldowns;
    private final ConfirmManager confirms = new ConfirmManager();

    private volatile CommandMessages messages;
    private volatile PermissionChecker permissions;
    private volatile @Nullable ConfirmUiProvider confirmUiProvider;
    private volatile boolean lifecycleAttached;

    private AetherCommands(
            @Nullable Plugin plugin,
            CommandMessages messages,
            PermissionChecker permissions,
            @Nullable ConfirmUiProvider confirmUiProvider,
            CooldownManager cooldowns
    ) {
        this.plugin = plugin;
        this.messages = messages;
        this.argumentRegistry = new ArgumentRegistry(() -> this.messages);
        this.permissions = permissions;
        this.confirmUiProvider = confirmUiProvider;
        this.cooldowns = cooldowns;
    }

    public static Builder builder(@Nullable Plugin plugin) {
        return new Builder(plugin);
    }

    public static AetherCommands create(@Nullable Plugin plugin) {
        return builder(plugin).build();
    }

    public ArgumentRegistry types() {
        return argumentRegistry;
    }

    public <T> RegistrationHandle registerContext(Class<T> type, ContextResolver<T> resolver) {
        return registerContext("core", type, resolver);
    }

    public synchronized <T> RegistrationHandle registerContext(String ownerId, Class<T> type, ContextResolver<T> resolver) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resolver, "resolver");
        contextResolvers.put(type, resolver);
        return own(ownerId, () -> contextResolvers.remove(type, resolver), null);
    }

    public synchronized RegistrationHandle registerSuggester(String ownerId, String key, SuggestionSource source) {
        String normKey = Objects.requireNonNull(key, "key").trim().toLowerCase(Locale.ROOT);
        Predicate<SlotAttachment> affected = attachment -> usesSuggester(attachment.spec(), normKey);
        RegistrationHandle handle = own(ownerId, argumentRegistry.registerSuggester(key, source), affected);
        if (!activeProxies.isEmpty()) {
            refreshBranches(affected);
        }
        return handle;
    }

    private RegistrationHandle own(
            String ownerId,
            RegistrationHandle handle,
            @Nullable Predicate<SlotAttachment> affected
    ) {
        var registrations = ownerRegistrations.computeIfAbsent(ownerId, ignored -> new ArrayList<>());
        registrations.add(handle);
        return () -> {
            synchronized (this) {
                if (registrations.remove(handle)) {
                    handle.close();
                    if (registrations.isEmpty()) {
                        ownerRegistrations.remove(ownerId, registrations);
                    }
                    if (affected != null && !activeProxies.isEmpty()) {
                        refreshBranches(affected);
                        refreshOnlinePlayers();
                    }
                }
            }
        };
    }

    private static boolean usesSuggester(CommandSpec spec, String normKey) {
        for (CommandSpec.Segment segment : spec.segments()) {
            if (segment instanceof CommandSpec.ArgSegment arg
                    && arg.suggesterKey() != null
                    && normKey.equals(arg.suggesterKey().trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public AetherCommands property(String key, @Nullable String value) {
        if (key != null && value != null) {
            stringProperties.put(key.trim(), value);
        }
        return this;
    }

    public AetherCommands listProperty(String key, @Nullable Collection<String> values) {
        if (key != null && values != null) {
            listProperties.put(key.trim(), List.copyOf(values));
        }
        return this;
    }

    public AetherCommands resultRenderer(ResultRenderer renderer) {
        resultRenderers.add(Objects.requireNonNull(renderer, "renderer"));
        return this;
    }

    public AetherCommands messages(CommandMessages messages) {
        this.messages = Objects.requireNonNull(messages, "messages");
        return this;
    }

    public AetherCommands permissions(PermissionChecker permissions) {
        this.permissions = Objects.requireNonNull(permissions, "permissions");
        return this;
    }

    public AetherCommands confirmUi(@Nullable ConfirmUiProvider provider) {
        this.confirmUiProvider = provider;
        return this;
    }

    /**
     * Registers a {@link Command}-annotated class instance as a root command slot and attaches
     * all of its {@code @Sub} methods.
     */
    public RegistrationHandle register(Object commandContainer) {
        return register("core", commandContainer);
    }

    public RegistrationHandle register(String ownerId, Object commandContainer) {
        Objects.requireNonNull(commandContainer, "commandContainer");
        Command ann = commandContainer.getClass().getAnnotation(Command.class);
        if (ann == null) {
            throw new IllegalArgumentException(commandContainer.getClass().getName()
                    + " is missing @Command; use attachToSlot(...) for subcommand groups.");
        }
        String primary = resolveProperty(ann.name()).trim().toLowerCase(Locale.ROOT);
        if (primary.isEmpty()) {
            throw new IllegalArgumentException("Resolved @Command name is blank on " + commandContainer.getClass().getName());
        }
        List<String> aliases = resolveAliases(ann.aliases());
        String desc = resolveProperty(ann.desc());
        String perm = resolveProperty(ann.permission());
        String slotId = "root:" + primary;

        RegistrationHandle slotHandle = defineRootSlot(
                slotId,
                primary,
                aliases,
                desc.isBlank() ? null : desc,
                perm.isBlank() ? null : perm,
                ann.autoHelp(),
                ann.helpPageSize(),
                ownerId,
                Map.of()
        );
        RegistrationHandle subsHandle = attachToSlot(slotId, ownerId, commandContainer);
        return subsHandle.and(slotHandle);
    }

    /**
     * Defines an extensible named root command slot (e.g. {@code "admin"}, {@code "gm:classic"}).
     */
    public synchronized RegistrationHandle defineRootSlot(
            String slotId,
            String primaryLabel,
            Collection<String> aliases,
            @Nullable String description,
            @Nullable String explicitPermission,
            boolean autoHelp,
            int helpPageSize,
            String ownerId,
            Map<Class<?>, Object> slotAttributes
    ) {
        return defineRootSlot(slotId, primaryLabel, aliases, description, explicitPermission,
                autoHelp ? "help" : null, helpPageSize, ownerId, slotAttributes);
    }

    public synchronized RegistrationHandle defineRootSlot(
            String slotId,
            String primaryLabel,
            Collection<String> aliases,
            @Nullable String description,
            @Nullable String explicitPermission,
            @Nullable String helpPath,
            int helpPageSize,
            String ownerId,
            Map<Class<?>, Object> slotAttributes
    ) {
        String normSlot = normalizeSlot(slotId);
        String label = Objects.requireNonNull(primaryLabel, "primaryLabel").trim().toLowerCase(Locale.ROOT);
        List<String> normAliases = aliases == null ? List.of() : aliases.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.equals(label))
                .distinct()
                .toList();
        RootSlotDef def = new RootSlotDef(
                normSlot,
                label,
                normAliases,
                description,
                (explicitPermission == null || explicitPermission.isBlank()) ? null : explicitPermission.trim(),
                helpPath,
                Math.max(1, helpPageSize),
                ownerId != null && !ownerId.isBlank() ? ownerId.trim() : "core",
                slotAttributes != null ? Map.copyOf(slotAttributes) : Map.of()
        );
        rootSlots.put(normSlot, def);
        for (DynamicBranchProxy proxy : activeProxies.values()) {
            if (proxy.slotId().equals(normSlot)) {
                rebind(proxy);
            }
        }
        helpCache = new ConcurrentHashMap<>();
        return () -> {
            synchronized (this) {
                if (rootSlots.remove(normSlot, def)) {
                    detachSlotProxies(normSlot);
                    helpCache = new ConcurrentHashMap<>();
                    refreshOnlinePlayers();
                }
            }
        };
    }

    public RegistrationHandle attachToSlot(String slotId, String ownerId, Object subcommandGroup) {
        String norm = normalizeSlot(slotId);
        return attachToSlots(norm::equals, ownerId, subcommandGroup);
    }

    public RegistrationHandle attachToSlots(Predicate<String> slotFilter, String ownerId, Object subcommandGroup) {
        Objects.requireNonNull(slotFilter, "slotFilter");
        Objects.requireNonNull(subcommandGroup, "subcommandGroup");
        List<CommandSpec> specs = MethodHandleInvoker.scan(
                subcommandGroup,
                ownerId,
                contextResolvers.keySet(),
                permissions,
                this::resolveProperty
        );
        synchronized (this) {
            List<SlotAttachment> added = new ArrayList<>(specs.size());
            boolean[] swappedFlag = new boolean[1];
            boolean anySwapped = false;
            try {
                for (CommandSpec spec : specs) {
                    swappedFlag[0] = false;
                    SlotAttachment att = attachSpecLocked(slotFilter, spec, false, swappedFlag);
                    added.add(att);
                    if (swappedFlag[0]) anySwapped = true;
                }
                if (!added.isEmpty()) {
                    helpCache = new ConcurrentHashMap<>();
                    if (anySwapped) {
                        refreshOnlinePlayers();
                    }
                }
            } catch (RuntimeException ex) {
                detachAttachmentsLocked(added);
                throw ex;
            }
            return () -> {
                synchronized (this) {
                    detachAttachmentsLocked(added);
                }
            };
        }
    }

    public RegistrationHandle attachSpec(String slotId, CommandSpec spec) {
        String norm = normalizeSlot(slotId);
        return attachSpec(norm::equals, spec);
    }

    public static void registerPermission(PluginManager manager, String node, PermissionDefault def,
                                          String description, Collection<String> bundles) {
        registerPermissionHandle(manager, node, def, description, Map.of(), bundles);
    }

    public static AutoCloseable registerPermissionHandle(
            PluginManager manager,
            String node,
            PermissionDefault def,
            @Nullable String description,
            Map<String, Boolean> children,
            Collection<String> bundles
    ) {
        Objects.requireNonNull(manager, "manager");
        Objects.requireNonNull(node, "node");
        PermissionDefault effectiveDef = def != null ? def : PermissionDefault.OP;
        String effectiveDesc = description != null ? description : "";
        Permission existing = manager.getPermission(node);
        Permission created = null;
        List<String> addedChildren = new ArrayList<>();
        if (existing == null) {
            created = new Permission(node, effectiveDesc, effectiveDef,
                    children != null && !children.isEmpty() ? new LinkedHashMap<>(children) : Map.of());
            manager.addPermission(created);
        } else if (children != null && !children.isEmpty()) {
            boolean changed = false;
            for (var entry : children.entrySet()) {
                if (existing.getChildren().putIfAbsent(entry.getKey(), entry.getValue()) == null) {
                    addedChildren.add(entry.getKey());
                    changed = true;
                }
            }
            if (changed) {
                recalculatePermissibles(manager, existing);
            }
        }
        List<Permission> attachedBundles = new ArrayList<>();
        List<Permission> createdBundles = new ArrayList<>();
        if (bundles != null) {
            for (String bundle : bundles) {
                if (bundle == null || bundle.isBlank()) continue;
                Permission parent = manager.getPermission(bundle);
                if (parent == null) {
                    var bundleChildren = new LinkedHashMap<String, Boolean>();
                    bundleChildren.put(node, true);
                    Permission newParent = new Permission(bundle, PermissionDefault.FALSE, bundleChildren);
                    manager.addPermission(newParent);
                    createdBundles.add(newParent);
                } else if (parent.getChildren().putIfAbsent(node, true) == null) {
                    recalculatePermissibles(manager, parent);
                    attachedBundles.add(parent);
                }
            }
        }
        Permission createdRef = created;
        Permission existingRef = existing;
        return () -> {
            for (Permission parent : attachedBundles) {
                if (parent.getChildren().remove(node) != null) {
                    recalculatePermissibles(manager, parent);
                }
            }
            for (Permission parent : createdBundles) {
                if (parent.getChildren().remove(node) != null) {
                    recalculatePermissibles(manager, parent);
                }
                if (parent.getChildren().isEmpty()) {
                    manager.removePermission(parent);
                }
            }
            if (existingRef != null && !addedChildren.isEmpty()) {
                boolean changed = false;
                for (String child : addedChildren) {
                    if (existingRef.getChildren().remove(child) != null) {
                        changed = true;
                    }
                }
                if (changed) {
                    recalculatePermissibles(manager, existingRef);
                }
            }
            if (createdRef != null) {
                manager.removePermission(createdRef);
            }
        };
    }

    private static void recalculatePermissibles(PluginManager manager, Permission permission) {
        if (Bukkit.getServer() != null) {
            permission.recalculatePermissibles();
        } else {
            manager.recalculatePermissionDefaults(permission);
        }
    }

    public synchronized RegistrationHandle attachSpec(Predicate<String> slotFilter, CommandSpec spec) {
        SlotAttachment att = attachSpecLocked(slotFilter, spec, true, null);
        return () -> {
            synchronized (this) {
                detachAttachmentsLocked(List.of(att));
            }
        };
    }

    private SlotAttachment attachSpecLocked(
            Predicate<String> slotFilter,
            CommandSpec spec,
            boolean refreshNow,
            boolean @Nullable [] swappedOut
    ) {
        Objects.requireNonNull(slotFilter, "slotFilter");
        Objects.requireNonNull(spec, "spec");
        List<AutoCloseable> permHandles = List.of();
        if (plugin != null && !spec.permissions().isEmpty() && plugin.getServer() != null) {
            PluginManager manager = plugin.getServer().getPluginManager();
            List<AutoCloseable> registered = new ArrayList<>(spec.permissions().size());
            for (String node : spec.permissions()) {
                registered.add(registerPermissionHandle(manager, node, spec.permissionDefault(),
                        spec.permissionDescription(), Map.of(), spec.permissionBundles()));
            }
            permHandles = List.copyOf(registered);
        }
        SlotAttachment att = new SlotAttachment(slotFilter, spec, spec.ownerId(), permHandles);
        String branchKey = spec.branchKey();
        Map<DynamicBranchProxy, DynamicBranchProxy.BranchTarget> swaps = new LinkedHashMap<>();
        for (RootSlotDef slot : rootSlots.values()) {
            DynamicBranchProxy existing = activeProxies.get(proxyKey(slot.slotId(), branchKey));
            if (existing != null && slotFilter.test(slot.slotId())) {
                swaps.put(existing, createBranchTarget(slot, att));
            }
        }
        attachments.add(att);
        swaps.forEach(DynamicBranchProxy::swap);
        boolean swapped = !swaps.isEmpty();
        if (swappedOut != null) {
            swappedOut[0] = swapped;
        }
        if (refreshNow) {
            helpCache = new ConcurrentHashMap<>();
            if (swapped) {
                refreshOnlinePlayers();
            }
        }
        return att;
    }

    private void detachAttachmentsLocked(List<SlotAttachment> batch) {
        if (batch.isEmpty()) return;
        java.util.Set<SlotAttachment> targetSet = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>(batch.size()));
        targetSet.addAll(batch);
        if (!attachments.removeIf(targetSet::contains)) {
            return;
        }
        helpCache = new ConcurrentHashMap<>();
        refreshBranches(targetSet::contains);
        java.util.Set<String> clearedOwners = new java.util.HashSet<>();
        for (SlotAttachment att : batch) {
            closePermissionHandles(att.permissionHandles());
            if (clearedOwners.add(att.ownerId())) {
                confirms.clearOwner(att.ownerId());
            }
        }
        refreshOnlinePlayers();
    }

    private void closePermissionHandles(List<AutoCloseable> handles) {
        for (AutoCloseable handle : handles) {
            try {
                handle.close();
            } catch (Exception ex) {
                if (plugin != null) {
                    plugin.getSLF4JLogger().warn("Failed to unregister dynamic command permission", ex);
                }
            }
        }
    }

    /**
     * Unregisters all slots and subcommand attachments owned by {@code ownerId}, severs every
     * {@link DynamicBranchProxy} reference immediately (preventing addon ClassLoader leaks), and
     * refreshes online players' Brigadier command trees.
     */
    public synchronized int unregisterOwner(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return 0;
        }
        int removed = 0;
        for (Map.Entry<String, RootSlotDef> e : List.copyOf(rootSlots.entrySet())) {
            if (ownerId.equals(e.getValue().ownerId()) && rootSlots.remove(e.getKey(), e.getValue())) {
                detachSlotProxies(e.getKey());
                removed++;
            }
        }
        List<SlotAttachment> removedAttachments = new ArrayList<>();
        attachments.removeIf(a -> {
            if (ownerId.equals(a.ownerId())) {
                removedAttachments.add(a);
                return true;
            }
            return false;
        });
        for (SlotAttachment att : removedAttachments) {
            closePermissionHandles(att.permissionHandles());
        }
        removed += removedAttachments.size();

        var registrations = ownerRegistrations.remove(ownerId);
        if (registrations != null) {
            RegistrationHandle.composite(registrations).close();
            removed += registrations.size();
        }
        confirms.clearOwner(ownerId);
        if (removed > 0) {
            helpCache = new ConcurrentHashMap<>();
            refreshBranches(attachment -> ownerId.equals(attachment.ownerId()) || registrations != null);
            refreshOnlinePlayers();
        }
        return removed;
    }

    private void refreshBranches(Predicate<SlotAttachment> changed) {
        for (DynamicBranchProxy proxy : activeProxies.values()) {
            var target = proxy.target();
            if (!(target instanceof BoundBranch bound) || !changed.test(bound.attachment())) {
                continue;
            }
            rebind(proxy);
        }
    }

    private void rebind(DynamicBranchProxy proxy) {
        RootSlotDef slot = rootSlots.get(proxy.slotId());
        if (slot != null) {
            for (SlotAttachment attachment : attachments.reversed()) {
                if (attachment.spec().branchKey().equals(proxy.subPath()) && attachment.slotFilter().test(proxy.slotId())) {
                    try {
                        proxy.swap(createBranchTarget(slot, attachment));
                        return;
                    } catch (IllegalArgumentException ex) {
                        if (plugin != null) {
                            plugin.getLogger().warning("Unable to rebind " + proxy.subPath() + ": " + ex.getMessage());
                        }
                        break;
                    }
                }
            }
        }
        proxy.detach();
    }

    public List<CommandMeta> helpEntries(String slotId, @Nullable CommandSender viewer, @Nullable String categoryFilter) {
        return helpPage(slotId, viewer, 1, Integer.MAX_VALUE, categoryFilter).entries();
    }

    public HelpRenderer.HelpPage helpPage(
            String slotId,
            @Nullable CommandSender viewer,
            int page,
            int pageSize,
            @Nullable String categoryFilter
    ) {
        String normSlot = normalizeSlot(slotId);
        var index = helpIndex(normSlot);
        var entries = categoryFilter == null || categoryFilter.isBlank()
                ? index.entries()
                : index.categories().getOrDefault(categoryFilter.strip().toLowerCase(Locale.ROOT), List.of());
        List<CommandMeta> visible = new ArrayList<>(entries.size());
        for (IndexedHelp entry : entries) {
            visible.add(entry.meta());
        }
        return HelpRenderer.paginate(visible, viewer, permissions, page, pageSize, null);
    }

    private SlotHelpIndex helpIndex(String slotId) {
        return helpCache.computeIfAbsent(slotId, id -> {
            Map<String, CommandSpec> routes = new LinkedHashMap<>();
            for (SlotAttachment attachment : attachments) {
                if (attachment.slotFilter().test(id)) {
                    routes.put(attachment.spec().branchKey(), attachment.spec());
                }
            }
            var entries = routes.values().stream()
                    .filter(spec -> !spec.hidden() && !spec.segments().isEmpty())
                    .map(spec -> new IndexedHelp(spec.branchKey(), spec.toMeta(id)))
                    .sorted(java.util.Comparator.comparing(IndexedHelp::meta, HelpRenderer.ENTRY_ORDER))
                    .toList();
            var categories = entries.stream().collect(java.util.stream.Collectors.groupingBy(
                    entry -> entry.meta().category(), LinkedHashMap::new,
                    java.util.stream.Collectors.toUnmodifiableList()));
            return new SlotHelpIndex(entries, java.util.Collections.unmodifiableMap(categories));
        });
    }

    public void renderHelp(String slotId, CommandSender sender, int page, @Nullable String categoryFilter) {
        RootSlotDef slot = rootSlots.get(normalizeSlot(slotId));
        if (slot == null) {
            return;
        }
        renderHelp(slot.slotId(), slot.primaryLabel(), sender, page, slot.helpPageSize(), categoryFilter);
    }

    public void renderHelp(String slotId, String rootLabel, CommandSender sender, int page, int pageSize,
                           @Nullable String categoryFilter) {
        HelpRenderer.HelpPage hp = helpPage(slotId, sender, page, pageSize, categoryFilter);
        RootSlotDef slot = rootSlots.get(normalizeSlot(slotId));
        String helpPath = slot != null && slot.helpPath() != null ? slot.helpPath() : "help";
        List<net.kyori.adventure.text.event.ClickEvent> navigation = List.of();
        if (hp.totalPages() > 1 && plugin != null && sender instanceof Player player) {
            var dialog = com.aether.dialog.QuickDialogs.paper();
            navigation = dialog.choiceClicks(plugin, player, 2, java.time.Duration.ofMinutes(5),
                    button -> renderHelp(slotId, rootLabel, sender, hp.page() + (button == 0 ? -1 : 1),
                            pageSize, categoryFilter));
        }
        HelpRenderer.renderTo(sender, rootLabel, helpPath, hp, categoryFilter, messages, navigation);
    }

    boolean promptConfirmation(CommandContext context, String ownerId, int timeoutSeconds,
                               @Nullable String messageKey, Runnable onConfirm) {
        CommandSender sender = context.sender();
        String fullInput = context.fullInput();
        int timeout = Math.max(1, timeoutSeconds);
        boolean custom = messageKey != null && !messageKey.isBlank();
        CommandMessages catalog = messages;
        Locale locale = catalog.resolveLocale(sender);
        var args = TagArgs.of("seconds", timeout, "command", fullInput);
        if (plugin != null && sender instanceof Player player) {
            ConfirmUiProvider ui = confirmUiProvider;
            if (ui == null) {
                try {
                    ui = AetherCommandBridge.dialogConfirm(null);
                } catch (LinkageError ignored) {
                    ui = null;
                }
            }
            if (ui != null) {
                var token = confirms.arm(ownerId, player.getUniqueId(), fullInput, timeout, onConfirm);
                try {
                    boolean shown = ui.showConfirm(plugin, player,
                            catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_TITLE, args),
                            catalog.render(locale, custom ? messageKey : CommandMessages.KEY_CONFIRM_DIALOG_BODY, args),
                            catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_YES, args),
                            catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_NO, args),
                            timeout, token::run, token::expire);
                    if (shown) {
                        if (Bukkit.getServer() != null) {
                            Bukkit.getGlobalRegionScheduler().runDelayed(plugin, _ -> token.expire(), timeout * 20L);
                        }
                        return true;
                    }
                    token.expire();
                } catch (RuntimeException | Error failure) {
                    token.expire();
                    throw failure;
                }
            }
        }
        UUID senderId = sender instanceof Player player ? player.getUniqueId() : CONSOLE_UUID;
        if (confirms.checkOrArm(ownerId, senderId, fullInput, timeout) == null) return false;
        String chatKey = custom ? messageKey + "-chat" : CommandMessages.KEY_CONFIRM_PROMPT;
        if (custom && !catalog.hasKey(locale, chatKey)) {
            catalog.send(sender, messageKey, args);
            chatKey = CommandMessages.KEY_CONFIRM_PROMPT;
        }
        catalog.send(sender, chatKey, args);
        return true;
    }

    public boolean hasRootSlot(String slotId) {
        return rootSlots.containsKey(normalizeSlot(slotId));
    }

    public synchronized Optional<LiteralCommandNode<CommandSourceStack>> buildRootNode(String slotId) {
        RootSlotDef slot = rootSlots.get(normalizeSlot(slotId));
        if (slot == null) {
            return Optional.empty();
        }
        List<CommandTreeCompiler.CompiledBranchEntry> entries = new ArrayList<>();
        DynamicBranchProxy rootProxy = null;
        Map<String, SlotAttachment> routes = new LinkedHashMap<>();
        for (SlotAttachment attachment : attachments) {
            if (attachment.slotFilter().test(slot.slotId())) {
                routes.put(attachment.spec().branchKey(), attachment);
            }
        }
        for (SlotAttachment att : routes.values()) {
            CommandSpec spec = att.spec();
            String branchKey = spec.branchKey();
            String pKey = proxyKey(slot.slotId(), branchKey);
            DynamicBranchProxy.BranchTarget target = createBranchTarget(slot, att);
            DynamicBranchProxy proxy = activeProxies.compute(pKey, (k, prev) -> {
                if (prev != null) {
                    prev.swap(target);
                    return prev;
                }
                return new DynamicBranchProxy(slot.slotId(), branchKey, target);
            });
            if (spec.segments().isEmpty()) {
                rootProxy = proxy;
            } else {
                entries.add(new CommandTreeCompiler.CompiledBranchEntry(spec, proxy));
            }
        }

        String id = slot.slotId();
        String permission = slot.explicitPermission();
        Predicate<CommandSourceStack> rootRequires = permission != null
                ? src -> permissions.hasPermission(src.getSender(), permission)
                : null;
        LiteralArgumentBuilder<CommandSourceStack> root = CommandTreeCompiler.compileRoot(
                slot.primaryLabel(), rootRequires, rootProxy, entries, argumentRegistry);
        root.requires(root.getRequirement().and(src -> rootSlots.containsKey(id)));

        if (slot.helpPath() != null && root.getCommand() == null) {
            root.executes(ctx -> {
                renderHelp(id, ctx.getSource().getSender(), 1, null);
                return 1;
            });
        }

        if (slot.helpPath() != null && (!"help".equals(slot.helpPath()) || !hasHelpSubcommand(entries))) {
            attachAutoHelpBranch(root, id, slot.helpPath());
        }

        return Optional.of(root.build());
    }

    /**
     * Binds all registered root commands and extensible slots to Paper's {@link LifecycleEvents#COMMANDS}.
     */
    public void attachToLifecycle() {
        attachToLifecycle(Objects.requireNonNull(plugin, "Plugin is required to attach to Paper LifecycleEvents"));
    }

    public void attachToLifecycle(Plugin targetPlugin) {
        Objects.requireNonNull(targetPlugin, "targetPlugin");
        if (lifecycleAttached) {
            return;
        }
        lifecycleAttached = true;
        targetPlugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            var registrar = event.registrar();
            for (RootSlotDef slot : rootSlots.values()) {
                buildRootNode(slot.slotId()).ifPresent(node ->
                        registrar.register(node, slot.description(), slot.aliases()));
            }
        });
    }

    /**
     * Registers command trees during Paper 26.3 bootstrap ({@link io.papermc.paper.plugin.bootstrap.BootstrapContext})
     * so commands are visible to datapacks and {@code mcfunction} compilation while preserving dynamic runtime swaps.
     */
    public void attachToBootstrap(io.papermc.paper.plugin.bootstrap.BootstrapContext bootstrapContext) {
        Objects.requireNonNull(bootstrapContext, "bootstrapContext");
        if (lifecycleAttached) {
            return;
        }
        lifecycleAttached = true;
        bootstrapContext.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            var registrar = event.registrar();
            for (RootSlotDef slot : rootSlots.values()) {
                buildRootNode(slot.slotId()).ifPresent(node ->
                        registrar.register(node, slot.description(), slot.aliases()));
            }
        });
    }

    /**
     * Safely triggers {@link Player#updateCommands()} on every online player via Paper/Folia's
     * {@code EntityScheduler} so tab-completion trees reflect live unload or policy changes immediately.
     */
    public void refreshOnlinePlayers() {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (plugin != null && plugin.isEnabled()) {
                try {
                    player.getScheduler().run(plugin, t -> {
                        if (player.isOnline()) {
                            player.updateCommands();
                        }
                    }, null);
                } catch (Throwable ignored) {
                }
            } else {
                try {
                    player.updateCommands();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void attachAutoHelpBranch(LiteralArgumentBuilder<CommandSourceStack> root, String slotId, String helpPath) {
        String[] path = helpPath.split(" ");
        var help = Commands.literal(path[path.length - 1])
                .executes(ctx -> {
                    renderHelp(slotId, ctx.getSource().getSender(), 1, null);
                    return 1;
                })
                .then(Commands.argument("page", IntegerArgumentType.integer(1, 999))
                        .executes(ctx -> {
                            renderHelp(slotId, ctx.getSource().getSender(),
                                    IntegerArgumentType.getInteger(ctx, "page"), null);
                            return 1;
                        })
                        .then(Commands.argument("category", StringArgumentType.word())
                                .suggests((ctx, builder) -> Suggest.matchStrings(collectCategories(slotId, ctx.getSource().getSender()), builder))
                                .executes(ctx -> {
                                    renderHelp(slotId, ctx.getSource().getSender(),
                                            IntegerArgumentType.getInteger(ctx, "page"),
                                            StringArgumentType.getString(ctx, "category"));
                                    return 1;
                                })))
                .then(Commands.argument("category", StringArgumentType.word())
                        .suggests((ctx, builder) -> Suggest.matchStrings(collectCategories(slotId, ctx.getSource().getSender()), builder))
                        .executes(ctx -> {
                            renderHelp(slotId, ctx.getSource().getSender(),
                                    1, StringArgumentType.getString(ctx, "category"));
                            return 1;
                        }));
        for (int i = path.length - 2; i >= 0; i--) {
            help = Commands.literal(path[i]).then(help);
        }
        root.then(help);
    }

    private List<String> collectCategories(String slotId, CommandSender viewer) {
        List<String> visible = new ArrayList<>();
        var permissionResults = new java.util.HashMap<String, Boolean>();
        helpIndex(slotId).categories().forEach((category, entries) -> {
            for (IndexedHelp entry : entries) {
                if (DynamicBranchProxy.allows(entry.meta().permissions(), permission ->
                        permissionResults.computeIfAbsent(permission, node -> permissions.hasPermission(viewer, node)))) {
                    visible.add(category);
                    break;
                }
            }
        });
        return visible;
    }

    private boolean hasHelpSubcommand(List<CommandTreeCompiler.CompiledBranchEntry> entries) {
        for (var e : entries) {
            if ("help".equalsIgnoreCase(e.spec().primaryLiteral())) {
                return true;
            }
        }
        return false;
    }

    private interface BoundBranch extends DynamicBranchProxy.BranchTarget {
        SlotAttachment attachment();
    }

    private DynamicBranchProxy.BranchTarget createBranchTarget(RootSlotDef slot, SlotAttachment attachment) {
        CommandSpec spec = attachment.spec();
        String subPath = spec.branchKey();
        CommandMeta meta = spec.toMeta(slot.slotId());
        List<CompiledArg> args = new ArrayList<>();
        Map<String, Integer> indices = new LinkedHashMap<>();
        for (CommandSpec.Segment segment : spec.segments()) {
            if (segment instanceof CommandSpec.ArgSegment arg) {
                ArgumentTypeAdapter<?> adapter = argumentRegistry.resolve(arg.type(), arg.genericElementType(), arg.argMeta());
                SuggestionSource suggester = arg.suggesterOverride();
                if (suggester == null && arg.suggesterKey() != null) {
                    suggester = argumentRegistry.suggester(arg.suggesterKey());
                }
                if (suggester == null && arg.richText() == null) {
                    suggester = adapter.defaultSuggester();
                }
                indices.put(arg.name(), args.size());
                args.add(new CompiledArg(arg.name(), adapter, suggester));
            }
        }
        CompiledArg[] compiled = args.toArray(CompiledArg[]::new);
        Map<String, Integer> nameToIndex = Map.copyOf(indices);
        String commandKey = slot.slotId() + ":" + subPath;

        return new BoundBranch() {
            @Override
            public SlotAttachment attachment() {
                return attachment;
            }

            @Override
            public String ownerId() {
                return attachment.ownerId();
            }

            @Override
            public boolean isAvailable(CommandSourceStack source) {
                return !spec.isPlayerOnly() || source.getSender() instanceof Player;
            }

            @Override
            public List<String> permissions() {
                return spec.permissions();
            }

            @Override
            public boolean hideWithoutPerm() {
                return spec.hideWithoutPerm();
            }

            @Override
            public boolean hasPermission(CommandSender sender, String permission) {
                return permissions.hasPermission(sender, permission);
            }

            @Override
            public boolean hasSuggester(int argIndex) {
                return compiled[argIndex].suggester() != null;
            }

            @Override
            public int execute(com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx, int presentArgCount) throws CommandSyntaxException {
                CommandSourceStack src = brigCtx.getSource();
                CommandSender sender = src.getSender();

                if (spec.isPlayerOnly() && !(sender instanceof Player)) {
                    messages.send(sender, CommandMessages.KEY_PLAYER_ONLY, TagArgs.of("root", slot.primaryLabel()));
                    return 0;
                }
                if (!DynamicBranchProxy.allows(spec.permissions(), permission -> permissions.hasPermission(sender, permission))) {
                    messages.send(sender, CommandMessages.KEY_NO_PERMISSION, TagArgs.of("permission", String.join(" | ", spec.permissions())));
                    return 0;
                }

                CommandContext cmdCtx = context(brigCtx, presentArgCount, false);

                // 1. High-risk confirmation gate BEFORE consuming cooldown so confirmation is never self-blocked
                if (spec.confirmTimeoutSeconds() > 0 && promptConfirmation(cmdCtx, ownerId(),
                        spec.confirmTimeoutSeconds(), spec.confirmMessageKey(),
                        () -> executeAfterConfirmation(spec, meta, cmdCtx, sender, commandKey))) {
                    return 1;
                }

                return executeAfterConfirmation(spec, meta, cmdCtx, sender, commandKey);
            }

            private int executeAfterConfirmation(
                    CommandSpec spec,
                    CommandMeta meta,
                    CommandContext cmdCtx,
                    CommandSender sender,
                    String commandKey
            ) {
                long effCd = spec.cooldownMillis();
                if (effCd > 0L) {
                    boolean bypassed = spec.cooldownBypass() != null && permissions.hasPermission(sender, spec.cooldownBypass());
                    if (!bypassed) {
                        UUID subject = (spec.cooldownPerPlayer() && sender instanceof Player p) ? p.getUniqueId() : CONSOLE_UUID;
                        long remMs = cooldowns.tryAcquireRemainingMillis(subject, commandKey, effCd);
                        if (remMs > 0L) {
                            long remSecs = Math.max(1L, (remMs + 999L) / 1000L);
                            boolean zh = "zh".equalsIgnoreCase(cmdCtx.locale().getLanguage());
                            messages.send(sender, CommandMessages.KEY_COOLDOWN, TagArgs.of(
                                    "remaining", AetherTagPack.formatDuration(remSecs, zh),
                                    "seconds", remSecs
                            ));
                            return 0;
                        }
                    }
                }
                return invokeWithThreadPolicy(spec, meta, cmdCtx);
            }

            @Override
            public CompletableFuture<Suggestions> suggest(
                    int argIndex,
                    com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx,
                    SuggestionsBuilder builder
            ) {
                try {
                    return compiled[argIndex].suggester().complete(context(brigCtx, argIndex, true), builder)
                            .exceptionally(ex -> builder.build());
                } catch (CommandSyntaxException | RuntimeException ex) {
                    return builder.buildFuture();
                }
            }

            private CommandContext context(com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx,
                                           int presentArgCount, boolean partial) throws CommandSyntaxException {
                Object[] slots = presentArgCount == 0 ? EMPTY_ARGS : new Object[presentArgCount];
                for (int i = 0; i < presentArgCount; i++) {
                    CompiledArg arg = compiled[i];
                    try {
                        slots[i] = arg.adapter().extract(brigCtx, arg.name());
                    } catch (CommandSyntaxException ex) {
                        if (!partial) {
                            throw ex;
                        }
                    }
                }
                return new CommandContext(brigCtx.getSource(), brigCtx, slot.slotId(), slot.primaryLabel(),
                        messages, AetherCommands.this, ownerId(), slots, nameToIndex, slot.slotAttributes(), contextResolvers);
            }
        };
    }

    private int invokeWithThreadPolicy(CommandSpec spec, CommandMeta meta, CommandContext cmdCtx) {
        ExecThread.Policy threadPolicy = spec.threadPolicy();
        if (threadPolicy == ExecThread.Policy.CALLER || plugin == null || Bukkit.getServer() == null) {
            return invokeNow(spec, meta, cmdCtx);
        }
        switch (threadPolicy) {
            case ENTITY -> {
                Player p = cmdCtx.player();
                if (p != null) {
                    p.getScheduler().run(plugin, t -> invokeNow(spec, meta, cmdCtx), null);
                } else {
                    Bukkit.getGlobalRegionScheduler().execute(plugin, () -> invokeNow(spec, meta, cmdCtx));
                }
            }
            case GLOBAL -> Bukkit.getGlobalRegionScheduler().execute(plugin, () -> invokeNow(spec, meta, cmdCtx));
            case ASYNC -> Bukkit.getAsyncScheduler().runNow(plugin, t -> invokeNow(spec, meta, cmdCtx));
            default -> {
                return invokeNow(spec, meta, cmdCtx);
            }
        }
        return 1;
    }

    private int invokeNow(CommandSpec spec, CommandMeta meta, CommandContext cmdCtx) {
        CommandSpec.Handler handler = spec.handler();
        if (handler == null) {
            return 1;
        }
        try {
            Object rawResult = handler.handle(cmdCtx);
            return handleReturnValue(cmdCtx, meta, rawResult);
        } catch (CommandAbortException abort) {
            if (abort.component() != null) {
                cmdCtx.send(abort.component());
            } else if (abort.messageKey() != null) {
                messages.send(cmdCtx.sender(), abort.messageKey(), abort.args());
            }
            return 0;
        } catch (Throwable ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            messages.send(cmdCtx.sender(), CommandMessages.KEY_INTERNAL_ERROR, TagArgs.of("error", msg));
            if (plugin != null) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "Unhandled exception executing command /" + cmdCtx.fullInput(), ex);
            }
            return 0;
        }
    }

    private int handleReturnValue(CommandContext ctx, CommandMeta meta, @Nullable Object value) {
        if (value == null) {
            return 1;
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof Reply reply) {
            ctx.reply(reply);
            return reply.resultCode();
        }
        if (value instanceof ComponentLike comp) {
            ctx.send(comp);
            return 1;
        }
        if (value instanceof CompletableFuture<?> future) {
            future.whenComplete((res, err) -> {
                if (err != null) {
                    Throwable cause = (err instanceof java.util.concurrent.CompletionException && err.getCause() != null)
                            ? err.getCause() : err;
                    if (cause instanceof CommandAbortException abort) {
                        if (abort.component() != null) ctx.send(abort.component());
                        else if (abort.messageKey() != null) messages.send(ctx.sender(), abort.messageKey(), abort.args());
                    } else {
                        if (plugin != null) {
                            plugin.getSLF4JLogger().warn("Async command '{}' failed", meta.usage(), cause);
                        }
                        String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                        messages.send(ctx.sender(), CommandMessages.KEY_INTERNAL_ERROR, TagArgs.of("error", msg));
                    }
                } else if (res != null) {
                    handleReturnValue(ctx, meta, res);
                }
            });
            return 1;
        }
        for (ResultRenderer renderer : resultRenderers) {
            Integer code = renderer.render(ctx, value);
            if (code != null) {
                return code;
            }
        }
        return 1;
    }

    private void detachSlotProxies(String normSlot) {
        String prefix = normSlot + "::";
        for (Map.Entry<String, DynamicBranchProxy> e : activeProxies.entrySet()) {
            if (e.getKey().startsWith(prefix)) {
                e.getValue().detach();
            }
        }
    }

    private String resolveProperty(@Nullable String raw) {
        if (raw == null || raw.isEmpty() || !raw.contains("${")) {
            return raw != null ? raw : "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        int i = 0;
        int len = raw.length();
        while (i < len) {
            if (raw.charAt(i) == '$' && i + 2 < len && raw.charAt(i + 1) == '{') {
                int close = raw.indexOf('}', i + 2);
                if (close > i + 2) {
                    String key = raw.substring(i + 2, close).trim();
                    String val = stringProperties.get(key);
                    if (val != null) {
                        sb.append(val);
                        i = close + 1;
                        continue;
                    }
                }
            }
            sb.append(raw.charAt(i));
            i++;
        }
        return sb.toString();
    }

    private List<String> resolveAliases(String[] rawAliases) {
        if (rawAliases == null || rawAliases.length == 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String entry : rawAliases) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            if (trimmed.startsWith("${") && trimmed.endsWith("}")) {
                String key = trimmed.substring(2, trimmed.length() - 1).trim();
                List<String> listVal = listProperties.get(key);
                if (listVal != null) {
                    out.addAll(listVal);
                    continue;
                }
                String strVal = stringProperties.get(key);
                if (strVal != null && !strVal.isBlank()) {
                    for (String part : strVal.split(",")) {
                        if (!part.isBlank()) out.add(part.trim());
                    }
                    continue;
                }
            }
            out.add(resolveProperty(trimmed));
        }
        return out;
    }

    private static String normalizeSlot(String slotId) {
        return Objects.requireNonNull(slotId, "slotId").trim().toLowerCase(Locale.ROOT);
    }

    private static String proxyKey(String slotId, String branchKey) {
        return slotId + "::" + branchKey;
    }

    public static final class Builder {
        private final @Nullable Plugin plugin;
        private CommandMessages messages = DefaultCommandMessages.INSTANCE;
        private PermissionChecker permissions = PermissionChecker.BUKKIT;
        private @Nullable ConfirmUiProvider confirmUiProvider;
        private CooldownManager cooldowns = new CooldownManager();

        private Builder(@Nullable Plugin plugin) {
            this.plugin = plugin;
        }

        public Builder messages(CommandMessages messages) {
            this.messages = Objects.requireNonNull(messages, "messages");
            return this;
        }

        public Builder permissions(PermissionChecker permissions) {
            this.permissions = Objects.requireNonNull(permissions, "permissions");
            return this;
        }

        public Builder confirmUi(@Nullable ConfirmUiProvider provider) {
            this.confirmUiProvider = provider;
            return this;
        }

        public Builder cooldowns(CooldownManager cooldowns) {
            this.cooldowns = Objects.requireNonNull(cooldowns, "cooldowns");
            return this;
        }

        public AetherCommands build() {
            return new AetherCommands(plugin, messages, permissions, confirmUiProvider, cooldowns);
        }
    }
}
