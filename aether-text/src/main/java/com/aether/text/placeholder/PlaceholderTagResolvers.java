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
            if (!has(name) || !arguments.hasNext()) {
                return null;
            }
            String argument = joinArguments(arguments);
            var token = compileToken(name, argument);
            if (token == null) {
                return null;
            }
            String value = token.evaluate(backend, owner, viewer, PlaceholderEvalScope.current());
            Component inserted = value == null ? Component.text('%' + argument + '%')
                    : name.endsWith("_parsed") ? SafeMiniMessage.deserialize(parsedProfile, value)
                    : LegacyTextConverter.toSafeComponent(value);
            return Tag.selfClosingInserting(inserted);
        }

        @Override
        public boolean has(String name) {
            return isPapiTag(name);
        }
    }

    public static boolean isPapiTag(String name) {
        return switch (name) {
            case "papi", "papi_parsed", "owner_papi", "owner_papi_parsed", "viewer_papi",
                 "viewer_papi_parsed", "rel_papi", "rel_papi_parsed" -> true;
            default -> false;
        };
    }

    static String joinArguments(ArgumentQueue args) {
        String first = args.pop().value();
        if (!args.hasNext()) {
            return first.trim();
        }
        StringBuilder joined = new StringBuilder(first);
        while (args.hasNext()) {
            joined.append(':').append(args.pop().value());
        }
        return joined.toString().trim();
    }

    static @Nullable CompiledPlaceholderTemplate.CompiledToken compileToken(String name, String argument) {
        String prefixed = switch (name) {
            case "owner_papi", "owner_papi_parsed" -> "owner:" + argument;
            case "viewer_papi", "viewer_papi_parsed" -> "viewer:" + argument;
            case "rel_papi", "rel_papi_parsed" -> argument.regionMatches(true, 0, "rel_", 0, 4)
                    ? argument : "rel_" + argument;
            default -> argument;
        };
        return CompiledPlaceholderTemplate.parseTokenBody(prefixed, '%' + argument + '%', false, true, 0);
    }
}
