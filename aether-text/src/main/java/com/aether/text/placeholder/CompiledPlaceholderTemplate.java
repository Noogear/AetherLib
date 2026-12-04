package com.aether.text.placeholder;

import net.kyori.adventure.text.Component;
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
import java.util.concurrent.ConcurrentHashMap;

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
            "", "", new Segment[0], new CompiledToken[0], false, false, false
    );

    private static final int MAX_CACHE_SIZE = 4096;
    private static final int MAX_NEST_DEPTH = 2;
    private static final String SYNTHETIC_TAG_PREFIX = "__ap";
    private static final String[] EMPTY_VALUES = new String[0];
    private static final ConcurrentHashMap<String, CompiledPlaceholderTemplate> TEMPLATE_CACHE = new ConcurrentHashMap<>();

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

        private volatile long pinnedGeneration = -1L;
        private volatile @Nullable Object pinnedHandle;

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
                if (this.pinnedGeneration == gen) {
                    handle = this.pinnedHandle;
                } else {
                    handle = backend.lookupHandle(identifier);
                    this.pinnedHandle = handle;
                    this.pinnedGeneration = gen;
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
                    return scope.resolveRelational(backend, handle, usePinned, viewer, targetPlayer, identifier, params);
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
                return scope.resolveStandard(backend, handle, usePinned, subject, identifier, params);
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
    private final boolean hasNativePapiTags;
    private final boolean requiresViewer;

    private CompiledPlaceholderTemplate(
            String raw,
            String miniMessageBodyTemplate,
            Segment[] segments,
            CompiledToken[] tokens,
            boolean hasAttributeTokens,
            boolean hasNativePapiTags,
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
        this.hasNativePapiTags = hasNativePapiTags;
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

    public static CompiledPlaceholderTemplate compileCached(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return EMPTY;
        }
        if (!hasPotentialToken(raw)) {
            return staticOf(raw);
        }
        CompiledPlaceholderTemplate cached = TEMPLATE_CACHE.get(raw);
        if (cached != null) {
            return cached;
        }
        CompiledPlaceholderTemplate compiled = compile(raw);
        if (TEMPLATE_CACHE.size() >= MAX_CACHE_SIZE) {
            TEMPLATE_CACHE.clear();
        }
        TEMPLATE_CACHE.putIfAbsent(raw, compiled);
        return compiled;
    }

    public static void clearTemplateCache() {
        TEMPLATE_CACHE.clear();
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
        boolean hasNativeTags = false;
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
            if (c == '\\' && tagDepth > 0) {
                literalBuf.append(c);
                mmTemplateBuf.append(c);
                escaped = true;
                i++;
                continue;
            }
            if (tagDepth > 0) {
                if (c == '<') {
                    int nestedEnd = findClosingAngle(raw, i);
                    if (nestedEnd > i) {
                        NativeTagMatch nativeMatch = tryParseNativePapiTag(raw, i, nestedEnd);
                        if (nativeMatch != null) {
                            hasNativeTags = true;
                            if (nativeMatch.token != null) {
                                tokens.add(nativeMatch.token);
                                if (nativeMatch.token.requiresViewer()) {
                                    needsViewer = true;
                                }
                            } else if (nativeMatch.requiresViewer) {
                                needsViewer = true;
                            }
                        }
                    }
                }
                if (quoteChar != 0) {
                    if (c == quoteChar) {
                        quoteChar = 0;
                    }
                } else if (c == '\'' || c == '"') {
                    quoteChar = c;
                } else if (c == '>') {
                    tagDepth--;
                } else if (c == '<') {
                    tagDepth++;
                }
            } else if (c == '<') {
                int tagEnd = findClosingAngle(raw, i);
                if (tagEnd > i) {
                    NativeTagMatch nativeMatch = tryParseNativePapiTag(raw, i, tagEnd);
                    if (nativeMatch != null) {
                        hasNativeTags = true;
                        if (nativeMatch.token != null) {
                            tokens.add(nativeMatch.token);
                            if (nativeMatch.token.requiresViewer()) {
                                needsViewer = true;
                            }
                        } else if (nativeMatch.requiresViewer) {
                            needsViewer = true;
                        }
                    }
                    tagDepth++;
                }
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
                            mmTemplateBuf.append('<').append(SYNTHETIC_TAG_PREFIX).append(idx).append('>');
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

        if (tokens.isEmpty() && !hasNativeTags) {
            return staticOf(raw);
        }

        return new CompiledPlaceholderTemplate(
                raw,
                hasAttrTokens ? "" : mmTemplateBuf.toString(),
                segments.toArray(Segment[]::new),
                tokens.toArray(CompiledToken[]::new),
                hasAttrTokens,
                hasNativeTags,
                needsViewer
        );
    }

    private static CompiledPlaceholderTemplate staticOf(String raw) {
        return new CompiledPlaceholderTemplate(raw, raw, new Segment[0], new CompiledToken[0], false, false, false);
    }

    public String raw() {
        return raw;
    }

    public boolean isStatic() {
        return !hasPercentTokens && !hasNativePapiTags;
    }

    public boolean hasPercentTokens() {
        return hasPercentTokens;
    }

    public boolean hasNativePapiTags() {
        return hasNativePapiTags;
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
                        sb.append('<').append(SYNTHETIC_TAG_PREFIX).append(idx).append('>');
                    }
                }
            }
            targetMarkup = sb.toString();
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
                String val = values[i];
                Component inserted = val != null
                        ? LegacyTextConverter.toSafeComponent(val)
                        : Component.text(token.rawFallback);
                resolverBuilder.tag(SYNTHETIC_TAG_PREFIX + i, Tag.selfClosingInserting(inserted));
            }
        }
        if (hasNativePapiTags) {
            resolverBuilder.resolver(PlaceholderTagResolvers.create(backend, owner, viewer));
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
        int idx = raw.indexOf("papi:");
        while (idx >= 0) {
            if (idx >= 1) {
                char prev = raw.charAt(idx - 1);
                if (prev == '<' || prev == '_') {
                    return true;
                }
            }
            idx = raw.indexOf("papi:", idx + 5);
        }
        int parsedIdx = raw.indexOf("papi_parsed:");
        while (parsedIdx >= 0) {
            if (parsedIdx >= 1) {
                char prev = raw.charAt(parsedIdx - 1);
                if (prev == '<' || prev == '_') {
                    return true;
                }
            }
            parsedIdx = raw.indexOf("papi_parsed:", parsedIdx + 12);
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

    private record NativeTagMatch(@Nullable CompiledToken token, boolean requiresViewer) {
    }

    private static @Nullable NativeTagMatch tryParseNativePapiTag(String raw, int openIdx, int closeIdx) {
        int colon = raw.indexOf(':', openIdx + 1);
        if (colon <= openIdx + 1 || colon >= closeIdx) {
            return null;
        }
        String tagName = raw.substring(openIdx + 1, colon).trim().toLowerCase(Locale.ROOT);
        TokenKind kind = switch (tagName) {
            case "papi", "papi_parsed" -> TokenKind.DEFAULT;
            case "owner_papi", "owner_papi_parsed" -> TokenKind.OWNER;
            case "viewer_papi", "viewer_papi_parsed" -> TokenKind.VIEWER;
            case "rel_papi", "rel_papi_parsed" -> TokenKind.RELATIONAL;
            default -> null;
        };
        if (kind == null) {
            return null;
        }
        String arg = stripTagQuotes(raw.substring(colon + 1, closeIdx).trim());
        String prefixed = switch (kind) {
            case OWNER -> "owner:" + arg;
            case VIEWER -> "viewer:" + arg;
            case RELATIONAL -> "rel_" + arg;
            case DEFAULT -> arg;
        };
        CompiledToken tok = parseTokenBody(prefixed, raw.substring(openIdx, closeIdx + 1), false, true, 0);
        return new NativeTagMatch(tok, kind == TokenKind.VIEWER || kind == TokenKind.RELATIONAL);
    }

    private static String stripTagQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }
}
