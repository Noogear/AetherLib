package com.aether.command;

import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Concise declarative command return value supporting message keys, raw MiniMessage markup,
 * pre-built {@link Component}s, and automatic typed KV placeholder conversion via {@link TagArgs}.
 */
public final class Reply {

    public enum Kind {
        SILENT,
        KEY,
        RAW,
        COMPONENT
    }

    private static final Reply SILENT_OK = new Reply(Kind.SILENT, 1, null, null, TagResolver.empty());
    private static final Reply SILENT_FAIL = new Reply(Kind.SILENT, 0, null, null, TagResolver.empty());

    private final Kind kind;
    private final int resultCode;
    private final @Nullable String payload;
    private final @Nullable Component component;
    private final TagResolver args;

    private Reply(Kind kind, int resultCode, @Nullable String payload, @Nullable Component component, TagResolver args) {
        this.kind = kind;
        this.resultCode = resultCode;
        this.payload = payload;
        this.component = component;
        this.args = args != null ? args : TagResolver.empty();
    }

    public static Reply silent() {
        return SILENT_OK;
    }

    public static Reply silentFail() {
        return SILENT_FAIL;
    }

    public static Reply of(String messageKey, Object... keyValues) {
        return new Reply(Kind.KEY, 1, Objects.requireNonNull(messageKey, "messageKey"), null, TagArgs.of(keyValues));
    }

    public static Reply error(String messageKey, Object... keyValues) {
        return new Reply(Kind.KEY, 0, Objects.requireNonNull(messageKey, "messageKey"), null, TagArgs.of(keyValues));
    }

    public static Reply raw(String miniMessage, Object... keyValues) {
        return new Reply(Kind.RAW, 1, Objects.requireNonNull(miniMessage, "miniMessage"), null, TagArgs.of(keyValues));
    }

    public static Reply rawError(String miniMessage, Object... keyValues) {
        return new Reply(Kind.RAW, 0, Objects.requireNonNull(miniMessage, "miniMessage"), null, TagArgs.of(keyValues));
    }

    public static Reply component(ComponentLike component) {
        return new Reply(Kind.COMPONENT, 1, null, Objects.requireNonNull(component, "component").asComponent(), TagResolver.empty());
    }

    public static Reply componentError(ComponentLike component) {
        return new Reply(Kind.COMPONENT, 0, null, Objects.requireNonNull(component, "component").asComponent(), TagResolver.empty());
    }

    public static TagResolver args(Object... keyValues) {
        return TagArgs.of(keyValues);
    }

    public Kind kind() {
        return kind;
    }

    public int resultCode() {
        return resultCode;
    }

    public boolean isSuccess() {
        return resultCode > 0;
    }

    public @Nullable String payload() {
        return payload;
    }

    public @Nullable Component component() {
        return component;
    }

    public TagResolver args() {
        return args;
    }
}
