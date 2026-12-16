package com.aether.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Injection-proof MiniMessage parser with tiered {@link SafeProfile}s and raw/visible dual-length guards.
 */
public final class SafeMiniMessage {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static final TagResolver SAFE_DECORATIONS = TagResolver.resolver(
            StandardTags.decorations(TextDecoration.BOLD),
            StandardTags.decorations(TextDecoration.ITALIC),
            StandardTags.decorations(TextDecoration.UNDERLINED),
            StandardTags.decorations(TextDecoration.STRIKETHROUGH)
    );

    private static final TagResolver SAFE_CLICK = TagResolver.resolver("click", (args, ctx) -> {
        if (!args.hasNext()) {
            return null;
        }
        String action = args.pop().value().trim().toLowerCase(Locale.ROOT);
        if (!args.hasNext()) {
            return null;
        }
        String value = args.pop().value();
        return switch (action) {
            case "suggest_command" -> Tag.styling(ClickEvent.suggestCommand(value));
            case "copy_to_clipboard" -> Tag.styling(ClickEvent.copyToClipboard(value));
            default -> null; // Block run_command / open_url / change_page / open_file for untrusted input
        };
    });

    private static final MiniMessage MM_PLAIN = MiniMessage.builder()
            .tags(TagResolver.empty())
            .build();

    private static final MiniMessage MM_COLOR_BASIC = MiniMessage.builder()
            .tags(TagResolver.resolver(StandardTags.color(), StandardTags.reset()))
            .build();

    private static final MiniMessage MM_COLOR_GRADIENT = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.transition(),
                    StandardTags.reset()
            ))
            .build();

    private static final MiniMessage MM_SAFE_USER = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.transition(),
                    SAFE_DECORATIONS,
                    StandardTags.reset()
            ))
            .build();

    private static final MiniMessage MM_CHAT_INTERACTIVE = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.transition(),
                    SAFE_DECORATIONS,
                    StandardTags.hoverEvent(),
                    SAFE_CLICK,
                    StandardTags.reset()
            ))
            .build();

    private static final MiniMessage MM_CHAT_ICONS = MiniMessage.builder()
            .tags(TagResolver.resolver(
                    StandardTags.color(),
                    StandardTags.gradient(),
                    StandardTags.rainbow(),
                    StandardTags.transition(),
                    SAFE_DECORATIONS,
                    StandardTags.sprite(),
                    StandardTags.sequentialHead(),
                    StandardTags.hoverEvent(),
                    SAFE_CLICK,
                    StandardTags.reset()
            ))
            .build();

    public enum ValidationError {
        RAW_TOO_LONG,
        VISIBLE_TOO_SHORT,
        VISIBLE_TOO_LONG
    }

    public record ParseOutcome(
            @Nullable SanitizedText text,
            @Nullable ValidationError error,
            int measuredLength,
            int limit
    ) {
        public boolean isOk() {
            return error == null && text != null;
        }
    }

    private SafeMiniMessage() {
    }

    public static MiniMessage forProfile(SafeProfile profile) {
        if (profile == null) {
            return MM_PLAIN;
        }
        return switch (profile) {
            case PLAIN -> MM_PLAIN;
            case COLOR_BASIC -> MM_COLOR_BASIC;
            case COLOR_GRADIENT -> MM_COLOR_GRADIENT;
            case SAFE_USER -> MM_SAFE_USER;
            case CHAT_INTERACTIVE -> MM_CHAT_INTERACTIVE;
            case CHAT_ICONS -> MM_CHAT_ICONS;
            case TRUSTED_CONFIG -> AetherText.miniMessage();
        };
    }

    public static Component deserialize(SafeProfile profile, @Nullable String input) {
        if (input == null || input.isEmpty()) {
            return Component.empty();
        }
        if (profile == SafeProfile.PLAIN || isPurePlainFast(input)) {
            return Component.text(input);
        }
        return forProfile(profile).deserialize(input);
    }

    public static SanitizedText sanitize(SafeProfile profile, @Nullable String input) {
        if (input == null || input.isEmpty()) {
            return SanitizedText.EMPTY;
        }
        if (profile == SafeProfile.PLAIN) {
            return SanitizedText.plainOf(input);
        }
        MiniMessage mm = forProfile(profile);
        Component parsed = isPurePlainFast(input) ? Component.text(input) : mm.deserialize(input);
        String plain = PLAIN.serialize(parsed);
        String canonicalRaw = mm.serialize(parsed);
        return new SanitizedText(canonicalRaw, plain, parsed);
    }

    public static ParseOutcome parseAndValidate(
            SafeProfile profile,
            @Nullable String input,
            int minVisibleLength,
            int maxVisibleLength,
            int maxRawLength
    ) {
        String raw = input != null ? input.trim() : "";
        if (maxRawLength > 0 && raw.length() > maxRawLength) {
            return new ParseOutcome(null, ValidationError.RAW_TOO_LONG, raw.length(), maxRawLength);
        }
        SanitizedText sanitized = sanitize(profile, raw);
        int visLen = sanitized.visibleLength();
        if (minVisibleLength > 0 && visLen < minVisibleLength) {
            return new ParseOutcome(null, ValidationError.VISIBLE_TOO_SHORT, visLen, minVisibleLength);
        }
        if (maxVisibleLength > 0 && visLen > maxVisibleLength) {
            return new ParseOutcome(null, ValidationError.VISIBLE_TOO_LONG, visLen, maxVisibleLength);
        }
        return new ParseOutcome(sanitized, null, visLen, maxVisibleLength);
    }

    public static String plainText(@Nullable Component component) {
        return component == null ? "" : PLAIN.serialize(component);
    }

    static boolean isPurePlainFast(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '<' || c == '\\') {
                return false;
            }
        }
        return true;
    }
}
