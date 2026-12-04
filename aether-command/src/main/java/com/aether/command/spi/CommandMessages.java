package com.aether.command.spi;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Localization SPI decoupling {@code aether-command} from any specific config/message system.
 */
public interface CommandMessages {

    String KEY_PLAYER_ONLY = "aether.cmd.player-only";
    String KEY_NO_PERMISSION = "aether.cmd.no-permission";
    String KEY_COOLDOWN = "aether.cmd.cooldown";
    String KEY_CONFIRM_PROMPT = "aether.cmd.confirm-prompt";
    String KEY_CONFIRM_DIALOG_TITLE = "aether.cmd.confirm-dialog-title";
    String KEY_CONFIRM_DIALOG_BODY = "aether.cmd.confirm-dialog-body";
    String KEY_CONFIRM_DIALOG_YES = "aether.cmd.confirm-dialog-yes";
    String KEY_CONFIRM_DIALOG_NO = "aether.cmd.confirm-dialog-no";
    String KEY_DISABLED = "aether.cmd.disabled";
    String KEY_INVALID_ARG = "aether.cmd.invalid-arg";
    String KEY_RICHTEXT_RAW_TOO_LONG = "aether.cmd.richtext-raw-too-long";
    String KEY_RICHTEXT_TOO_SHORT = "aether.cmd.richtext-too-short";
    String KEY_RICHTEXT_TOO_LONG = "aether.cmd.richtext-too-long";
    String KEY_INTERNAL_ERROR = "aether.cmd.internal-error";
    String KEY_HELP_HEADER = "aether.cmd.help-header";
    String KEY_HELP_ENTRY = "aether.cmd.help-entry";
    String KEY_HELP_EMPTY = "aether.cmd.help-empty";
    String KEY_HELP_PREV = "aether.cmd.help-prev";
    String KEY_HELP_NEXT = "aether.cmd.help-next";

    Component render(Locale locale, String key, TagResolver resolver);

    boolean hasKey(Locale locale, String key);

    default @Nullable Component renderIfPresent(Locale locale, String key, TagResolver resolver) {
        return hasKey(locale, key) ? render(locale, key, resolver) : null;
    }

    default Locale resolveLocale(@Nullable CommandSender sender) {
        return sender instanceof Player p ? p.locale() : Locale.US;
    }

    default void send(CommandSender sender, String key, TagResolver resolver) {
        Component rendered = render(resolveLocale(sender), key, resolver);
        if (!rendered.equals(Component.empty())) {
            sender.sendMessage(rendered);
        }
    }
}
