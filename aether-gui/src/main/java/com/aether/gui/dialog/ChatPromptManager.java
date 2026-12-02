package com.aether.gui.dialog;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Shared chat-based text input fallback for {@link GuiPrompts} when Paper native Dialogs
 * are unavailable or chest mode is preferred. Register once as a Bukkit {@link Listener}.
 */
public final class ChatPromptManager implements Listener {

    public static final Set<String> DEFAULT_CANCEL_KEYWORDS = Set.of("cancel", "取消");

    private final Plugin plugin;
    private volatile Set<String> cancelKeywords;
    private final Map<UUID, PendingPrompt> prompts = new ConcurrentHashMap<>();

    private record PendingPrompt(Consumer<String> onSubmit, Component cancelledMessage) {
    }

    public ChatPromptManager(Plugin plugin) {
        this(plugin, DEFAULT_CANCEL_KEYWORDS);
    }

    public ChatPromptManager(Plugin plugin, Collection<String> cancelKeywords) {
        this.plugin = plugin;
        setCancelKeywords(cancelKeywords);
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

    public void prompt(
            Player player,
            Component promptMessage,
            Component cancelledMessage,
            Consumer<String> onSubmit
    ) {
        player.closeInventory();
        prompts.put(player.getUniqueId(), new PendingPrompt(onSubmit, cancelledMessage));
        player.sendMessage(promptMessage);
    }

    public void clear(UUID playerId) {
        prompts.remove(playerId);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChatPrompt(AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingPrompt pending = prompts.remove(player.getUniqueId());
        if (pending == null) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (cancelKeywords.contains(text.toLowerCase(Locale.ROOT))) {
            player.sendMessage(pending.cancelledMessage());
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
