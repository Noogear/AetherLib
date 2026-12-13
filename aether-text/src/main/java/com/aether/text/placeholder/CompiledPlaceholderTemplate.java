package com.aether.text.placeholder;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;
import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import net.kyori.adventure.text.minimessage.Context;
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue;

/**
 * Compile-once, zero-regex placeholder template supporting:
 * <ul>
 *   <li>Standard tokens: {@code %id_params%} (evaluates against default target: owner if present else viewer)</li>
 *   <li>Explicit owner/viewer scope: {@code %owner:id_params%} / {@code %viewer:id_params%}</li>
 *   <li>Zero-regex relational tokens: {@code %rel_id_params%} (evaluates against viewer &amp; owner)</li>
 *   <li>Nested bracket tokens strictly inside {@code %...%}: {@code %outer_{inner_id_params}%} (depth &le; 2, zero conflict with outer {@code {var}})</li>
 *   <li>Native MiniMessage tags: {@code <papi:id_params>}, {@code <papi_parsed:id_params>}, {@code <owner_papi:...>}, {@code <viewer_papi:...>}, {@code <rel_papi:...>}</li>
 *   <li>Safe Adventure rendering (auto-converts legacy {@code §}/{@code &amp;}/hex colors while preventing MiniMessage tag injection)</li>
 *   <li>Pre-deserialization {@code String[]} value evaluation for zero-allocation diff skipping in holograms, nametags, and animated GUIs</li>
 * </ul>
 */
public final class CompiledPlaceholderTemplate {

    public static final CompiledPlaceholderTemplate EMPTY = new CompiledPlaceholderTemplate(
            "", "", new Segment[0], new CompiledToken[0], false, Map.of(), false
    );

    private static final int MAX_CACHE_SIZE = 4096;
    private static final int MAX_NEST_DEPTH = 2;
    private static final String[] SYNTHETIC_TAGS = java.util.stream.IntStream.range(0, 64)
            .mapToObj(i -> "__ap" + i).toArray(String[]::new);

    private static String syntheticTag(int index) {
        return index < SYNTHETIC_TAGS.length ? SYNTHETIC_TAGS[index] : "__ap" + index;
    }
    private static final String[] EMPTY_VALUES = new String[0];
    private static final Cache<String, CompiledPlaceholderTemplate> TEMPLATE_CACHE =
            Caffeine.newBuilder().maximumSize(MAX_CACHE_SIZE).build();

    public enum TokenKind {
        DEFAULT,
        OWNER,
        VIEWER,
        RELATIONAL
    }

    private sealed interface Segment permits LiteralSegment, TokenSegment {
    }

    private record LiteralSegment(String text) implements Segment {
    }

    private record TokenSegment(int tokenIndex, boolean inTagAttribute) implements Segment {
    }

    private sealed interface ParamPart permits LiteralParamPart, NestedTokenParamPart {
    }

    private record LiteralParamPart(String text) implements ParamPart {
    }

    private record NestedTokenParamPart(CompiledToken nestedToken) implements ParamPart {
    }

    public static final class CompiledToken {
        private final TokenKind kind;
        private final String identifier;
        private final @Nullable String staticParams;
        private final @Nullable ParamPart[] dynamicParams;
        private final String rawFallback;
        private final boolean inTagAttribute;
        private final boolean nativeTag;

        private volatile @Nullable Pin pin;
        private volatile @Nullable Pin alternatePin;

        private record Pin(ExternalPlaceholderBackend backend, long generation, @Nullable Object handle) {
            boolean matches(ExternalPlaceholderBackend backend, long generation) {
                return this.backend == backend && this.generation == generation;
            }
        }

        CompiledToken(
                TokenKind kind,
                String identifier,
                @Nullable String staticParams,
                @Nullable ParamPart[] dynamicParams,
                String rawFallback,
                boolean inTagAttribute,
                boolean nativeTag
        ) {
            this.kind = kind;
            this.identifier = identifier;
            this.staticParams = staticParams;
            this.dynamicParams = dynamicParams;
            this.rawFallback = rawFallback;
            this.inTagAttribute = inTagAttribute;
            this.nativeTag = nativeTag;
        }

