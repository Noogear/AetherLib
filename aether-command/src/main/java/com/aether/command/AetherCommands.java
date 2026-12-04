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
import com.aether.command.spi.CommandPolicy;
import com.aether.command.spi.ConfirmUiProvider;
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
import org.bukkit.plugin.Plugin;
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
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Unified Paper 1.21.4+ / Folia command framework entry point.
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

    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);

    public record RawCommandRegistration(
            String ownerId,
            LiteralCommandNode<CommandSourceStack> node,
            @Nullable String description,
            List<String> aliases
    ) {
        public RawCommandRegistration {
            aliases = aliases != null ? List.copyOf(aliases) : List.of();
        }
    }

    private record RootSlotDef(
            String slotId,
            String primaryLabel,
            List<String> aliases,
            @Nullable String description,
            @Nullable String explicitPermission,
            boolean autoHelp,
            int helpPageSize,
            String ownerId,
            Map<Class<?>, Object> slotAttributes,
            @Nullable Supplier<LiteralArgumentBuilder<CommandSourceStack>> rawBaseBuilder
    ) {
    }

    private record SlotAttachment(
            Predicate<String> slotFilter,
            CommandSpec spec,
            String ownerId
    ) {
    }

    private record RawSlotAttachment(
            Predicate<String> slotFilter,
            CommandMeta meta,
            Function<String, @Nullable LiteralArgumentBuilder<CommandSourceStack>> factory,
            String ownerId
    ) {
    }

    private final @Nullable Plugin plugin;
    private final ArgumentRegistry argumentRegistry;
    private final Map<Class<?>, ContextResolver<?>> contextResolvers = new ConcurrentHashMap<>();
    private final Map<String, String> stringProperties = new ConcurrentHashMap<>();
    private final Map<String, List<String>> listProperties = new ConcurrentHashMap<>();
    private final List<ResultRenderer> resultRenderers = new CopyOnWriteArrayList<>();

    private final Map<String, RootSlotDef> rootSlots = new ConcurrentHashMap<>();
    private final List<SlotAttachment> attachments = new CopyOnWriteArrayList<>();
    private final List<RawSlotAttachment> rawAttachments = new CopyOnWriteArrayList<>();
    private final List<RawCommandRegistration> rawRegistrations = new CopyOnWriteArrayList<>();
    private final Map<String, DynamicBranchProxy> activeProxies = new ConcurrentHashMap<>();

    private final CooldownManager cooldowns;
    private final ConfirmManager confirms = new ConfirmManager();

    private volatile CommandMessages messages;
    private volatile PermissionChecker permissions;
    private volatile CommandPolicy policy;
    private volatile @Nullable ConfirmUiProvider confirmUiProvider;
    private volatile boolean lifecycleAttached;

    private AetherCommands(
            @Nullable Plugin plugin,
            CommandMessages messages,
            PermissionChecker permissions,
            CommandPolicy policy,
            @Nullable ConfirmUiProvider confirmUiProvider,
            CooldownManager cooldowns
    ) {
        this.plugin = plugin;
        this.messages = messages;
        this.argumentRegistry = new ArgumentRegistry(() -> this.messages);
        this.permissions = permissions;
        this.policy = policy;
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
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resolver, "resolver");
        contextResolvers.put(type, resolver);
        return () -> contextResolvers.remove(type, resolver);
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

    public AetherCommands policy(CommandPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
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
    public RegistrationHandle defineRootSlot(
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
                autoHelp,
                Math.max(1, helpPageSize),
                ownerId != null && !ownerId.isBlank() ? ownerId.trim() : "core",
                slotAttributes != null ? Map.copyOf(slotAttributes) : Map.of(),
                null
        );
        rootSlots.put(normSlot, def);
        return () -> {
            if (rootSlots.remove(normSlot, def)) {
                detachSlotProxies(normSlot);
                refreshOnlinePlayers();
            }
        };
    }

    /**
     * Escape hatch for registering a pre-built Brigadier {@link LiteralCommandNode} through the same
     * lifecycle registrar.
     */
    public RegistrationHandle registerRawNode(
            String ownerId,
            LiteralCommandNode<CommandSourceStack> node,
            @Nullable String description,
            Collection<String> aliases
    ) {
        Objects.requireNonNull(node, "node");
        String normOwner = ownerId != null && !ownerId.isBlank() ? ownerId.trim() : "core";
        RawCommandRegistration reg = new RawCommandRegistration(normOwner, node, description, aliases != null ? List.copyOf(aliases) : List.of());
        rawRegistrations.add(reg);
        return () -> rawRegistrations.remove(reg);
    }

    public List<RawCommandRegistration> rawRegistrations() {
        return List.copyOf(rawRegistrations);
    }

    /**
     * Defines an extensible root slot backed by a raw Brigadier {@link LiteralArgumentBuilder} factory.
     * Both annotated {@code @Sub} handlers, {@link CommandSpec} routes, and raw Brigadier branches can
     * attach into this slot interchangeably.
     */
    public RegistrationHandle defineRawRootSlot(
            String slotId,
            Supplier<LiteralArgumentBuilder<CommandSourceStack>> baseBuilder,
            @Nullable String description,
            Collection<String> aliases,
            String ownerId,
            Map<Class<?>, Object> slotAttributes
    ) {
        String normSlot = normalizeSlot(slotId);
        Objects.requireNonNull(baseBuilder, "baseBuilder");
        LiteralArgumentBuilder<CommandSourceStack> probe = Objects.requireNonNull(baseBuilder.get(), "baseBuilder.get()");
        String label = probe.getLiteral().trim().toLowerCase(Locale.ROOT);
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
                null,
                false,
                8,
                ownerId != null && !ownerId.isBlank() ? ownerId.trim() : "core",
                slotAttributes != null ? Map.copyOf(slotAttributes) : Map.of(),
                baseBuilder
        );
        rootSlots.put(normSlot, def);
        return () -> {
            if (rootSlots.remove(normSlot, def)) {
                detachSlotProxies(normSlot);
                refreshOnlinePlayers();
            }
        };
    }

    /**
     * Attaches a raw Brigadier subcommand branch to all root slots matching {@code slotFilter},
     * registering its {@link CommandMeta} into the unified paginated help index.
     */
    public RegistrationHandle attachRawBranch(
            Predicate<String> slotFilter,
            CommandMeta meta,
            Function<String, @Nullable LiteralArgumentBuilder<CommandSourceStack>> branchFactory
    ) {
        Objects.requireNonNull(slotFilter, "slotFilter");
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(branchFactory, "branchFactory");
        RawSlotAttachment att = new RawSlotAttachment(slotFilter, meta, branchFactory, meta.ownerId());
        rawAttachments.add(att);
        return () -> {
            if (rawAttachments.remove(att)) {
                refreshOnlinePlayers();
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
        List<RegistrationHandle> handles = new ArrayList<>(specs.size());
        for (CommandSpec spec : specs) {
            handles.add(attachSpec(slotFilter, spec));
        }
        return RegistrationHandle.composite(handles);
    }

    public RegistrationHandle attachSpec(String slotId, CommandSpec spec) {
        String norm = normalizeSlot(slotId);
        return attachSpec(norm::equals, spec);
    }

    public RegistrationHandle attachSpec(Predicate<String> slotFilter, CommandSpec spec) {
        Objects.requireNonNull(slotFilter, "slotFilter");
        Objects.requireNonNull(spec, "spec");
        SlotAttachment att = new SlotAttachment(slotFilter, spec, spec.ownerId());
        attachments.add(att);

        // Live hot-reload swap: if a proxy for this (slot, branchKey) already exists in Brigadier, swap target atomically!
        String branchKey = canonicalBranchKey(spec);
        boolean swappedAny = false;
        for (RootSlotDef slot : rootSlots.values()) {
            if (slotFilter.test(slot.slotId())) {
                String proxyKey = proxyKey(slot.slotId(), branchKey);
                DynamicBranchProxy existing = activeProxies.get(proxyKey);
                if (existing != null) {
                    existing.swap(createBranchTarget(slot, spec));
                    swappedAny = true;
                }
            }
        }
        if (swappedAny) {
            refreshOnlinePlayers();
        }

        return () -> {
            attachments.remove(att);
            boolean detachedAny = false;
            for (RootSlotDef slot : rootSlots.values()) {
                if (slotFilter.test(slot.slotId())) {
                    DynamicBranchProxy proxy = activeProxies.get(proxyKey(slot.slotId(), branchKey));
                    if (proxy != null && proxy.detachIfOwner(att.ownerId())) {
                        detachedAny = true;
                    }
                }
            }
            if (detachedAny) {
                refreshOnlinePlayers();
            }
        };
    }

    /**
     * Unregisters all slots and subcommand attachments owned by {@code ownerId}, severs every
     * {@link DynamicBranchProxy} reference immediately (preventing addon ClassLoader leaks), and
     * refreshes online players' Brigadier command trees.
     */
    public int unregisterOwner(String ownerId) {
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
        int before = attachments.size();
        attachments.removeIf(a -> ownerId.equals(a.ownerId()));
        removed += (before - attachments.size());

        int beforeRaw = rawAttachments.size();
        rawAttachments.removeIf(a -> ownerId.equals(a.ownerId()));
        removed += (beforeRaw - rawAttachments.size());

        int beforeRawRoots = rawRegistrations.size();
        rawRegistrations.removeIf(r -> ownerId.equals(r.ownerId()));
        removed += (beforeRawRoots - rawRegistrations.size());

        boolean detached = false;
        for (DynamicBranchProxy proxy : activeProxies.values()) {
            if (proxy.detachIfOwner(ownerId)) {
                detached = true;
            }
        }
        if (detached || removed > 0) {
            refreshOnlinePlayers();
        }
        return removed;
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
        List<CommandMeta> all = new ArrayList<>();
        for (SlotAttachment att : attachments) {
            if (!att.slotFilter().test(normSlot)) {
                continue;
            }
            if (att.spec().segments().isEmpty()) {
                continue;
            }
            String subPath = canonicalBranchKey(att.spec());
            if (policy.isSubcommandDisabled(normSlot, subPath)) {
                continue;
            }
            all.add(att.spec().toMeta(normSlot));
        }
        for (RawSlotAttachment rawAtt : rawAttachments) {
            if (!rawAtt.slotFilter().test(normSlot)) {
                continue;
            }
            if (policy.isSubcommandDisabled(normSlot, rawAtt.meta().literal())) {
                continue;
            }
            all.add(rawAtt.meta());
        }
        return HelpRenderer.paginate(all, viewer, permissions, page, pageSize, categoryFilter);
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
        HelpRenderer.renderTo(sender, rootLabel, hp, categoryFilter, messages);
    }

    /**
     * Reusable high-risk confirmation gate for hybrid/raw Brigadier branches: returns {@code true}
     * immediately when already armed within {@code timeoutSeconds}; otherwise shows a native Paper
     * confirmation dialog (when {@code preferDialog} is enabled and available) or sends a chat
     * prompt and returns {@code false}.
     */
    public boolean confirmOrPrompt(
            CommandSender sender,
            String fullInput,
            int timeoutSeconds,
            boolean preferDialog,
            @Nullable String promptMessageKey,
            Runnable onConfirm
    ) {
        int timeout = Math.max(1, timeoutSeconds);
        if (!promptConfirmation(sender, fullInput, timeout, preferDialog, promptMessageKey, onConfirm)) {
            onConfirm.run();
            return true;
        }
        return false;
    }

    private boolean promptConfirmation(CommandSender sender, String fullInput, int timeout, boolean preferDialog,
                                       @Nullable String messageKey, Runnable onConfirm) {
        UUID senderId = sender instanceof Player p ? p.getUniqueId() : CONSOLE_UUID;
        ConfirmManager.Confirmation token = confirms.checkOrArm(senderId, fullInput, timeout);
        if (token == null) {
            return false;
        }
        boolean custom = messageKey != null && !messageKey.isBlank();
        CommandMessages catalog = messages;
        Locale locale = catalog.resolveLocale(sender);
        var args = TagArgs.of("seconds", timeout, "command", fullInput);
        ConfirmUiProvider ui = confirmUiProvider;
        if (preferDialog && ui != null && plugin != null && sender instanceof Player player) {
            Component title = catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_TITLE, args);
            Component body = catalog.render(locale, custom ? messageKey : CommandMessages.KEY_CONFIRM_DIALOG_BODY, args);
            Component yes = catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_YES, args);
            Component no = catalog.render(locale, CommandMessages.KEY_CONFIRM_DIALOG_NO, args);
            if (ui.showConfirm(plugin, player, title, body, yes, no, timeout, () -> {
                if (token.consume()) {
                    onConfirm.run();
                }
            })) {
                return true;
            }
        }
        String chatKey = custom ? messageKey + "-chat" : CommandMessages.KEY_CONFIRM_PROMPT;
        if (custom && !catalog.hasKey(locale, chatKey)) {
            catalog.send(sender, messageKey, args);
            chatKey = CommandMessages.KEY_CONFIRM_PROMPT;
        }
        catalog.send(sender, chatKey, args);
        return true;
    }

    public Optional<LiteralCommandNode<CommandSourceStack>> buildRootNode(String slotId) {
        RootSlotDef slot = rootSlots.get(normalizeSlot(slotId));
        if (slot == null) {
            return Optional.empty();
        }
        List<CommandTreeCompiler.CompiledBranchEntry> entries = new ArrayList<>();
        DynamicBranchProxy rootProxy = null;

        for (SlotAttachment att : attachments) {
            if (!att.slotFilter().test(slot.slotId())) {
                continue;
            }
            CommandSpec spec = att.spec();
            String branchKey = canonicalBranchKey(spec);
            String pKey = proxyKey(slot.slotId(), branchKey);
            DynamicBranchProxy.BranchTarget target = createBranchTarget(slot, spec);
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

        LiteralArgumentBuilder<CommandSourceStack> root;
        if (slot.rawBaseBuilder() != null) {
            root = Objects.requireNonNull(slot.rawBaseBuilder().get(), "rawBaseBuilder.get()");
            if (!entries.isEmpty()) {
                LiteralCommandNode<CommandSourceStack> compiled = CommandTreeCompiler.compileRoot(
                        slot.primaryLabel(),
                        null,
                        null,
                        entries,
                        argumentRegistry
                ).build();
                for (var child : compiled.getChildren()) {
                    root.then(child);
                }
            }
        } else {
            Predicate<CommandSourceStack> explicitRootReq = slot.explicitPermission() != null
                    ? src -> permissions.hasPermission(src.getSender(), slot.explicitPermission())
                    : null;

            root = CommandTreeCompiler.compileRoot(
                    slot.primaryLabel(),
                    explicitRootReq,
                    rootProxy,
                    entries,
                    argumentRegistry
            );
        }

        for (RawSlotAttachment rawAtt : rawAttachments) {
            if (!rawAtt.slotFilter().test(slot.slotId())) {
                continue;
            }
            if (policy.isSubcommandDisabled(slot.slotId(), rawAtt.meta().literal())) {
                continue;
            }
            LiteralArgumentBuilder<CommandSourceStack> branch = rawAtt.factory().apply(slot.slotId());
            if (branch != null) {
                root.then(branch);
            }
        }

        // Auto-fallback root execution to help page without weakening root permission aggregation
        if (slot.autoHelp() && rootProxy == null && slot.rawBaseBuilder() == null) {
            root.executes(ctx -> {
                renderHelp(slot.slotId(), ctx.getSource().getSender(), 1, null);
                return 1;
            });
        }

        if (slot.autoHelp() && slot.rawBaseBuilder() == null && !hasHelpSubcommand(entries)) {
            attachAutoHelpBranch(root, slot);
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
            for (RawCommandRegistration raw : rawRegistrations) {
                registrar.register(raw.node(), raw.description(), raw.aliases());
            }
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

    private void attachAutoHelpBranch(LiteralArgumentBuilder<CommandSourceStack> root, RootSlotDef slot) {
        root.then(Commands.literal("help")
                .executes(ctx -> {
                    renderHelp(slot.slotId(), ctx.getSource().getSender(), 1, null);
                    return 1;
                })
                .then(Commands.argument("page", IntegerArgumentType.integer(1, 999))
                        .executes(ctx -> {
                            renderHelp(slot.slotId(), ctx.getSource().getSender(),
                                    IntegerArgumentType.getInteger(ctx, "page"), null);
                            return 1;
                        })
                        .then(Commands.argument("category", StringArgumentType.word())
                                .suggests((ctx, builder) -> Suggest.matchStrings(collectCategories(slot.slotId(), ctx.getSource().getSender()), builder))
                                .executes(ctx -> {
                                    renderHelp(slot.slotId(), ctx.getSource().getSender(),
                                            IntegerArgumentType.getInteger(ctx, "page"),
                                            StringArgumentType.getString(ctx, "category"));
                                    return 1;
                                })))
                .then(Commands.argument("category", StringArgumentType.word())
                        .suggests((ctx, builder) -> Suggest.matchStrings(collectCategories(slot.slotId(), ctx.getSource().getSender()), builder))
                        .executes(ctx -> {
                            renderHelp(slot.slotId(), ctx.getSource().getSender(),
                                    1, StringArgumentType.getString(ctx, "category"));
                            return 1;
                        })));
    }

    private List<String> collectCategories(String slotId, CommandSender viewer) {
        return helpEntries(slotId, viewer, null).stream()
                .map(CommandMeta::category)
                .distinct()
                .sorted()
                .toList();
    }

    private boolean hasHelpSubcommand(List<CommandTreeCompiler.CompiledBranchEntry> entries) {
        for (var e : entries) {
            if ("help".equalsIgnoreCase(e.spec().primaryLiteral())) {
                return true;
            }
        }
        return false;
    }

    private DynamicBranchProxy.BranchTarget createBranchTarget(RootSlotDef slot, CommandSpec spec) {
        String subPath = canonicalBranchKey(spec);
        CommandMeta meta = spec.toMeta(slot.slotId());
        Map<String, CommandSpec.ArgSegment> argSegments = new LinkedHashMap<>();
        for (CommandSpec.Segment seg : spec.segments()) {
            if (seg instanceof CommandSpec.ArgSegment a) {
                argSegments.put(a.name(), a);
            }
        }

        return new DynamicBranchProxy.BranchTarget() {
            @Override
            public String ownerId() {
                return spec.ownerId();
            }

            @Override
            public boolean testRequires(CommandSourceStack source) {
                if (policy.isSubcommandDisabled(slot.slotId(), subPath)) {
                    return false;
                }
                if (spec.isPlayerOnly() && !(source.getSender() instanceof Player)) {
                    return false;
                }
                String perm = spec.permission();
                return perm == null || permissions.hasPermission(source.getSender(), perm);
            }

            @Override
            public int execute(com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx) throws CommandSyntaxException {
                CommandSourceStack src = brigCtx.getSource();
                CommandSender sender = src.getSender();

                if (policy.isSubcommandDisabled(slot.slotId(), subPath)) {
                    messages.send(sender, CommandMessages.KEY_DISABLED, TagArgs.of("sub", subPath));
                    return 0;
                }
                if (spec.isPlayerOnly() && !(sender instanceof Player)) {
                    messages.send(sender, CommandMessages.KEY_PLAYER_ONLY, TagArgs.of("root", slot.primaryLabel()));
                    return 0;
                }
                if (spec.permission() != null && !permissions.hasPermission(sender, spec.permission())) {
                    messages.send(sender, CommandMessages.KEY_NO_PERMISSION, TagArgs.of("permission", spec.permission()));
                    return 0;
                }

                Map<String, Object> extracted = extractArguments(brigCtx, argSegments);
                CommandContext cmdCtx = new CommandContext(
                        src, brigCtx, slot.slotId(), slot.primaryLabel(),
                        messages, extracted, slot.slotAttributes(), contextResolvers
                );

                // 1. Cooldown check
                String commandKey = slot.slotId() + ":" + subPath;
                long effCd = policy.overrideCooldownMillis(commandKey, spec.cooldownMillis());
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

                // 2. High-risk confirmation gate
                if (spec.confirmTimeoutSeconds() > 0 && promptConfirmation(sender, cmdCtx.fullInput(),
                        spec.confirmTimeoutSeconds(), spec.confirmPreferDialog(), spec.confirmMessageKey(),
                        () -> invokeWithThreadPolicy(spec, meta, cmdCtx))) {
                    return 1;
                }

                return invokeWithThreadPolicy(spec, meta, cmdCtx);
            }

            @Override
            public CompletableFuture<Suggestions> suggest(
                    String argName,
                    com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx,
                    SuggestionsBuilder builder
            ) {
                CommandSpec.ArgSegment seg = argSegments.get(argName);
                if (seg == null) {
                    return builder.buildFuture();
                }
                SuggestionSource source = seg.suggesterOverride();
                if (source == null && seg.suggesterKey() != null) {
                    source = argumentRegistry.suggester(seg.suggesterKey());
                }
                if (source == null && seg.richText() == null) {
                    try {
                        ArgumentTypeAdapter<?> adapter = argumentRegistry.resolve(seg.type(), seg.genericElementType(), seg.argMeta());
                        source = adapter.defaultSuggester();
                    } catch (Throwable ignored) {
                    }
                }
                if (source == null) {
                    return builder.buildFuture();
                }
                Map<String, Object> partialArgs = extractArgumentsSafe(brigCtx, argSegments);
                CommandContext cmdCtx = new CommandContext(
                        brigCtx.getSource(), brigCtx, slot.slotId(), slot.primaryLabel(),
                        messages, partialArgs, slot.slotAttributes(), contextResolvers
                );
                return source.suggest(cmdCtx, builder.getRemainingLowerCase())
                        .thenCompose(items -> Suggest.match(items != null ? items : List.of(), builder))
                        .exceptionally(ex -> builder.build());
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
            int code = handleReturnValue(cmdCtx, meta, rawResult);
            policy.onAudit(cmdCtx, meta, code > 0, null);
            return code;
        } catch (CommandAbortException abort) {
            if (abort.component() != null) {
                cmdCtx.send(abort.component());
            } else if (abort.messageKey() != null) {
                messages.send(cmdCtx.sender(), abort.messageKey(), abort.args());
            }
            policy.onAudit(cmdCtx, meta, false, abort);
            return 0;
        } catch (Throwable ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            messages.send(cmdCtx.sender(), CommandMessages.KEY_INTERNAL_ERROR, TagArgs.of("error", msg));
            policy.onAudit(cmdCtx, meta, false, ex);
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
                        String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
                        messages.send(ctx.sender(), CommandMessages.KEY_INTERNAL_ERROR, TagArgs.of("error", msg));
                    }
                    policy.onAudit(ctx, meta, false, cause);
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

    private Map<String, Object> extractArguments(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx,
            Map<String, CommandSpec.ArgSegment> argSegments
    ) throws CommandSyntaxException {
        if (argSegments.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>(argSegments.size());
        for (CommandSpec.ArgSegment seg : argSegments.values()) {
            if (!hasBrigadierArg(brigCtx, seg.name())) {
                continue;
            }
            ArgumentTypeAdapter<?> adapter = argumentRegistry.resolve(seg.type(), seg.genericElementType(), seg.argMeta());
            Object val = adapter.extract(brigCtx, seg.name());
            if (val != null) {
                out.put(seg.name(), val);
            }
        }
        return out;
    }

    private Map<String, Object> extractArgumentsSafe(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> brigCtx,
            Map<String, CommandSpec.ArgSegment> argSegments
    ) {
        if (argSegments.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>(argSegments.size());
        for (CommandSpec.ArgSegment seg : argSegments.values()) {
            if (!hasBrigadierArg(brigCtx, seg.name())) {
                continue;
            }
            try {
                ArgumentTypeAdapter<?> adapter = argumentRegistry.resolve(seg.type(), seg.genericElementType(), seg.argMeta());
                Object val = adapter.extract(brigCtx, seg.name());
                if (val != null) {
                    out.put(seg.name(), val);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean hasBrigadierArg(
            com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx,
            String name
    ) {
        try {
            ctx.getArgument(name, Object.class);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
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

    private static String canonicalBranchKey(CommandSpec spec) {
        if (spec.segments().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < spec.segments().size(); i++) {
            if (i > 0) sb.append('/');
            CommandSpec.Segment s = spec.segments().get(i);
            if (s instanceof CommandSpec.LiteralSegment lit) {
                sb.append(lit.literal().toLowerCase(Locale.ROOT));
            } else if (s instanceof CommandSpec.ArgSegment arg) {
                sb.append('{').append(arg.name()).append('}');
            }
        }
        return sb.toString();
    }

    private static String proxyKey(String slotId, String branchKey) {
        return slotId + "::" + branchKey;
    }

    public static final class Builder {
        private final @Nullable Plugin plugin;
        private CommandMessages messages = DefaultCommandMessages.INSTANCE;
        private PermissionChecker permissions = PermissionChecker.BUKKIT;
        private CommandPolicy policy = CommandPolicy.ALLOW_ALL;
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

        public Builder policy(CommandPolicy policy) {
            this.policy = Objects.requireNonNull(policy, "policy");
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
            return new AetherCommands(plugin, messages, permissions, policy, confirmUiProvider, cooldowns);
        }
    }
}
