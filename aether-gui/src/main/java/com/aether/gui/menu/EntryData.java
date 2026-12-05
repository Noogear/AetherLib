package com.aether.gui.menu;

import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Projected display and session payload for a single entry rendered by a declarative
 * {@link MenuDataSource}.
 */
public final class EntryData {

    private final @Nullable ItemStack prototype;
    private final @Nullable OfflinePlayer skullOwner;
    private final @Nullable String iconOverride;
    private final @Nullable Object rememberedValue;
    private final MenuSession session;

    private EntryData(
            @Nullable ItemStack prototype,
            @Nullable OfflinePlayer skullOwner,
            @Nullable String iconOverride,
            @Nullable Object rememberedValue,
            MenuSession session
    ) {
        this.prototype = prototype;
        this.skullOwner = skullOwner;
        this.iconOverride = iconOverride;
        this.rememberedValue = rememberedValue;
        this.session = Objects.requireNonNull(session, "session");
    }

    public static Builder builder(@Nullable MenuSession parentSession) {
        return new Builder(parentSession);
    }

    public @Nullable ItemStack prototype() {
        return prototype;
    }

    public @Nullable OfflinePlayer skullOwner() {
        return skullOwner;
    }

    public @Nullable String iconOverride() {
        return iconOverride;
    }

    public @Nullable Object rememberedValue() {
        return rememberedValue;
    }

    public MenuSession session() {
        return session;
    }

    public static final class Builder {
        private @Nullable ItemStack prototype;
        private @Nullable OfflinePlayer skullOwner;
        private @Nullable String iconOverride;
        private @Nullable Object rememberedValue;
        private final MenuSession.Builder sessionBuilder;

        private Builder(@Nullable MenuSession parent) {
            this.sessionBuilder = parent != null ? parent.child() : MenuSession.builder();
        }

        public Builder prototype(@Nullable ItemStack prototype) {
            this.prototype = prototype;
            return this;
        }

        public Builder skullOwner(@Nullable OfflinePlayer skullOwner) {
            this.skullOwner = skullOwner;
            return this;
        }

        public Builder iconOverride(@Nullable String iconOverride) {
            this.iconOverride = iconOverride;
            return this;
        }

        /** Binds an arbitrary domain snapshot to this slot via {@code RenderContext#remember(Object)}. */
        public Builder remember(@Nullable Object value) {
            this.rememberedValue = value;
            return this;
        }

        public Builder contextTag(@Nullable String tag) {
            this.sessionBuilder.contextTag(tag);
            return this;
        }

        public <T> Builder attr(ContextKey<T> key, @Nullable T value) {
            this.sessionBuilder.attr(key, value);
            return this;
        }

        public Builder attr(String key, @Nullable Object value) {
            this.sessionBuilder.attr(key, value);
            return this;
        }

        public Builder var(String key, @Nullable Object value) {
            this.sessionBuilder.var(key, value);
            return this;
        }

        public Builder parsedVar(String key, @Nullable String miniMessage) {
            this.sessionBuilder.parsedVar(key, miniMessage);
            return this;
        }

        public Builder componentVar(String key, @Nullable Component component) {
            this.sessionBuilder.componentVar(key, component);
            return this;
        }

        public Builder loreVar(String key, @Nullable List<String> lines) {
            this.sessionBuilder.loreVar(key, lines);
            return this;
        }

        public EntryData build() {
            return new EntryData(prototype, skullOwner, iconOverride, rememberedValue, sessionBuilder.build());
        }
    }
}