        public TokenKind kind() {
            return kind;
        }

        public String identifier() {
            return identifier;
        }

        public boolean requiresViewer() {
            if (kind == TokenKind.VIEWER || kind == TokenKind.RELATIONAL) {
                return true;
            }
            if (dynamicParams != null) {
                for (ParamPart part : dynamicParams) {
                    if (part instanceof NestedTokenParamPart nested && nested.nestedToken().requiresViewer()) {
                        return true;
                    }
                }
            }
            return false;
        }

        public @Nullable String evaluate(
                ExternalPlaceholderBackend backend,
                @Nullable OfflinePlayer owner,
                @Nullable Player viewer,
                @Nullable PlaceholderEvalScope scope
        ) {
            String params = resolveParams(backend, owner, viewer, scope);
            long gen = backend.generation();
            boolean usePinned = gen > 0L;
            Object handle = null;
            if (usePinned) {
                Pin current = pin;
                Pin alternate = alternatePin;
                if (current != null && current.matches(backend, gen)) {
                    handle = current.handle();
                } else if (alternate != null && alternate.matches(backend, gen)) {
                    handle = alternate.handle();
                } else {
                    handle = backend.lookupEntryHandle(identifier, staticParams, kind == TokenKind.RELATIONAL);
                    var replacement = new Pin(backend, gen, handle);
                    if (current != null && current.backend() != backend && (alternate == null || alternate.backend() == backend)) {
                        alternatePin = replacement;
                    } else {
                        if (current != null && current.backend() != backend) alternatePin = current;
                        pin = replacement;
                    }
                }
                if (handle == null) {
                    return null;
                }
            }

            if (kind == TokenKind.RELATIONAL) {
                Player targetPlayer = resolveOnlinePlayer(owner, viewer);
                if (viewer == null || targetPlayer == null) {
                    return null;
                }
                if (scope != null) {
                    return scope.resolveRelational(backend, gen, handle, usePinned, viewer, targetPlayer, identifier, params);
                }
                return PlaceholderEvalScope.invokeRelational(backend, handle, usePinned, viewer, targetPlayer, identifier, params);
            }

            OfflinePlayer subject = switch (kind) {
                case OWNER -> owner;
                case VIEWER -> viewer;
                case DEFAULT -> owner != null ? owner : viewer;
                case RELATIONAL -> null;
            };
            if (scope != null) {
                return scope.resolveStandard(backend, gen, handle, usePinned, subject, identifier, params);
            }
            return PlaceholderEvalScope.invokeStandard(backend, handle, usePinned, subject, identifier, params);
        }

        private String resolveParams(
                ExternalPlaceholderBackend backend,
                @Nullable OfflinePlayer owner,
                @Nullable Player viewer,
                @Nullable PlaceholderEvalScope scope
        ) {
            if (dynamicParams == null) {
                return staticParams != null ? staticParams : "";
            }
            StringBuilder sb = new StringBuilder(32);
            for (ParamPart part : dynamicParams) {
                if (part instanceof LiteralParamPart lit) {
                    sb.append(lit.text());
                } else if (part instanceof NestedTokenParamPart nested) {
                    String inner = nested.nestedToken().evaluate(backend, owner, viewer, scope);
                    sb.append(inner != null ? inner : nested.nestedToken().rawFallback);
                }
            }
            return sb.toString();
        }
    }

    private final String raw;
    private final String miniMessageBodyTemplate;
    private final Segment[] segments;
    private final CompiledToken[] tokens;
    private final boolean hasPercentTokens;
    private final boolean hasAttributeTokens;
    private final Map<NativeKey, Integer> nativeTags;
    private final boolean requiresViewer;
    private static final int MAX_SPLICE_SLOTS = 4;
    private volatile FastSplice[] cachedSplices = new FastSplice[0];
    private volatile boolean spliceUnsupported;

    private record FastSplice(@Nullable MiniMessage mm, @Nullable Component[] staticParts,
                              int[] tokenIndices, Style[] tokenStyles) {
        static final FastSplice UNSUPPORTED = new FastSplice(null, null, new int[0], new Style[0]);
    }

