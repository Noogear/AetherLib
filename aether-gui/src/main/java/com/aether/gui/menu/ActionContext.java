package com.aether.gui.menu;

import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Rich invocation context passed to declarative {@code call: <id> [args...]} action handlers,
 * exposing parsed arguments and strongly-typed {@link ContextKey} access over {@link MenuSession}.
 */
public final class ActionContext {

    private final @Nullable ItemClick click;
    private final Player player;
    private final MenuSession session;
    private final MenuRegistry registry;
    private final List<String> args;

    public ActionContext(
            @Nullable ItemClick click,
            Player player,
            MenuSession session,
            MenuRegistry registry,
            List<String> args
    ) {
        this.click = click;
        this.player = Objects.requireNonNull(player, "player");
        this.session = session != null ? session : MenuSession.EMPTY;
        this.registry = Objects.requireNonNull(registry, "registry");
        this.args = args != null ? List.copyOf(args) : List.of();
    }

    public @Nullable ItemClick click() {
        return click;
    }

    public @Nullable Window window() {
        return click != null ? click.window() : null;
    }

    public Player player() {
        return player;
    }

    public MenuSession session() {
        return session;
    }

    public MenuRegistry registry() {
        return registry;
    }

    public List<String> args() {
        return args;
    }

    public boolean hasArg(int index) {
        return index >= 0 && index < args.size();
    }

    public @Nullable String arg(int index) {
        return hasArg(index) ? args.get(index) : null;
    }

    public String arg(int index, String fallback) {
        return hasArg(index) ? args.get(index) : fallback;
    }

    public int argInt(int index, int fallback) {
        String raw = arg(index);
        if (raw == null) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public double argDouble(int index, double fallback) {
        String raw = arg(index);
        if (raw == null) return fallback;
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public <T> @Nullable T get(ContextKey<T> key) {
        return session.get(key);
    }

    public <T> T require(ContextKey<T> key) {
        return session.require(key);
    }

    public boolean has(ContextKey<?> key) {
        return session.has(key);
    }
}
