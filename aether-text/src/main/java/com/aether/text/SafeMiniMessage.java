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
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * High-performance, injection-proof MiniMessage parser with tiered {@link SafeProfile}s,
 * O(1) zero-allocation permission-bitmask caching (64 slots), and raw/visible dual-length guards.
 */
public final class SafeMiniMessage {

    public static final int BIT_COLOR = 1;
    public static final int BIT_HEX = 1 << 1;
    public static final int BIT_GRADIENT = 1 << 2;
    public static final int BIT_DECORATION = 1 << 3;
    public static final int BIT_RAINBOW = 1 << 4;
    public static final int BIT_OBFUSCATED = 1 << 5;

    private static final int BIT_MASK_ALL = 63;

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

    private static final AtomicReferenceArray<MiniMessage> BITMASK_CACHE = new AtomicReferenceArray<>(64);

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
            case TRUSTED_CONFIG -> AetherText.miniMessage();
        };
    }

    /**
     * Returns a cached {@link MiniMessage} instance for any combination of the 6 permission bits
     * ({@link #BIT_COLOR}, {@link #BIT_HEX}, {@link #BIT_GRADIENT}, {@link #BIT_DECORATION},
     * {@link #BIT_RAINBOW}, {@link #BIT_OBFUSCATED}) in O(1) without runtime builder allocation.
     */
    public static MiniMessage forPermissionBits(int bitmask) {
        int slot = bitmask & BIT_MASK_ALL;
        MiniMessage cached = BITMASK_CACHE.get(slot);
        if (cached != null) {
            return cached;
        }
        MiniMessage built = buildForBits(slot);
        if (!BITMASK_CACHE.compareAndSet(slot, null, built)) {
            MiniMessage winner = BITMASK_CACHE.get(slot);
            if (winner != null) {
                return winner;
            }
        }
        return built;
    }

    private static MiniMessage buildForBits(int bits) {
        if (bits == 0) {
            return MM_PLAIN;
        }
        TagResolver.Builder tb = TagResolver.builder();
        if ((bits & (BIT_COLOR | BIT_HEX)) != 0) {
            tb.resolver(StandardTags.color());
        }
        if ((bits & BIT_GRADIENT) != 0) {
            tb.resolver(StandardTags.gradient());
            tb.resolver(StandardTags.transition());
        }
        if ((bits & BIT_RAINBOW) != 0) {
            tb.resolver(StandardTags.rainbow());
        }
        if ((bits & BIT_DECORATION) != 0) {
            tb.resolver(SAFE_DECORATIONS);
        }
        if ((bits & BIT_OBFUSCATED) != 0) {
            tb.resolver(StandardTags.decorations(TextDecoration.OBFUSCATED));
        }
        tb.resolver(StandardTags.reset());
        return MiniMessage.builder().tags(tb.build()).build();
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

    public static ParseOutcome parseAndValidateWithBits(
            int permissionBits,
            @Nullable String input,
            int minVisibleLength,
            int maxVisibleLength,
            int maxRawLength
    ) {
        String raw = input != null ? input.trim() : "";
        if (maxRawLength > 0 && raw.length() > maxRawLength) {
            return new ParseOutcome(null, ValidationError.RAW_TOO_LONG, raw.length(), maxRawLength);
        }
        SanitizedText sanitized;
        if ((permissionBits & BIT_MASK_ALL) == 0) {
            sanitized = SanitizedText.plainOf(raw);
        } else {
            MiniMessage mm = forPermissionBits(permissionBits);
            Component parsed = isPurePlainFast(raw) ? Component.text(raw) : mm.deserialize(raw);
            sanitized = new SanitizedText(mm.serialize(parsed), PLAIN.serialize(parsed), parsed);
        }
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