    private CompiledPlaceholderTemplate(
            String raw,
            String miniMessageBodyTemplate,
            Segment[] segments,
            CompiledToken[] tokens,
            boolean hasAttributeTokens,
            Map<NativeKey, Integer> nativeTags,
            boolean requiresViewer
    ) {
        this.raw = raw;
        this.miniMessageBodyTemplate = miniMessageBodyTemplate;
        this.segments = segments;
        this.tokens = tokens;
        boolean anyPercent = false;
        for (CompiledToken t : tokens) {
            if (!t.nativeTag) {
                anyPercent = true;
                break;
            }
        }
        this.hasPercentTokens = anyPercent;
        this.hasAttributeTokens = hasAttributeTokens;
        this.nativeTags = nativeTags;
        this.requiresViewer = requiresViewer;
    }

    /**
     * Ultra-fast (~3ns) pre-check deciding whether {@code raw} could possibly contain any
     * {@code %...%} or {@code <*papi:...>} token.
     */
    public static boolean hasPotentialToken(@Nullable String raw) {
        if (raw == null || raw.length() < 3) {
            return false;
        }
        int pct = raw.indexOf('%');
        if (pct >= 0 && raw.indexOf('%', pct + 1) > pct) {
            return true;
        }
        return containsNativePapiTagHint(raw);
    }

    public static int externalTokenEnd(String text, int open) {
        char marker = text.charAt(open);
        if (marker == '%') {
            int close = findClosingPercent(text, open + 1);
            int separator = close < 0 ? -1 : text.indexOf('_', open + 1);
            return separator > open + 1 && separator < close ? close : -1;
        }
        if (marker == '<') {
            int colon = text.indexOf(':', open + 1);
            if (colon > open + 1 && colon - open <= 20
                    && isPapiTag(text.substring(open + 1, colon).toLowerCase(Locale.ROOT))) {
                return findClosingAngle(text, open);
            }
        }
        return -1;
    }

