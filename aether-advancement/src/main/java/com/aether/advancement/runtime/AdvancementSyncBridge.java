package com.aether.advancement.runtime;

import com.aether.action.ActionResult;
import com.aether.advancement.AdvancementService.NodeView;
import com.aether.advancement.config.AdvancementValidator.Catalog;
import com.aether.advancement.config.DeclarativeAdvancementLoader.Settings;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.storage.AdvancementStorage.Profile;
import com.aether.config.paper.MessageBundle;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemMatcher;
import com.aether.packet.AetherNettyIngress;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.packet.advancement.AdvancementNodeSpec;
import com.aether.packet.advancement.AdvancementTabEvent;
import com.aether.packet.advancement.PacketAdvancementService;
import com.aether.packet.hud.HudArbitrator;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.text.TagArgs;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAdvancements;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public final class AdvancementSyncBridge implements AutoCloseable {
    private static final String NAMESPACE = "aether_advancement";
    private static final Set<ResourceLocation> VANILLA_ROOTS = Stream
            .of("story/root", "nether/root", "end/root", "adventure/root", "husbandry/root")
            .map(ResourceLocation::minecraft)
            .collect(Collectors.toUnmodifiableSet());

    private record DisplayKey(Locale locale, String id, boolean isTab, boolean silhouette) {}
    private record RenderedDisplay(Component title, Component detail, ItemStack icon) {}

    private final Plugin host;
    private final MessageBundle messages;
    private final PacketAdvancementService packets;
    private final PacketDispatcher dispatcher;
    private final AetherScheduler scheduler;
    private final HudArbitrator hudArbitrator;
    private final @Nullable AutoCloseable tabs;
    private volatile @Nullable PacketListenerCommon filterHandle;
    private final AtomicLong toastSeq = new AtomicLong();

    private final ConcurrentHashMap<UUID, Set<String>> completed = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ItemStack> icons = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<DisplayKey, RenderedDisplay> displayCache = new ConcurrentHashMap<>();

    private volatile Map<String, String> rootIds = Map.of();
    private volatile Map<String, String> tabHints = Map.of();
    private volatile boolean hideVanillaTabs;
    private volatile long itemEpoch;
    private volatile long messageVersion;

    public AdvancementSyncBridge(Plugin host, MessageBundle messages) {
        this.host = host;
        this.messages = messages;
        this.packets = PacketAdvancementService.sharedOrLocal(host);
        this.dispatcher = PacketDispatcher.sharedOrLocal(host);
        this.scheduler = new AetherScheduler(host);
        this.hudArbitrator = HudArbitrator.sharedOrLocal(host);
        this.tabs = packets.registerTabListener(event -> {
            if (event.action() != AdvancementTabEvent.Action.OPENED_TAB || event.tabId() == null) return;
            String hint = tabHints.get(event.tabId());
            if (hint == null) return;
            var player = host.getServer().getPlayer(event.playerId());
            if (player != null) {
                scheduler.runForEntity(player, () -> {
                    if (!player.isOnline()) return;
                    Locale locale = messages.resolveLocale(player);
                    Component rendered = displayCache.computeIfAbsent(
                            new DisplayKey(locale, "hint:" + event.tabId(), true, false),
                            _ -> new RenderedDisplay(render(locale, hint, Map.of()), null, null)).title();
                    hudArbitrator.publish(player, "advancement_tab_hint",
                            HudArbitrator.ChannelPriority.PROGRESS, rendered, 2_500L);
                }, null);
            }
        });
    }

    private static PacketListenerAbstract createFilterListener() {
        return new PacketListenerAbstract() {
            @Override
            public void onPacketSend(PacketSendEvent event) {
                if (!event.getPacketType().equals(PacketType.Play.Server.UPDATE_ADVANCEMENTS)) return;
                var packet = new WrapperPlayServerUpdateAdvancements(event);
                var existingAdditions = packet.getAddedAdvancements();
                var existingProgress = packet.getProgress();
                boolean hasVanilla = false;
                for (var holder : existingAdditions) {
                    if (vanilla(holder.getIdentifier())) {
                        hasVanilla = true;
                        break;
                    }
                }
                if (!hasVanilla) {
                    for (var key : existingProgress.keySet()) {
                        if (vanilla(key)) {
                            hasVanilla = true;
                            break;
                        }
                    }
                }
                if (!hasVanilla) return;
                var additions = existingAdditions.stream().filter(holder -> !vanilla(holder.getIdentifier())).toList();
                var progress = new LinkedHashMap<>(existingProgress);
                progress.keySet().removeIf(AdvancementSyncBridge::vanilla);
                if (!packet.isReset() && additions.isEmpty()
                        && packet.getRemovedAdvancements().isEmpty() && progress.isEmpty()) {
                    event.setCancelled(true);
                    return;
                }
                packet.setAddedAdvancements(additions);
                packet.setProgress(progress);
                event.markForReEncode(true);
            }
        };
    }

    private void attachFilter() {
        if (filterHandle != null) return;
        var peApi = PacketEvents.getAPI();
        if (peApi == null) return;
        filterHandle = peApi.getEventManager().registerListener(createFilterListener());
    }

    private void detachFilter() {
        PacketListenerCommon handle = this.filterHandle;
        this.filterHandle = null;
        if (handle == null) return;
        try {
            var peApi = PacketEvents.getAPI();
            if (peApi != null) peApi.getEventManager().unregisterListener(handle);
        } catch (Throwable ignored) {
        }
    }

    private static boolean vanilla(ResourceLocation id) {
        return id.getNamespace().equals("minecraft");
    }

    public void configure(Catalog catalog, boolean hidden) {
        boolean wasHidden = hideVanillaTabs;
        boolean enabling = hidden && !wasHidden;
        boolean disabling = !hidden && wasHidden;
        hideVanillaTabs = hidden;
        if (enabling) attachFilter();
        else if (disabling) detachFilter();
        var roots = new HashMap<String, String>(catalog.tabs().size());
        var hints = new HashMap<String, String>();
        for (var tab : catalog.tabs().values()) {
            String rootId = tab.rootPacketId();
            roots.put(tab.id(), rootId);
            if (!tab.tabHint().isBlank()) hints.put(rootId, tab.tabHint());
        }
        rootIds = Map.copyOf(roots);
        tabHints = Map.copyOf(hints);
        displayCache.clear();
        if (enabling && host.getServer() != null) {
            var users = new ArrayList<User>();
            for (var player : host.getServer().getOnlinePlayers()) {
                var user = AetherNettyIngress.user(player.getUniqueId());
                if (user != null) users.add(user);
            }
            if (!users.isEmpty()) {
                dispatcher.broadcastSharedPacket(users,
                        new WrapperPlayServerUpdateAdvancements(false, List.of(), VANILLA_ROOTS, Map.of(), false));
            }
        }
    }

    public Component render(Player player, String text) {
        return render(messages.resolveLocale(player), text, Map.of());
    }

    public Component render(Player player, String text, Map<String, String> vars) {
        return render(messages.resolveLocale(player), text, vars);
    }

    public Component render(Locale locale, String text, Map<String, String> vars) {
        if (vars == null || vars.isEmpty()) {
            return messages.deserialize(text, messages.asLangTagResolver(locale));
        }
        var varResolver = TagArgs.fromMap(vars);
        return messages.deserialize(text, messages.asLangTagResolver(locale, varResolver), varResolver);
    }

    private void ensureCachesFresh() {
        long epoch = CustomItemRegistry.epoch();
        if (epoch != itemEpoch) {
            icons.clear();
            displayCache.clear();
            itemEpoch = epoch;
        }
        long version = messages.version();
        if (version != messageVersion) {
            displayCache.clear();
            messageVersion = version;
        }
    }

    public ItemStack icon(String spec) {
        ensureCachesFresh();
        return icons.computeIfAbsent(spec, id -> {
            var stack = ItemMatcher.item(id);
            if (stack == null) stack = new org.bukkit.inventory.ItemStack(Material.BOOK);
            return SpigotConversionUtil.fromBukkitItemStack(stack);
        });
    }

    public ActionResult toast(@Nullable Player player, String encoded) {
        String[] fields = encoded.split("\\|", 4);
        if (player == null || fields.length != 4) return ActionResult.fail("INVALID_TOAST", null);
        AdvancementFrame frame;
        try {
            frame = AdvancementFrame.valueOf(fields[0].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            return ActionResult.fail("INVALID_FRAME", null);
        }
        packets.sendToast(player, nextToastId(), render(player, fields[2]),
                render(player, fields[3]), icon(fields[1].trim()), frame);
        return ActionResult.CONTINUE;
    }

    private String nextToastId() {
        return "aether:toast/" + toastSeq.incrementAndGet();
    }

    public void sync(Player player, Catalog catalog, Settings settings, List<NodeView> nodes, Profile profile, boolean toast) {
        sync(player, catalog, settings, nodes, profile, toast, AdvancementTabDef::enabled, AdvancementNodeDef::enabled);
    }

    public void sync(Player player, Catalog catalog, Settings settings, List<NodeView> nodes, Profile profile,
                     boolean toast, Predicate<AdvancementTabDef> tabEnabled, Predicate<AdvancementNodeDef> nodeEnabled) {
        Map<String, NodeView> views = new HashMap<>();
        Set<String> done = new HashSet<>();
        Set<String> ancestorOfDone = new HashSet<>();
        for (NodeView view : nodes) {
            var node = view.node();
            var tab = catalog.tabs().get(node.tabId());
            if (tab == null || !tabEnabled.test(tab) || !nodeEnabled.test(node)) continue;
            views.put(node.id(), view);
            if (view.done()) done.add(node.id());
        }
        for (NodeView view : nodes.reversed()) {
            String id = view.node().id();
            if (done.contains(id) || ancestorOfDone.contains(id)) ancestorOfDone.addAll(view.node().parents());
        }
        Set<String> seen = new HashSet<>();
        for (NodeView view : views.values()) {
            var node = view.node();
            var tab = catalog.tabs().get(node.tabId());
            if (view.owner() == null || tab.discoverOnTrigger() && !profile.discovered().contains(tab.id()) && !view.done()) {
                continue;
            }
            String parent = node.primaryParent();
            var parentView = views.get(parent);
            String grandparent = parentView == null ? null : parentView.node().primaryParent();
            boolean visible = switch (node.visibility()) {
                case ALWAYS -> true;
                case HIDDEN -> view.done() || ancestorOfDone.contains(node.id());
                case PARENT_GRANTED -> view.done() || done.contains(parent) || ancestorOfDone.contains(node.id());
                case VANILLA -> parent == null || view.done() || ancestorOfDone.contains(node.id())
                        || done.contains(parent) || done.contains(grandparent);
            };
            if (visible) seen.add(node.id());
        }
        ensureCachesFresh();
        Locale locale = messages.resolveLocale(player);
        var desired = new ArrayList<AdvancementNodeSpec>();
        Set<String> old = completed.put(player.getUniqueId(), Set.copyOf(done));
        Map<String, String> roots = rootIds;
        for (var tab : catalog.tabs().values()) {
            if (!tabEnabled.test(tab)) continue;
            var children = catalog.tabNodes().getOrDefault(tab.id(), List.of());
            if (children.stream().noneMatch(node -> seen.contains(node.id()))) continue;
            String root = roots.getOrDefault(tab.id(), tab.rootPacketId());
            var tabDisplay = displayCache.computeIfAbsent(new DisplayKey(locale, tab.id(), true, false), _ ->
                    new RenderedDisplay(render(locale, tab.title(), Map.of()), render(locale, tab.tabHint(), Map.of()),
                            icon(tab.icon())));
            desired.add(AdvancementNodeSpec.builder(root).title(tabDisplay.title())
                    .description(tabDisplay.detail()).icon(tabDisplay.icon()).background(tab.background())
                    .progress(1, 1).position(0, 0).build());
            for (var node : children) {
                if (!seen.contains(node.id())) continue;
                var view = views.get(node.id());
                var placed = catalog.positions().get(node.id());
                String parent = placed.primaryParentId();
                boolean silhouette = node.silhouette() && !view.done();
                var display = displayCache.computeIfAbsent(new DisplayKey(locale, node.id(), false, silhouette), _ -> {
                    Component title = render(locale, silhouette ? "<lang:advancement.silhouette.title>" : node.title(),
                            node.templateVars());
                    Component detail = render(locale, silhouette ? node.silhouetteHint() : node.description(),
                            node.templateVars());
                    if (!silhouette) {
                        for (String requirement : node.parents()) {
                            if (requirement.equals(parent)) continue;
                            var required = catalog.nodes().get(requirement);
                            if (required == null) continue;
                            var prereq = messages.deserialize("<lang:advancement.prerequisite>",
                                    messages.asLangTagResolver(locale, MessageBundle.component("node",
                                            render(locale, required.title(), required.templateVars()))));
                            detail = detail.append(Component.newline()).append(prereq);
                        }
                    }
                    return new RenderedDisplay(title, detail, icon(silhouette ? settings.silhouetteIcon() : node.icon()));
                });
                double target = view.target();
                int total = (int) Math.clamp(Math.ceil(target), 1, 100);
                int progress = view.done() ? total
                        : Math.min(total - 1, (int) Math.floor(total * (view.current() / target)));
                desired.add(AdvancementNodeSpec.builder(node.id()).parent(parent != null && seen.contains(parent) ? parent : root)
                        .title(display.title()).description(display.detail()).icon(display.icon()).frame(node.frame())
                        .position(placed.x() + tab.spacing().x(), placed.y()).progress(progress, total)
                        .completedEpochMs(view.done() ? view.progress().completedAt() : 1).build());
                if (toast && view.done() && old != null && !old.contains(node.id())) {
                    packets.sendToast(player, nextToastId(), display.title(), display.detail(),
                            display.icon(), node.frame());
                }
            }
        }
        packets.syncNamespace(player, NAMESPACE, desired, false);
    }

    public void announce(Player actor, String node) {
        announce(actor, node, Map.of());
    }

    public void announce(Player actor, String node, Map<String, String> vars) {
        if (host.getServer() == null) return;
        String name = actor.getName();
        var renderedByLocale = new ConcurrentHashMap<Locale, Component>();
        scheduler.runGlobal(() -> host.getServer().getOnlinePlayers().forEach(viewer ->
                scheduler.runForEntity(viewer, () -> {
                    Locale locale = messages.resolveLocale(viewer);
                    Component rendered = renderedByLocale.computeIfAbsent(locale, l -> render(l, node, vars));
                    messages.send(viewer, "advancement.announced",
                            MessageBundle.component("node", rendered),
                            MessageBundle.unparsed("player_name", name));
                }, null)));
    }

    public void forget(UUID player) {
        completed.remove(player);
    }

    @Override
    public void close() {
        detachFilter();
        if (tabs != null) {
            try {
                tabs.close();
            } catch (Exception error) {
                host.getSLF4JLogger().warn("Failed to close advancement tab listener", error);
            }
        }
        completed.clear();
        icons.clear();
        displayCache.clear();
    }
}
