package com.aether.command.bridge;

import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.ConfirmUiProvider;
import com.aether.command.spi.DefaultCommandMessages;
import com.aether.command.spi.ResultRenderer;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.extension.OperationResult;
import com.aether.dialog.DialogPresenter;
import com.aether.dialog.QuickDialogs;
import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Optional zero-coupling bridges connecting {@code aether-command} v2 with {@code aether-config},
 * {@code aether-dialog}, and {@code aether-extension}.
 */
public final class AetherCommandBridge {

    private static final String CMD_PREFIX = "aether.cmd.";

    private AetherCommandBridge() {
    }

    /**
     * Adapts a {@link MessageBundle} to {@link CommandMessages}, automatically falling back to
     * {@link DefaultCommandMessages} for built-in framework keys not overridden in the plugin's
     * language files.
     */
    public static CommandMessages messages(MessageBundle bundle) {
        return messages(bundle, Map.of());
    }

    public static CommandMessages messages(MessageBundle bundle, Map<String, String> keyAliases) {
        Objects.requireNonNull(bundle, "bundle");
        Map<String, String> aliases = Map.copyOf(keyAliases);
        return new CommandMessages() {
            @Override
            public Component render(Locale locale, String key, TagResolver resolver) {
                String resolvedKey = resolveKey(locale, key);
                return resolvedKey != null
                        ? bundle.render(locale, resolvedKey, resolver)
                        : DefaultCommandMessages.INSTANCE.render(locale, key, resolver);
            }

            @Override
            public boolean hasKey(Locale locale, String key) {
                return resolveKey(locale, key) != null || DefaultCommandMessages.INSTANCE.hasKey(locale, key);
            }

            @Override
            public @Nullable Component renderIfPresent(Locale locale, String key, TagResolver resolver) {
                String resolvedKey = resolveKey(locale, key);
                return resolvedKey != null
                        ? bundle.render(locale, resolvedKey, resolver)
                        : DefaultCommandMessages.INSTANCE.renderIfPresent(locale, key, resolver);
            }

            @Override
            public Locale resolveLocale(@Nullable CommandSender sender) {
                return bundle.resolveLocale(sender instanceof Player player ? player : null);
            }

            @Override
            public void send(CommandSender sender, String key, TagResolver resolver) {
                Locale locale = resolveLocale(sender);
                String resolvedKey = resolveKey(locale, key);
                if (resolvedKey != null) {
                    bundle.send(sender, locale, resolvedKey, resolver);
                    return;
                }
                Component body = DefaultCommandMessages.INSTANCE.render(locale, key, resolver);
                if (!body.equals(Component.empty())) {
                    Player player = sender instanceof Player p ? p : null;
                    Component prefix = bundle.prefixComponent(locale, player, player);
                    sender.sendMessage(prefix != null ? Component.empty().append(prefix).append(body) : body);
                }
            }

            private @Nullable String resolveKey(Locale locale, String key) {
                String alias = aliases.get(key);
                if (alias != null && bundle.hasKey(locale, alias)) {
                    return alias;
                }
                if (bundle.hasKey(locale, key)) {
                    return key;
                }
                if (key.startsWith(CMD_PREFIX)) {
                    String shortKey = "command." + key.substring(CMD_PREFIX.length());
                    return bundle.hasKey(locale, shortKey) ? shortKey : null;
                }
                return null;
            }
        };
    }

    /**
     * Bridges {@code aether-dialog}'s Paper 26.3 native {@link DialogPresenter} into
     * {@code @Confirm}.
     */
    public static ConfirmUiProvider dialogConfirm(@Nullable DialogPresenter adapter) {
        return new ConfirmUiProvider() {
            @Override
            public boolean showConfirm(Plugin plugin, Player player, Component title, Component body,
                                       Component yesLabel, Component noLabel, int timeoutSeconds, Runnable onConfirm) {
                return showConfirm(plugin, player, title, body, yesLabel, noLabel, timeoutSeconds, onConfirm, null);
            }

            @Override
            public boolean showConfirm(Plugin plugin, Player player, Component title, Component body,
                                       Component yesLabel, Component noLabel, int timeoutSeconds,
                                       Runnable onConfirm, @Nullable Runnable onCancel) {
                DialogPresenter.DialogOptions opts = DialogPresenter.DialogOptions.DEFAULT
                        .withLifetime(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                        .withOnCancel(onCancel);
                (adapter != null ? adapter : QuickDialogs.paper()).showConfirm(
                        plugin, player, title, body, yesLabel, noLabel, opts, onConfirm);
                return true;
            }
        };
    }

    /**
     * Automatically renders {@link OperationResult} return values from command handlers:
     * failures render {@code customReason} if present, otherwise {@code errorMessageKey()} with
     * typed {@code params}.
     */
    public static ResultRenderer operationResults() {
        return (ctx, returnValue) -> {
            if (!(returnValue instanceof OperationResult<?> result)) {
                return null;
            }
            if (result.success()) {
                return 1;
            }
            if (result.customReason() != null) {
                ctx.send(result.customReason());
                return 0;
            }
            String key = result.errorMessageKey();
            if (key != null) {
                ctx.sendKey(key, TagArgs.fromMap(result.params()));
            }
            return 0;
        };
    }

    public static void reportDiagnostics(CommandSender sender, @Nullable ConfigDiagnostics diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return;
        }
        PaperDiagnostics.send(diagnostics, sender);
    }
}
