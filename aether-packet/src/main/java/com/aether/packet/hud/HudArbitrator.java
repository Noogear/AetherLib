package com.aether.packet.hud;

import com.aether.hook.hud.ExternalHudDetector;
import com.aether.packet.AetherNettyIngress;
import com.aether.runtime.hub.AetherServiceHub;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Ecosystem-wide HUD arbitrator unifying:
 * <ul>
 *   <li>Multi-plugin prioritized ActionBar arbitration with silent PacketEvents delivery and
 *       automatic external HUD manager detection (CustomNameplates / BetterHud).</li>
 *   <li>Zero-allocation outbound external ActionBar yield detection (writing a single volatile
 *       timestamp per player when non-silent external {@code ACTION_BAR} / overlay chat packets pass).</li>
 *   <li>Delta-encoded Title packet emission with short-window exact-duplicate suppression and
 *       elision of unchanged {@code SetTitleTimes} and already-empty {@code SetTitleSubtitle} packets.</li>
 * </ul>
 */
public final class HudArbitrator implements Listener, AutoCloseable {

    public enum ChannelPriority {
        AMBIENT(0),
        PROGRESS(10),
        STATUS(20),
        TRANSIENT(30),
        CRITICAL(40);

        final int weight;
        ChannelPriority(int weight) { this.weight = weight; }
    }

    public record Slot(String channelId, ChannelPriority priority, Component content, long expiresAtNanos) {}

    /** Pluggable title delivery hook enabling silent PacketEvents delta sends and headless testing. */
    @FunctionalInterface
    public interface TitleTransport {
        void sendTitle(
                Player player,
                Component main,
                Component subtitle,
                int fadeInTicks,
                int stayTicks,
                int fadeOutTicks,
                boolean sendTimes,
                boolean sendSubtitle
        );

