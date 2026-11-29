package com.aether.gui.menu;

import com.aether.gui.item.GuiItems;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Locale;

/**
 * Pre-compiled action executed when a menu icon is clicked.
 */
@FunctionalInterface
public interface MenuAction {

    MenuAction NOOP = (click, session, registry) -> {};

    void execute(ItemClick click, MenuSession session, MenuRegistry registry);

    static MenuAction compile(String raw) {
        if (raw == null || raw.isBlank()) {
            return NOOP;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if ("close".equals(lower)) {
            return (click, session, registry) -> click.window().close();
        }
        if ("back".equals(lower)) {
            return (click, session, registry) -> click.window().backOrClose();
        }
        if ("refresh".equals(lower)) {
            return (click, session, registry) -> click.window().notifyUpdate(click.windowSlot());
        }

        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            String handlerId = trimmed;
            return (click, session, registry) -> registry.invokeHandler(handlerId, click, session);
        }

        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = trimmed.substring(colon + 1).trim();

        return switch (prefix) {
            case "sound" -> (click, session, registry) -> GuiItems.playClickSound(click.player(), payload);
            case "tell", "msg", "message" -> (click, session, registry) ->
                    click.player().sendMessage(GuiItems.mm(payload, session.resolvers()));
            case "open", "menu" -> (click, session, registry) -> {
                CompiledMenu target = registry.menu(payload);
                if (target != null) {
                    target.navigateFrom(click.window(), click.player(), session);
                }
            };
            case "command", "cmd", "player" -> (click, session, registry) -> {
                Player p = click.player();
                p.performCommand(payload.replace("{player}", p.getName()));
            };
            case "console" -> (click, session, registry) -> {
                Player p = click.player();
                if (Bukkit.getServer() != null) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), payload.replace("{player}", p.getName()));
                }
            };
            case "call", "action", "custom" -> (click, session, registry) ->
                    registry.invokeHandler(payload, click, session);
            default -> (click, session, registry) -> registry.invokeHandler(trimmed, click, session);
        };
    }
}
