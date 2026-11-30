package com.aether.gui.menu;

import com.aether.config.paper.AetherMessageService;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * Startup-compiled action executed when a menu icon is clicked with zero runtime string parsing:
 * <ul>
 *   <li>{@code close} / {@code back} / {@code refresh} — singleton lambdas</li>
 *   <li>{@code sound:<key>} — pre-parsed {@link Sound} constant</li>
 *   <li>{@code tell:<text>} — pre-compiled static {@link Component} when no placeholders exist</li>
 *   <li>{@code command:<cmd>} / {@code console:<cmd>} — pre-split around {@code {player}}</li>
 *   <li>{@code open:<menu>} — normalized key with generation-aware cached {@link CompiledMenu} reference</li>
 *   <li>{@code call:<id>} — direct {@link BiConsumer} binding when pre-registered in {@link MenuRegistry}</li>
 * </ul>
 */
@FunctionalInterface
public interface MenuAction {

    MenuAction NOOP = (click, session, registry) -> {};
    MenuAction CLOSE = (click, session, registry) -> click.window().close();
    MenuAction BACK = (click, session, registry) -> click.window().backOrClose();
    MenuAction REFRESH = (click, session, registry) -> click.window().notifyUpdate(click.windowSlot());

    void execute(ItemClick click, MenuSession session, MenuRegistry registry);

    static MenuAction compile(String raw) {
        return compile(raw, null);
    }

    static MenuAction compile(String raw, @Nullable MenuRegistry registry) {
        if (raw == null || raw.isBlank()) {
            return NOOP;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);

        if ("close".equals(lower)) {
            return CLOSE;
        }
        if ("back".equals(lower)) {
            return BACK;
        }
        if ("refresh".equals(lower)) {
            return REFRESH;
        }

        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            return compileHandlerAction(lower, registry);
        }

        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String payload = trimmed.substring(colon + 1).trim();

        return switch (prefix) {
            case "sound" -> compileSoundAction(payload);
            case "tell", "msg", "message" -> compileTellAction(payload);
            case "open", "menu" -> compileOpenAction(payload);
            case "command", "cmd", "player" -> compilePlayerCommandAction(payload);
            case "console" -> compileConsoleCommandAction(payload);
            case "call", "action", "custom" -> compileHandlerAction(payload.toLowerCase(Locale.ROOT), registry);
            default -> compileHandlerAction(lower, registry);
        };
    }

    private static MenuAction compileSoundAction(String payload) {
        Sound compiled = GuiItems.parseSound(payload);
        if (compiled == null) {
            return NOOP;
        }
        return (click, session, registry) -> click.player().playSound(compiled);
    }

    private static MenuAction compileTellAction(String payload) {
        if (payload.isEmpty()) {
            return NOOP;
        }
        if (!hasDynamicTokens(payload)) {
            Component precompiled = GuiItems.mm(payload);
            return (click, session, registry) -> click.player().sendMessage(precompiled);
        }
        String normalized = AetherMessageService.normalizePlaceholders(payload);
        return (click, session, registry) -> click.player().sendMessage(GuiItems.mm(normalized, session.resolvers()));
    }

    private static MenuAction compileOpenAction(String payload) {
        String normalizedTarget = payload.trim().toLowerCase(Locale.ROOT);
        if (normalizedTarget.isEmpty()) {
            return NOOP;
        }
        return new CachedOpenAction(normalizedTarget);
    }

    private static MenuAction compilePlayerCommandAction(String payload) {
        if (payload.isEmpty()) {
            return NOOP;
        }
        String[] segments = splitPlayerToken(payload);
        if (segments == null) {
            return (click, session, registry) -> click.player().performCommand(payload);
        }
        return (click, session, registry) -> {
            Player p = click.player();
            p.performCommand(joinSegments(segments, p.getName()));
        };
    }

    private static MenuAction compileConsoleCommandAction(String payload) {
        if (payload.isEmpty()) {
            return NOOP;
        }
        String[] segments = splitPlayerToken(payload);
        if (segments == null) {
            return (click, session, registry) -> {
                if (Bukkit.getServer() != null) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), payload);
                }
            };
        }
        return (click, session, registry) -> {
            if (Bukkit.getServer() != null) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), joinSegments(segments, click.player().getName()));
            }
        };
    }

    private static MenuAction compileHandlerAction(String normalizedId, @Nullable MenuRegistry registry) {
        if (registry != null) {
            BiConsumer<ItemClick, MenuSession> direct = registry.findHandlerNormalized(normalizedId);
            if (direct != null) {
                return (click, session, reg) -> direct.accept(click, session);
            }
        }
        return (click, session, reg) -> reg.invokeHandlerNormalized(normalizedId, click, session);
    }

    private static boolean hasDynamicTokens(String text) {
        if (text.indexOf('{') >= 0) {
            return true;
        }
        int pct = text.indexOf('%');
        return pct >= 0 && text.indexOf('%', pct + 1) > pct;
    }

    /**
     * Splits a command template around literal {@code {player}} tokens at compile time.
     * Returns {@code null} if {@code {player}} does not appear in the template.
     */
    static @Nullable String[] splitPlayerToken(String template) {
        int first = template.indexOf("{player}");
        if (first < 0) {
            return null;
        }
        List<String> parts = new ArrayList<>(3);
        int cursor = 0;
        int idx = first;
        while (idx >= 0) {
            parts.add(template.substring(cursor, idx));
            cursor = idx + 8;
            idx = template.indexOf("{player}", cursor);
        }
        parts.add(template.substring(cursor));
        return parts.toArray(String[]::new);
    }

    static String joinSegments(String[] segments, String playerName) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(segments[0]);
        for (int i = 1; i < segments.length; i++) {
            sb.append(playerName).append(segments[i]);
        }
        return sb.toString();
    }

    /**
     * Caches the resolved {@link CompiledMenu} reference per {@link MenuRegistry} generation so
     * repeated clicks avoid map lookups while reloads invalidate automatically.
     */
    final class CachedOpenAction implements MenuAction {
        private final String normalizedTarget;
        private volatile long cachedGeneration = -1L;
        private volatile @Nullable CompiledMenu cachedMenu;

        CachedOpenAction(String normalizedTarget) {
            this.normalizedTarget = normalizedTarget;
        }

        @Override
        public void execute(ItemClick click, MenuSession session, MenuRegistry registry) {
            long gen = registry.generation();
            CompiledMenu target = this.cachedMenu;
            if (this.cachedGeneration != gen) {
                target = registry.menuNormalized(normalizedTarget);
                this.cachedMenu = target;
                this.cachedGeneration = gen;
            }
            if (target != null) {
                target.navigateFrom(click.window(), click.player(), session);
            }
        }
    }
}