    public static CompiledPlaceholderTemplate compileCached(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return EMPTY;
        }
        if (!hasPotentialToken(raw)) {
            return staticOf(raw);
        }
        return TEMPLATE_CACHE.get(raw, CompiledPlaceholderTemplate::compile);
    }

    public static void clearTemplateCache() {
        TEMPLATE_CACHE.invalidateAll();
    }

    public static CompiledPlaceholderTemplate compile(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return EMPTY;
        }
        if (!hasPotentialToken(raw)) {
            return staticOf(raw);
        }

        List<Segment> segments = new ArrayList<>(8);
        List<CompiledToken> tokens = new ArrayList<>(4);
        StringBuilder literalBuf = new StringBuilder(raw.length());
        StringBuilder mmTemplateBuf = new StringBuilder(raw.length() + 16);

        boolean hasAttrTokens = false;
        Map<NativeKey, Integer> nativeTags = new HashMap<>();
        boolean needsViewer = false;

        int len = raw.length();
        int tagDepth = 0;
        char quoteChar = 0;
        boolean escaped = false;

        int i = 0;
        while (i < len) {
            char c = raw.charAt(i);
            if (escaped) {
                literalBuf.append(c);
                mmTemplateBuf.append(c);
                escaped = false;
                i++;
                continue;
            }
            if (c == '\\' && (tagDepth > 0 || i + 1 < len && raw.charAt(i + 1) == '<')) {
                literalBuf.append(c);
                mmTemplateBuf.append(c);
                escaped = true;
                i++;
                continue;
            }
            if (c == '<') {
                int tagEnd = findClosingAngle(raw, i);
                if (tagEnd > i) {
                    NativeTagMatch match = tryParseNativePapiTag(raw, i, tagEnd);
                    if (match != null) {
                        if (!nativeTags.containsKey(match.key())) {
                            nativeTags.put(match.key(), tokens.size());
                            tokens.add(match.token());
                            needsViewer |= match.token().requiresViewer();
                        }
                        literalBuf.append(raw, i, tagEnd + 1);
                        mmTemplateBuf.append(raw, i, tagEnd + 1);
                        i = tagEnd + 1;
                        continue;
                    }
                }
            }
            if (tagDepth > 0 && quoteChar != 0) {
                if (c == quoteChar) {
                    quoteChar = 0;
                }
            } else if (tagDepth > 0 && (c == '\'' || c == '"')) {
                quoteChar = c;
            } else if (tagDepth > 0 && c == '>') {
                tagDepth--;
            } else if (c == '<' && findClosingAngle(raw, i) > i) {
                tagDepth++;
            }

            if (c == '%' && i + 2 < len) {
                int close = findClosingPercent(raw, i + 1);
                if (close > i + 1) {
                    String inner = raw.substring(i + 1, close);
                    CompiledToken parsed = parseTokenBody(inner, '%' + inner + '%', tagDepth > 0, false, 0);
                    if (parsed != null) {
                        if (!literalBuf.isEmpty()) {
                            segments.add(new LiteralSegment(literalBuf.toString()));
                            literalBuf.setLength(0);
                        }
                        int idx = tokens.size();
                        tokens.add(parsed);
                        segments.add(new TokenSegment(idx, tagDepth > 0));
                        if (tagDepth > 0) {
                            hasAttrTokens = true;
                        } else {
                            mmTemplateBuf.append('<').append(syntheticTag(idx)).append('>');
                        }
                        if (parsed.requiresViewer()) {
                            needsViewer = true;
                        }
                        i = close + 1;
                        continue;
                    }
                }
            }

            literalBuf.append(c);
            mmTemplateBuf.append(c);
            i++;
        }

        if (!literalBuf.isEmpty()) {
            segments.add(new LiteralSegment(literalBuf.toString()));
        }

        if (tokens.isEmpty()) {
            return staticOf(raw);
        }

        return new CompiledPlaceholderTemplate(
                raw,
                hasAttrTokens ? "" : mmTemplateBuf.toString(),
                segments.toArray(Segment[]::new),
                tokens.toArray(CompiledToken[]::new),
                hasAttrTokens,
                Map.copyOf(nativeTags),
                needsViewer
        );
    }

    private static CompiledPlaceholderTemplate staticOf(String raw) {
        return new CompiledPlaceholderTemplate(raw, raw, new Segment[0], new CompiledToken[0], false, Map.of(), false);
    }

    public String raw() {
        return raw;
    }

    public boolean isStatic() {
        return !hasPercentTokens && nativeTags.isEmpty();
    }

    public boolean hasPercentTokens() {
        return hasPercentTokens;
    }

    public boolean hasNativePapiTags() {
        return !nativeTags.isEmpty();
    }

    public boolean requiresViewer() {
        return requiresViewer;
    }

    public int tokenCount() {
        return tokens.length;
    }

    /**
     * Evaluates every compiled token into a compact {@code String[]} snapshot for pre-deserialization
     * diff comparison. Returns an empty array when the template is static or {@code backend == null}.
     */
    public String[] evaluateTokenValues(
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer
    ) {
        if (tokens.length == 0 || backend == null || !backend.isAvailable()) {
            return EMPTY_VALUES;
        }
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        String[] values = new String[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            values[i] = tokens[i].evaluate(backend, owner, viewer, scope);
        }
        return values;
    }

    /**
     * Evaluates this template to a plain string (suitable for commands, conditions, material names,
     * and non-MiniMessage strings).
     */
    public String evaluatePlain(
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer
    ) {
        if (!hasPercentTokens || backend == null || !backend.isAvailable()) {
            return raw;
        }
        PlaceholderEvalScope scope = PlaceholderEvalScope.current();
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (Segment seg : segments) {
            if (seg instanceof LiteralSegment lit) {
                out.append(lit.text());
            } else if (seg instanceof TokenSegment tok) {
                CompiledToken ct = tokens[tok.tokenIndex()];
                String val = ct.evaluate(backend, owner, viewer, scope);
                out.append(val != null ? val : ct.rawFallback);
            }
        }
        return out.toString();
    }

    public String plainFromValues(String[] values) {
        if (!hasPercentTokens || values.length != tokens.length) {
            return raw;
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (Segment segment : segments) {
            if (segment instanceof LiteralSegment literal) {
                out.append(literal.text());
            } else if (segment instanceof TokenSegment token) {
                int index = token.tokenIndex();
                out.append(values[index] == null ? tokens[index].rawFallback : values[index]);
            }
        }
        return out.toString();
    }

    /**
     * Evaluates and renders this template directly into an Adventure {@link Component} using
     * MiniMessage, safely converting legacy {@code §}/{@code &amp;}/hex color codes returned by
     * third-party expansions while preventing MiniMessage tag injection.
     */
    public Component renderComponent(
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            MiniMessage mm,
            TagResolver... extraResolvers
    ) {
        if (raw.isEmpty()) {
            return Component.empty();
        }
        if (isStatic() || backend == null || !backend.isAvailable()) {
            return deserialize(mm, raw, extraResolvers);
        }
        String[] values = evaluateTokenValues(backend, owner, viewer);
        return renderComponentFromValues(values, backend, owner, viewer, mm, extraResolvers);
    }

    /**
     * Renders an Adventure {@link Component} using previously evaluated token values from
     * {@link #evaluateTokenValues(ExternalPlaceholderBackend, OfflinePlayer, Player)} to avoid
     * duplicate expansion calls after a diff check.
     */
    public Component renderComponentFromValues(
            @Nullable String[] preEvaluatedValues,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            MiniMessage mm,
            TagResolver... extraResolvers
    ) {
        if (raw.isEmpty()) {
            return Component.empty();
        }
        if (isStatic() || backend == null || !backend.isAvailable()) {
            return deserialize(mm, raw, extraResolvers);
        }
        String[] values = (preEvaluatedValues != null && preEvaluatedValues.length == tokens.length)
                ? preEvaluatedValues
                : evaluateTokenValues(backend, owner, viewer);

        if (hasPercentTokens && !hasAttributeTokens && nativeTags.isEmpty()
                && (extraResolvers == null || extraResolvers.length == 0)) {
            FastSplice splice = resolveFastSplice(mm);
            if (splice != null) {
                return renderFastSplice(splice, values);
            }
        }

        String targetMarkup;
        if (!hasPercentTokens) {
            targetMarkup = raw;
        } else if (!hasAttributeTokens) {
            targetMarkup = miniMessageBodyTemplate;
        } else {
            StringBuilder sb = new StringBuilder(raw.length() + 24);
            for (Segment seg : segments) {
                if (seg instanceof LiteralSegment lit) {
                    sb.append(lit.text());
                } else if (seg instanceof TokenSegment tok) {
                    int idx = tok.tokenIndex();
                    String val = values[idx];
                    if (tok.inTagAttribute()) {
                        sb.append(val != null
                                ? LegacyTextConverter.escapeMiniMessageAttribute(val)
                                : tokens[idx].rawFallback);
                    } else {
                        sb.append('<').append(syntheticTag(idx)).append('>');
                    }
                }
            }
            targetMarkup = sb.toString();
        }

        if (tokens.length == 1 && tokens[0].nativeTag && (extraResolvers == null || extraResolvers.length == 0)) {
            return mm.deserialize(targetMarkup, new PreEvaluatedPapiResolver(nativeTags, values));
        }
        if (tokens.length == 1 && !hasAttributeTokens && nativeTags.isEmpty()
                && (extraResolvers == null || extraResolvers.length == 0)) {
            return mm.deserialize(targetMarkup, TagResolver.resolver(syntheticTag(0), valueTag(tokens[0], values[0])));
        }
        TagResolver.Builder resolverBuilder = TagResolver.builder();
        if (extraResolvers != null) {
            for (TagResolver r : extraResolvers) {
                if (r != null) {
                    resolverBuilder.resolver(r);
                }
            }
        }
        if (hasPercentTokens) {
            for (int i = 0; i < tokens.length; i++) {
                CompiledToken token = tokens[i];
                if (token.nativeTag || token.inTagAttribute) {
                    continue;
                }
                resolverBuilder.tag(syntheticTag(i), valueTag(token, values[i]));
            }
        }
        if (!nativeTags.isEmpty()) {
            resolverBuilder.resolver(new PreEvaluatedPapiResolver(nativeTags, values));
        }
        return mm.deserialize(targetMarkup, resolverBuilder.build());
    }

    /**
     * Convenience helper comparing two evaluated token value snapshots.
     */
    public static boolean valuesEqual(@Nullable String[] previous, @Nullable String[] current) {
        return Arrays.equals(previous, current);
    }

    private static Component deserialize(MiniMessage mm, String text, @Nullable TagResolver[] resolvers) {
        if (resolvers == null || resolvers.length == 0) {
            return mm.deserialize(text);
        }
        return mm.deserialize(text, TagResolver.resolver(resolvers));
    }

    private static @Nullable Player resolveOnlinePlayer(@Nullable OfflinePlayer owner, @Nullable Player fallback) {
        if (owner instanceof Player p) {
            return p;
        }
        if (owner != null) {
            Player online = owner.getPlayer();
            if (online != null) {
                return online;
            }
        }
        return fallback;
    }

    private static int findClosingPercent(String s, int fromIndex) {
        int len = s.length();
        boolean seenUnderscore = false;
        int braceDepth = 0;
        for (int i = fromIndex; i < len; i++) {
            char c = s.charAt(i);
            if (c == '{') {
                braceDepth++;
            } else if (c == '}' && braceDepth > 0) {
                braceDepth--;
            } else if (c == '%') {
                return braceDepth == 0 ? i : -1;
            } else if (c == '_' && braceDepth == 0) {
                seenUnderscore = true;
            } else if (c == ' ' && !seenUnderscore && braceDepth == 0) {
                return -1;
            } else if (c == '\n' || c == '\r') {
                return -1;
            }
        }
        return -1;
    }

    static @Nullable CompiledToken parseTokenBody(
            String body,
            String rawFallback,
            boolean inTagAttribute,
            boolean nativeTag,
            int depth
    ) {
        if (body.isEmpty()) {
            return null;
        }
        TokenKind kind = TokenKind.DEFAULT;
        String rest = body;
        if (rest.regionMatches(true, 0, "viewer:", 0, 7)) {
            kind = TokenKind.VIEWER;
            rest = rest.substring(7);
        } else if (rest.regionMatches(true, 0, "owner:", 0, 6)) {
            kind = TokenKind.OWNER;
            rest = rest.substring(6);
        } else if (rest.regionMatches(true, 0, "rel_", 0, 4)) {
            kind = TokenKind.RELATIONAL;
            rest = rest.substring(4);
        }

        int sep = rest.indexOf('_');
        if (sep <= 0) {
            return null;
        }
        for (int i = 0; i < sep; i++) {
            char ch = rest.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '<' || ch == '>' || ch == '{' || ch == '}') {
                return null;
            }
        }
        String id = rest.substring(0, sep).toLowerCase(Locale.ROOT);
        String params = rest.substring(sep + 1);

        if (depth < MAX_NEST_DEPTH && params.indexOf('{') >= 0 && params.indexOf('}') > params.indexOf('{')) {
            ParamPart[] parts = parseNestedParams(params, depth + 1);
            if (parts != null) {
                return new CompiledToken(kind, id, null, parts, rawFallback, inTagAttribute, nativeTag);
            }
        }
        return new CompiledToken(kind, id, params, null, rawFallback, inTagAttribute, nativeTag);
    }

    private static @Nullable ParamPart[] parseNestedParams(String params, int nextDepth) {
        List<ParamPart> parts = new ArrayList<>(4);
        StringBuilder lit = new StringBuilder();
        boolean foundNested = false;
        int len = params.length();
        int i = 0;
        while (i < len) {
            char c = params.charAt(i);
            if (c == '{') {
                int close = findMatchingBrace(params, i + 1);
                if (close > i + 1) {
                    String inner = params.substring(i + 1, close);
                    CompiledToken nested = parseTokenBody(inner, '{' + inner + '}', false, false, nextDepth);
                    if (nested != null) {
                        if (!lit.isEmpty()) {
                            parts.add(new LiteralParamPart(lit.toString()));
                            lit.setLength(0);
                        }
                        parts.add(new NestedTokenParamPart(nested));
                        foundNested = true;
                        i = close + 1;
                        continue;
                    }
                }
            }
            lit.append(c);
            i++;
        }
        if (!foundNested) {
            return null;
        }
        if (!lit.isEmpty()) {
            parts.add(new LiteralParamPart(lit.toString()));
        }
        return parts.toArray(ParamPart[]::new);
    }

    private static int findMatchingBrace(String s, int from) {
        int depth = 1;
        for (int i = from, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean containsNativePapiTagHint(String raw) {
        int len = raw.length();
        if (len < 6 || raw.indexOf('<') < 0) {
            return false;
        }
        for (int i = 1; i <= len - 5; i++) {
            char prev = raw.charAt(i - 1);
            if (prev != '<' && prev != '_') continue;
            char c = raw.charAt(i);
            if (c != 'p' && c != 'P') continue;
            if (raw.regionMatches(true, i, "papi:", 0, 5)
                    || (i <= len - 12 && raw.regionMatches(true, i, "papi_parsed:", 0, 12))) {
                return true;
            }
        }
        return false;
    }

    private static int findClosingAngle(String s, int openIdx) {
        char quote = 0;
        boolean esc = false;
        for (int i = openIdx + 1, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (esc) {
                esc = false;
                continue;
            }
            if (c == '\\') {
                esc = true;
                continue;
            }
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static Tag valueTag(CompiledToken token, @Nullable String value) {
        return Tag.selfClosingInserting(value != null
                ? LegacyTextConverter.toSafeComponent(value) : Component.text(token.rawFallback));
    }

    private record NativeKey(String name, String argument) { }

    private record NativeTagMatch(NativeKey key, CompiledToken token) { }

    private @Nullable FastSplice resolveFastSplice(MiniMessage mm) {
        if (spliceUnsupported) return null;
        FastSplice[] slots = cachedSplices;
        for (FastSplice entry : slots) {
            if (entry.mm == mm) return entry;
        }
        String lower = miniMessageBodyTemplate.toLowerCase(Locale.ROOT);
        if (lower.contains("<gradient") || lower.contains("<rainbow")
                || lower.contains("<transition") || lower.contains("<pride")) {
            spliceUnsupported = true;
            return null;
        }
        TagResolver.Builder tb = TagResolver.builder();
        for (int i = 0; i < tokens.length; i++) {
            tb.tag(syntheticTag(i), Tag.selfClosingInserting(Component.text("\uE000" + i + "\uE001")));
        }
        Component probe = mm.deserialize(miniMessageBodyTemplate, tb.build());
        List<@Nullable Component> parts = new ArrayList<>(tokens.length * 2 + 1);
        int[] tokIdx = new int[tokens.length];
        Style[] tokStyle = new Style[tokens.length];
        int[] seen = new int[1];
        if (!flattenProbe(probe, Style.empty(), parts, tokIdx, tokStyle, seen) || seen[0] != tokens.length) {
            spliceUnsupported = true;
            return null;
        }
        FastSplice built = new FastSplice(mm, parts.toArray(Component[]::new), tokIdx, tokStyle);
        synchronized (this) {
            FastSplice[] current = cachedSplices;
            for (FastSplice entry : current) {
                if (entry.mm == mm) return entry;
            }
            int nextLen = Math.min(MAX_SPLICE_SLOTS, current.length + 1);
            FastSplice[] next = new FastSplice[nextLen];
            next[0] = built;
            System.arraycopy(current, 0, next, 1, nextLen - 1);
            cachedSplices = next;
        }
        return built;
    }

    private boolean flattenProbe(Component node, Style inherited, List<@Nullable Component> parts,
                                 int[] tokIdx, Style[] tokStyle, int[] seen) {
        Style effective = node.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (node instanceof TextComponent tc) {
            String content = tc.content();
            if (content.length() >= 3 && content.charAt(0) == '\uE000' && content.charAt(content.length() - 1) == '\uE001') {
                if (!tc.children().isEmpty() || seen[0] >= tokIdx.length) return false;
                try {
                    int idx = Integer.parseInt(content, 1, content.length() - 1, 10);
                    if (idx < 0 || idx >= tokens.length) return false;
                    tokIdx[seen[0]] = idx;
                    tokStyle[seen[0]] = effective;
                    seen[0]++;
                    parts.add(null);
                    return true;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
            if (content.indexOf('\uE000') >= 0 || content.indexOf('\uE001') >= 0) return false;
            if (!content.isEmpty()) parts.add(Component.text(content, effective));
        } else {
            parts.add(node.children().isEmpty() ? node.style(effective) : node.children(List.of()).style(effective));
        }
        for (Component child : node.children()) {
            if (!flattenProbe(child, effective, parts, tokIdx, tokStyle, seen)) return false;
        }
        return true;
    }

    private Component renderFastSplice(FastSplice splice, String[] values) {
        Component[] parts = splice.staticParts;
        int slot = 0;
        if (parts.length == 1 && parts[0] == null) {
            return styledToken(splice.tokenIndices[0], splice.tokenStyles[0], values);
        }
        var out = new ArrayList<Component>(parts.length);
        for (Component part : parts) {
            if (part != null) {
                out.add(part);
            } else {
                out.add(styledToken(splice.tokenIndices[slot], splice.tokenStyles[slot], values));
                slot++;
            }
        }
        return Component.empty().children(out);
    }

    private Component styledToken(int idx, Style style, String[] values) {
        String val = values[idx];
        Component c = val != null ? LegacyTextConverter.toSafeComponent(val) : Component.text(tokens[idx].rawFallback);
        if (style.isEmpty()) return c;
        if (c instanceof TextComponent tc && tc.children().isEmpty() && tc.style().isEmpty()) {
            return Component.text(tc.content(), style);
        }
        return Component.text("", style).append(c);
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
        if (!args.hasNext()) return first.trim();
        StringBuilder joined = new StringBuilder(first);
        while (args.hasNext()) joined.append(':').append(args.pop().value());
        return joined.toString().trim();
    }

    static @Nullable CompiledToken compileNativeToken(String name, String argument) {
        String prefixed = switch (name) {
            case "owner_papi", "owner_papi_parsed" -> "owner:" + argument;
            case "viewer_papi", "viewer_papi_parsed" -> "viewer:" + argument;
            case "rel_papi", "rel_papi_parsed" -> argument.regionMatches(true, 0, "rel_", 0, 4)
                    ? argument : "rel_" + argument;
            default -> argument;
        };
        return parseTokenBody(prefixed, '%' + argument + '%', false, true, 0);
    }

    private record PreEvaluatedPapiResolver(Map<NativeKey, Integer> indexes, String[] values) implements TagResolver {
        @Override
        public boolean has(String name) {
            return isPapiTag(name);
        }

        @Override
        public @Nullable Tag resolve(String name, ArgumentQueue arguments, Context context) {
            if (!arguments.hasNext()) {
                return null;
            }
            String argument = joinArguments(arguments);
            Integer index = indexes.get(new NativeKey(name, argument));
            if (index == null) {
                return null;
            }
            String value = values[index];
            Component component = value == null ? Component.text('%' + argument + '%')
                    : name.endsWith("_parsed") ? SafeMiniMessage.deserialize(SafeProfile.SAFE_USER, value)
                    : LegacyTextConverter.toSafeComponent(value);
            return Tag.selfClosingInserting(component);
        }
    }

    private static @Nullable NativeTagMatch tryParseNativePapiTag(String raw, int openIdx, int closeIdx) {
        int colon = raw.indexOf(':', openIdx + 1);
        if (colon <= openIdx + 1 || colon >= closeIdx) {
            return null;
        }
        String tagName = raw.substring(openIdx + 1, colon).trim().toLowerCase(Locale.ROOT);
        if (!isPapiTag(tagName)) {
            return null;
        }
        String argument = raw.substring(colon + 1, closeIdx).trim();
        if (argument.indexOf('\'') >= 0 || argument.indexOf('"') >= 0 || argument.indexOf('\\') >= 0) {
            String[] parsed = new String[1];
            MiniMessage.miniMessage().deserialize(raw.substring(openIdx, closeIdx + 1),
                    TagResolver.resolver(tagName, (args, context) -> {
                        if (args.hasNext()) parsed[0] = joinArguments(args);
                        return Tag.selfClosingInserting(Component.empty());
                    }));
            if (parsed[0] == null) return null;
            argument = parsed[0];
        }
        CompiledToken token = compileNativeToken(tagName, argument);
        return token == null ? null : new NativeTagMatch(new NativeKey(tagName, argument), token);
    }

}
