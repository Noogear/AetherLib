package com.aether.gui.menu;

import com.aether.item.GuiItemSpec;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Declarative menu button contributed by an addon or feature module into a host menu's
 * pinned {@code extension:} slot or flow {@code source: extensions} / {@code source: ext:<menuId>} zone.
 */
public record MenuExtensionItem(
        String id,
        String ownerId,
        int priority,
        @Nullable String visibleIf,
        Function<MenuSession, @Nullable GuiItemSpec> displaySupplier,
        @Nullable Consumer<ActionContext> clickHandler,
        @Nullable BiPredicate<Player, MenuSession> visibilityPredicate
) {
    public MenuExtensionItem {
        Objects.requireNonNull(id, "id");
        String normId = id.trim().toLowerCase(Locale.ROOT);
        if (normId.isEmpty()) {
            throw new IllegalArgumentException("MenuExtensionItem id must not be blank");
        }
        id = normId;
        ownerId = (ownerId == null || ownerId.isBlank()) ? "core" : ownerId.trim();
        if (visibleIf != null && visibleIf.isBlank()) {
            visibleIf = null;
        }
        Objects.requireNonNull(displaySupplier, "displaySupplier");
    }

    public static MenuExtensionItem of(
            String id,
            String ownerId,
            int priority,
            GuiItemSpec staticDisplay,
            @Nullable Consumer<ActionContext> clickHandler
    ) {
        Objects.requireNonNull(staticDisplay, "staticDisplay");
        return new MenuExtensionItem(id, ownerId, priority, null, session -> staticDisplay, clickHandler, null);
    }

    public boolean isVisible(@Nullable Player viewer, MenuSession session, MenuRegistry registry) {
        if (visibleIf != null && !registry.evaluateCondition(visibleIf, viewer, session)) {
            return false;
        }
        if (visibilityPredicate != null && viewer != null && !visibilityPredicate.test(viewer, session)) {
            return false;
        }
        return true;
    }
}
