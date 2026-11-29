package com.aether.gui.trmenu;

import com.aether.gui.item.GuiItems;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Objects;

/**
 * Pre-compiled zero-parsing action executed when a TrMenu-style icon is clicked.
 *
 * <p>Supported action prefixes (case-insensitive):
 * <ul>
 *   <li>{@code close} — closes the active Sparrow-UI window</li>
 *   <li>{@code back} — navigates back in the Sparrow-UI window stack (or closes if root)</li>
 *   <li>{@code refresh} — triggers an immediate re-render of the clicked slot</li>
 *   <li>{@code sound: <key[:volume[:pitch]]>} — plays an Adventure sound</li>
 *   <li>{@code tell: <minimessage>} — sends a MiniMessage formatted line to the viewer</li>
 *   <li>{@code open: <menuId>} — navigates to another compiled menu in {@link TrMenuRegistry}</li>
 *   <li>{@code command: <cmd>} — executes a command as the player</li>
 *   <li>{@code console: <cmd>} — executes a command as console ({@code {player}} replaced)</li>
 *   <li>{@code call: <handlerId>} / {@code action: <handlerId>} — invokes a Java handler registered on {@link TrMenuRegistry}</li>
 * </ul>
 */
@FunctionalInterface
public interface TrAction {

    TrAction NOOP = (click, session, registry) -> {};

    void execute(ItemClick click, MenuSessionData session, TrMenuRegistry registry);

    static TrAction compile(String raw) {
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
                CompiledTrMenu target = registry.menu(payload);
                if (target != null) {
                    target.navigateFrom(click.window(), click.player(), session);
                }
            };
            case "command", "cmd", "player" -> (click, session, registry) -> {
                Player p = click.player();
                String cmd = payload.replace("{player}", p.getName());
                p.performCommand(cmd);
            };
            case "console" -> (click, session, registry) -> {
                Player p = click.player();
                String cmd = payload.replace("{player}", p.getName());
                if (Bukkit.getServer() != null) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                }
            };
            case "call", "action", "js", "custom" -> (click, session, registry) ->
                    registry.invokeHandler(payload, click, session);
            default -> {
                Objects.requireNonNull(prefix);
                yield (click, session, registry) -> registry.invokeHandler(trimmed, click, session);
            }
        };
    }
}
