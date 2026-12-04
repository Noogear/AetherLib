package com.aether.text.placeholder;

import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.Context;
import net.kyori.adventure.text.minimessage.ParsingException;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Compact single-allocation {@link TagResolver} exposing external placeholders as native
 * MiniMessage tags ({@code <papi:...>}, {@code <papi_parsed:...>}, {@code <owner_papi:...>},
 * {@code <viewer_papi:...>}, {@code <rel_papi:...>}).
 *
 * <p>{@code *_parsed} tags are constrained through {@link SafeProfile#SAFE_USER} by default so
 * third-party placeholder expansions cannot inject executable click/selector/NBT tags.
 */
public final class PlaceholderTagResolvers {

    private PlaceholderTagResolvers() {
    }

    public static TagResolver create(
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer
    ) {
        return create(backend, owner, viewer, SafeProfile.SAFE_USER);
    }

    public static TagResolver create(
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            SafeProfile parsedProfile
    ) {
        if (backend == null || !backend.isAvailable()) {
            return TagResolver.empty();
        }
        SafeProfile effectiveProfile = parsedProfile != null ? parsedProfile : SafeProfile.SAFE_USER;
        return new CompactPapiResolver(backend, owner, viewer, effectiveProfile);
    }

    private record CompactPapiResolver(
            ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            SafeProfile parsedProfile
    ) implements TagResolver {

        @Override
        public @Nullable Tag resolve(String name, ArgumentQueue arguments, Context ctx) throws ParsingException {
            return switch (name) {
                case "papi" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.DEFAULT, false, arguments);
                case "papi_parsed" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.DEFAULT, true, arguments);
                case "owner_papi" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.OWNER, false, arguments);
                case "owner_papi_parsed" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.OWNER, true, arguments);
                case "viewer_papi" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.VIEWER, false, arguments);
                case "viewer_papi_parsed" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.VIEWER, true, arguments);
                case "rel_papi" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.RELATIONAL, false, arguments);
                case "rel_papi_parsed" -> resolveTag(CompiledPlaceholderTemplate.TokenKind.RELATIONAL, true, arguments);
                default -> null;
            };
        }

        @Override
        public boolean has(String name) {
            return switch (name) {
                case "papi", "papi_parsed",
                     "owner_papi", "owner_papi_parsed",
                     "viewer_papi", "viewer_papi_parsed",
                     "rel_papi", "rel_papi_parsed" -> true;
                default -> false;
            };
        }

        private @Nullable Tag resolveTag(
                CompiledPlaceholderTemplate.TokenKind kind,
                boolean parseMiniMessage,
                ArgumentQueue args
        ) {
            if (!args.hasNext()) {
                return null;
            }
            StringBuilder joined = new StringBuilder(args.pop().value());
            while (args.hasNext()) {
                joined.append(':').append(args.pop().value());
            }
            String rawArg = joined.toString().trim();
            if (rawArg.isEmpty()) {
                return null;
            }
            String prefixed = switch (kind) {
                case OWNER -> "owner:" + rawArg;
                case VIEWER -> "viewer:" + rawArg;
                case RELATIONAL -> rawArg.regionMatches(true, 0, "rel_", 0, 4) ? rawArg : "rel_" + rawArg;
                case DEFAULT -> rawArg;
            };
            CompiledPlaceholderTemplate.CompiledToken token = CompiledPlaceholderTemplate.parseTokenBody(
                    prefixed,
                    '%' + rawArg + '%',
                    false,
                    true,
                    0
            );
            if (token == null) {
                return null;
            }
            String resolved = token.evaluate(backend, owner, viewer, PlaceholderEvalScope.current());
            if (resolved == null) {
                return Tag.selfClosingInserting(Component.text('%' + rawArg + '%'));
            }
            if (parseMiniMessage) {
                return Tag.selfClosingInserting(SafeMiniMessage.deserialize(parsedProfile, resolved));
            }
            return Tag.selfClosingInserting(LegacyTextConverter.toSafeComponent(resolved));
        }
    }
}
