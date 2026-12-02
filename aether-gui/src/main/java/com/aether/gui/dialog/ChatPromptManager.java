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

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Shared chat-based text input fallback for {@link GuiPrompts} when Paper native Dialogs
 * are unavailable or chest mode is preferred. Register once as a Bukkit {@link Listener}.
 */
public final class ChatPromptManager implements Listener {

    private final Plugin plugin;
    private final Map<UUID, PendingPrompt> prompts = new ConcurrentHashMap<>();

    private record PendingPrompt(Consumer<String> onSubmit, Component cancelledMessage) {
    }

    public ChatPromptManager(Plugin plugin) {
        this.plugin = plugin;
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
        if (text.equalsIgnoreCase("cancel") || text.equals("取消")) {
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