        TitleTransport BUKKIT = (player, main, subtitle, fadeIn, stay, fadeOut, _, _) -> {
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(fadeIn * 50L),
                    Duration.ofMillis(stay * 50L),
                    Duration.ofMillis(fadeOut * 50L));
            player.showTitle(Title.title(main, subtitle, times));
        };
    }

    private static final long KEEPALIVE_NANOS = 1_500_000_000L;
    public static final long DEFAULT_EXTERNAL_PAUSE_MS = 2500L;
    public static final long DEFAULT_TITLE_DEDUP_WINDOW_MS = 200L;

    private static final class DeliveryState {
        final String channelId;
        final Component content;
        final long deliveredAtNanos;

        DeliveryState(String channelId, Component content, long deliveredAtNanos) {
            this.channelId = channelId;
            this.content = content;
            this.deliveredAtNanos = deliveredAtNanos;
        }
    }

    private static final class TitleState {
        boolean hasTimes;
        int lastFadeIn;
        int lastStay;
        int lastFadeOut;
        boolean lastHadSubtitle;
        @Nullable Component lastMain;
        @Nullable Component lastSub;
        long lastSentAtMs = Long.MIN_VALUE;
    }

    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, Slot>> playerSlots = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeliveryState> delivered = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> externalActionBarSeenMs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, TitleState> titleStates = new ConcurrentHashMap<>();
    private final LongSupplier clockMs;
    private final TitleTransport titleTransport;
    private volatile boolean externalHudManaged;
    private volatile boolean closed;
    private final Object packetLock = new Object();
    private volatile @Nullable PacketListenerCommon outboundHandle;

    private HudArbitrator(boolean externalHudManaged, LongSupplier clockMs, @Nullable TitleTransport titleTransport) {
        this.externalHudManaged = externalHudManaged;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.titleTransport = titleTransport != null ? titleTransport : this::deliverDeltaTitle;
        if (!externalHudManaged) {
            tryAttachOutboundMonitor();
        }
    }

    /** Creates an isolated instance for headless unit tests with injectable clock and title transport. */
    public static HudArbitrator forTesting(boolean externalHudManaged, LongSupplier clockMs, TitleTransport titleTransport) {
        return new HudArbitrator(externalHudManaged, clockMs, titleTransport);
    }

    public static HudArbitrator sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(HudArbitrator.class, host -> {
            var hub = new HudArbitrator(ExternalHudDetector.isExternalHudPresent(), System::currentTimeMillis, null);
            if (Bukkit.getServer() != null && host != null) {
                Bukkit.getPluginManager().registerEvents(hub, host);
            }
            return hub;
        });
    }

    public boolean isExternalHudManaged() {
        return externalHudManaged;
    }

    /** Overrides external HUD mode (detaching/attaching the silent outbound monitor accordingly). */
    public void setExternalHudManaged(boolean enabled) {
        this.externalHudManaged = enabled;
        if (enabled) {
            detachOutboundMonitor();
        } else if (!closed) {
            tryAttachOutboundMonitor();
        }
    }

    /** Records an external plugin/vanilla ActionBar packet (safe from Netty I/O threads). */
    public void notifyExternalActionBar(UUID playerId) {
        if (playerId == null) return;
        externalActionBarSeenMs.put(playerId, clockMs.getAsLong());
    }

    /** Returns {@code true} if an external ActionBar was observed within the last {@code pauseMs} window. */
    public boolean isExternalActionBarPaused(UUID playerId, long pauseMs) {
        if (pauseMs <= 0L || playerId == null) return false;
        Long seen = externalActionBarSeenMs.get(playerId);
        return seen != null && (clockMs.getAsLong() - seen) < pauseMs;
    }

    /**
     * Publishes a prioritized ActionBar frame on a named channel and immediately delivers the
     * highest-priority active frame to the player via silent PacketEvents dispatch (or standard
     * Paper {@code sendActionBar} when an external HUD manager is active).
     */
    public void publish(Player player, String channelId, ChannelPriority priority, Component content, long ttlMillis) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(priority, "priority");
        Objects.requireNonNull(content, "content");
        UUID playerId = player.getUniqueId();
        if (!externalHudManaged && priority.weight < ChannelPriority.TRANSIENT.weight
                && isExternalActionBarPaused(playerId, DEFAULT_EXTERNAL_PAUSE_MS)) {
            return;
        }
        long now = System.nanoTime();
        long expires = now + Math.max(100L, ttlMillis) * 1_000_000L;
        var slots = playerSlots.computeIfAbsent(playerId, _ -> new ConcurrentHashMap<>());
        slots.put(channelId, new Slot(channelId, priority, content, expires));
        Slot winner = selectWinner(slots, now);
        if (winner == null) return;
        DeliveryState last = delivered.get(playerId);
        boolean winnerChanged = last == null || !winner.channelId().equals(last.channelId);
        boolean contentChanged = last == null || !Objects.equals(winner.content(), last.content);
        boolean keepaliveDue = last != null
                && winner.channelId().equals(channelId)
                && now - last.deliveredAtNanos >= KEEPALIVE_NANOS;
        if (!winnerChanged && !contentChanged && !keepaliveDue) {
            return;
        }
        deliver(player, playerId, winner.content());
        delivered.put(playerId, new DeliveryState(winner.channelId(), winner.content(), now));
    }

    /** Sends a Title with short-window exact-duplicate suppression and delta packet elision. */
    public void showTitle(
            Player player,
            @Nullable Component main,
            @Nullable Component subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks
    ) {
        showTitle(player, main, subtitle, fadeInTicks, stayTicks, fadeOutTicks, DEFAULT_TITLE_DEDUP_WINDOW_MS);
    }

    /** Sends a Title with configurable duplicate-suppression window and delta packet elision. */
    public void showTitle(
            Player player,
            @Nullable Component main,
            @Nullable Component subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            long dedupWindowMs
    ) {
        Objects.requireNonNull(player, "player");
        Component safeMain = main != null ? main : Component.empty();
        Component safeSub = subtitle != null ? subtitle : Component.empty();
        int fi = Math.max(0, fadeInTicks);
        int st = Math.max(0, stayTicks);
        int fo = Math.max(0, fadeOutTicks);
        long now = clockMs.getAsLong();
        TitleState state = titleStates.computeIfAbsent(player.getUniqueId(), _ -> new TitleState());
        boolean sendTimes;
        boolean sendSub;
        synchronized (state) {
            if (dedupWindowMs > 0L
                    && state.lastSentAtMs != Long.MIN_VALUE
                    && (now - state.lastSentAtMs) < dedupWindowMs
                    && state.lastFadeIn == fi
                    && state.lastStay == st
                    && state.lastFadeOut == fo
                    && safeMain.equals(state.lastMain)
                    && safeSub.equals(state.lastSub)) {
                return;
            }
            sendTimes = !state.hasTimes
                    || state.lastFadeIn != fi
                    || state.lastStay != st
                    || state.lastFadeOut != fo;
            boolean hasSub = !Component.empty().equals(safeSub);
            sendSub = hasSub || state.lastHadSubtitle;
            state.hasTimes = true;
            state.lastFadeIn = fi;
            state.lastStay = st;
            state.lastFadeOut = fo;
            state.lastHadSubtitle = hasSub;
            state.lastMain = safeMain;
            state.lastSub = safeSub;
            state.lastSentAtMs = now;
        }
        titleTransport.sendTitle(player, safeMain, safeSub, fi, st, fo, sendTimes, sendSub);
    }

    private void deliverDeltaTitle(
            Player player,
            Component main,
            Component subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            boolean sendTimes,
            boolean sendSubtitle
    ) {
        if (closed || !player.isOnline()) {
            TitleTransport.BUKKIT.sendTitle(player, main, subtitle, fadeInTicks, stayTicks, fadeOutTicks, sendTimes, sendSubtitle);
            return;
        }
        try {
            User user = AetherNettyIngress.user(player.getUniqueId());
            if (user == null) {
                TitleTransport.BUKKIT.sendTitle(player, main, subtitle, fadeInTicks, stayTicks, fadeOutTicks, sendTimes, sendSubtitle);
                return;
            }
            if (sendTimes) {
                user.writePacketSilently(new WrapperPlayServerSetTitleTimes(fadeInTicks, stayTicks, fadeOutTicks));
            }
            if (sendSubtitle) {
                user.writePacketSilently(new WrapperPlayServerSetTitleSubtitle(subtitle));
            }
            user.writePacketSilently(new WrapperPlayServerSetTitleText(main));
            user.flushPackets();
        } catch (Throwable ignored) {
            TitleTransport.BUKKIT.sendTitle(player, main, subtitle, fadeInTicks, stayTicks, fadeOutTicks, sendTimes, sendSubtitle);
        }
    }

    private void deliver(Player player, UUID playerId, Component content) {
        if (!externalHudManaged) {
            try {
                User user = AetherNettyIngress.user(playerId);
                if (user != null) {
                    user.sendPacketSilently(new WrapperPlayServerActionBar(content));
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        player.sendActionBar(content);
    }

    public void clear(UUID playerId, String channelId) {
        var slots = playerSlots.get(playerId);
        if (slots != null) {
            slots.remove(channelId);
            if (slots.isEmpty()) playerSlots.remove(playerId, slots);
        }
        DeliveryState last = delivered.get(playerId);
        if (last != null && last.channelId.equals(channelId)) {
            delivered.remove(playerId, last);
        }
    }

    /** Clears {@code channelId} and immediately re-delivers the next winning slot or an empty bar. */
    public void clearAndRefresh(Player player, String channelId) {
        Objects.requireNonNull(player, "player");
        UUID playerId = player.getUniqueId();
        clear(playerId, channelId);
        long now = System.nanoTime();
        var slots = playerSlots.get(playerId);
        Slot remaining = slots == null ? null : selectWinner(slots, now);
        if (remaining != null) {
            deliver(player, playerId, remaining.content());
            delivered.put(playerId, new DeliveryState(remaining.channelId(), remaining.content(), now));
        } else {
            deliver(player, playerId, Component.empty());
        }
    }

    public @Nullable Slot activeSlot(UUID playerId) {
        var slots = playerSlots.get(playerId);
        return slots == null ? null : selectWinner(slots, System.nanoTime());
    }

    private static @Nullable Slot selectWinner(ConcurrentHashMap<String, Slot> slots, long now) {
        Slot best = null;
        for (var entry : slots.entrySet()) {
            Slot s = entry.getValue();
            if (s.expiresAtNanos() <= now) {
                slots.remove(entry.getKey(), s);
                continue;
            }
            if (best == null || s.priority().weight > best.priority().weight
                    || (s.priority().weight == best.priority().weight && s.expiresAtNanos() > best.expiresAtNanos())) {
                best = s;
            }
        }
        return best;
    }

    private void tryAttachOutboundMonitor() {
        synchronized (packetLock) {
            if (outboundHandle != null || closed) return;
            try {
                var api = PacketEvents.getAPI();
                if (api == null || !api.isLoaded()) return;
                outboundHandle = api.getEventManager().registerListener(new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
                    @Override
                    public void onPacketSend(PacketSendEvent event) {
                        if (closed || externalHudManaged || event.isCancelled()) return;
                        var type = event.getPacketType();
                        if (type == Server.ACTION_BAR) {
                            var user = event.getUser();
                            UUID uuid = user != null ? user.getUUID() : null;
                            if (uuid != null) notifyExternalActionBar(uuid);
                        } else if (type == Server.SYSTEM_CHAT_MESSAGE && isSystemChatOverlayFast(event)) {
                            var user = event.getUser();
                            UUID uuid = user != null ? user.getUUID() : null;
                            if (uuid != null) notifyExternalActionBar(uuid);
                        }
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private void detachOutboundMonitor() {
        synchronized (packetLock) {
            PacketListenerCommon reg = this.outboundHandle;
            this.outboundHandle = null;
            if (reg == null) return;
            try {
                var api = PacketEvents.getAPI();
                if (api != null) api.getEventManager().unregisterListener(reg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isSystemChatOverlayFast(PacketSendEvent event) {
        try {
            var lastWrapper = event.getLastUsedWrapper();
            if (lastWrapper instanceof WrapperPlayServerSystemChatMessage existing) {
                return existing.isOverlay();
            }
            Object buf = event.getByteBuf();
            if (buf instanceof io.netty.buffer.ByteBuf nettyBuf) {
                int wi = nettyBuf.writerIndex();
                return wi > nettyBuf.readerIndex() && nettyBuf.getByte(wi - 1) != 0;
            }
            return new WrapperPlayServerSystemChatMessage(event).isOverlay();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        playerSlots.remove(id);
        delivered.remove(id);
        externalActionBarSeenMs.remove(id);
        titleStates.remove(id);
    }

    @Override
    public void close() {
        closed = true;
        detachOutboundMonitor();
        HandlerList.unregisterAll(this);
        playerSlots.clear();
        delivered.clear();
        externalActionBarSeenMs.clear();
        titleStates.clear();
    }
}
