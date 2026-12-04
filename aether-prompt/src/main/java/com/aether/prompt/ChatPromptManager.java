package com.aether.prompt;

import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import com.aether.text.SanitizedText;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Sparrow-free chat text input manager supporting cancel keywords, Folia entity-scheduled timeouts,
 * and integrated {@link SafeMiniMessage} sanitization for rich user input.
 */
public final class ChatPromptManager implements Listener {

    public static final Set<String> DEFAULT_CANCEL_KEYWORDS = Set.of("cancel", "取消");
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    private final Plugin plugin;
    private volatile Set<String> cancelKeywords;
    private volatile long timeoutMs = DEFAULT_TIMEOUT.toMillis();
    private final Map<UUID, PendingPrompt> prompts = new ConcurrentHashMap<>();

    private record PendingPrompt(
            Consumer<String> onSubmit,
            Component cancelledMessage,
            @Nullable Runnable onCancel,
            long expiresAtMs
    ) {
        boolean isExpired(long now) {
            return expiresAtMs > 0L && now >= expiresAtMs;
        }
    }

    public ChatPromptManager(Plugin plugin) {
        this(plugin, DEFAULT_CANCEL_KEYWORDS, DEFAULT_TIMEOUT);
    }

    public ChatPromptManager(Plugin plugin, Collection<String> cancelKeywords) {
        this(plugin, cancelKeywords, DEFAULT_TIMEOUT);
    }

    public ChatPromptManager(Plugin plugin, Collection<String> cancelKeywords, Duration timeout) {
        this.plugin = plugin;
        setCancelKeywords(cancelKeywords);
        setTimeout(timeout);
    }

    public void setCancelKeywords(Collection<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            this.cancelKeywords = DEFAULT_CANCEL_KEYWORDS;
            return;
        }
        this.cancelKeywords = keywords.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(k -> k.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    public Set<String> cancelKeywords() {
        return cancelKeywords;
    }

    public void setTimeout(@Nullable Duration timeout) {
        this.timeoutMs = (timeout != null && !timeout.isNegative()) ? timeout.toMillis() : 0L;
    }

    public Duration timeout() {
        return Duration.ofMillis(timeoutMs);
    }

    public void prompt(
            Player player,
            Component promptMessage,
            Component cancelledMessage,
            Consumer<String> onSubmit
    ) {
        prompt(player, promptMessage, cancelledMessage, null, onSubmit);
    }

    public void prompt(
            Player player,
            Component promptMessage,
            Component cancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<String> onSubmit
    ) {
        player.closeInventory();
        long ttl = this.timeoutMs;
        long expiresAt = ttl > 0L ? System.currentTimeMillis() + ttl : 0L;
        PendingPrompt entry = new PendingPrompt(onSubmit, cancelledMessage, onCancel, expiresAt);
        UUID pid = player.getUniqueId();
        prompts.put(pid, entry);
        player.sendMessage(promptMessage);
        if (ttl > 0L && plugin != null && plugin.isEnabled()) {
            long ticks = Math.max(20L, ttl / 50L);
            try {
                player.getScheduler().runDelayed(plugin, t -> {
                    if (prompts.remove(pid, entry) && player.isOnline()) {
                        player.sendMessage(entry.cancelledMessage());
                        if (entry.onCancel() != null) {
                            entry.onCancel().run();
                        }
                    }
                }, null, ticks);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Prompts the player in chat and validates/sanitizes the input through {@link SafeMiniMessage}.
     */
    public void promptSanitized(
            Player player,
            SafeProfile profile,
            int minVisibleLength,
            int maxVisibleLength,
            int maxRawLength,
            Component promptMessage,
            Component cancelledMessage,
            @Nullable Runnable onCancel,
            Consumer<SanitizedText> onValid,
            BiConsumer<Player, SafeMiniMessage.ParseOutcome> onInvalid
    ) {
        prompt(player, promptMessage, cancelledMessage, onCancel, raw -> {
            SafeMiniMessage.ParseOutcome outcome = SafeMiniMessage.parseAndValidate(
                    profile, raw, minVisibleLength, maxVisibleLength, maxRawLength
            );
            if (outcome.isOk() && outcome.text() != null) {
                onValid.accept(outcome.text());
            } else if (onInvalid != null) {
                onInvalid.accept(player, outcome);
            }
        });
    }

    public void clear(UUID playerId) {
        prompts.remove(playerId);
    }

    public void clearAll() {
        prompts.clear();
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChatPrompt(AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingPrompt pending = prompts.remove(player.getUniqueId());
        if (pending == null) {
            return;
        }
        if (pending.isExpired(System.currentTimeMillis())) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (cancelKeywords.contains(text.toLowerCase(Locale.ROOT))) {
            player.sendMessage(pending.cancelledMessage());
            if (pending.onCancel() != null) {
                player.getScheduler().run(plugin, t -> {
                    if (player.isOnline()) {
                        pending.onCancel().run();
                    }
                }, null);
            }
            return;
        }
        player.getScheduler().run(plugin, t -> {
            if (player.isOnline()) {
                pending.onSubmit().accept(text);
            }
        }, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        prompts.remove(event.getPlayer().getUniqueId());
    }
}
