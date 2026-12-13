package com.aether.dialog;

import com.aether.config.paper.MessageBundle;
import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;

public final class DialogTemplate {
    private static final Pattern TOKEN = Pattern.compile("\\{([a-zA-Z0-9_.:-]+)}");
    static final Pattern LANG = Pattern.compile("<lang:([a-zA-Z0-9_.:-]+)>");
    private static final Pattern INSERTION = Pattern.compile("\uFDD0([0-9]+)\uFDD1");
    private static MiniMessage mini() {
        return AetherText.miniMessage();
    }
    private static final Cache<String, DialogTemplate> CACHE = Caffeine.newBuilder().maximumSize(2048).build();
    private static final int MAX_LANG_DEPTH = 8;
    public static final DialogTemplate EMPTY = new DialogTemplate("");

    private final String raw;
    private final String prepared;
    private final String[] literals;
    private final String[] keys;
    private final String[] markupLiterals;
    private final String[] markupKeys;
    private final boolean[] markupInAttribute;
    private final boolean[] markupRichAttr;
    private final char[] markupQuote;
    private final boolean hasAttrTokens;
    private final boolean hasLang;
    private final boolean hasInlineClick;
    private final CompiledPlaceholderTemplate plain;
    private final CompiledPlaceholderTemplate[] plainParts;
    private final CompiledPlaceholderTemplate[] markupParts;
    private final CompiledPlaceholderTemplate markup;
    private final Component constant;
    private final Component componentTemplate;

    public DialogTemplate(String raw) {
        this.raw = raw == null ? "" : raw;
        this.hasLang = LANG.matcher(this.raw).find();
        this.hasInlineClick = this.raw.contains("<dialog_click:");
        this.prepared = this.hasInlineClick ? InlineClickTagResolver.prepare(this.raw) : this.raw;

        // Parse plain {var} tokens on raw text.
        List<String> rawParts = new ArrayList<>();
        List<String> rawNames = new ArrayList<>();
        Matcher rawMatcher = TOKEN.matcher(this.raw);
        int end = 0;
        while (rawMatcher.find()) {
            rawParts.add(this.raw.substring(end, rawMatcher.start()));
            rawNames.add(rawMatcher.group(1));
            end = rawMatcher.end();
        }
        rawParts.add(this.raw.substring(end));
        this.keys = rawNames.toArray(String[]::new);
        this.literals = rawParts.toArray(String[]::new);

        // Parse markup {var} tokens on prepared text with proper MiniMessage tag-attribute detection.
        List<String> mParts = new ArrayList<>();
        List<String> mNames = new ArrayList<>();
        List<Boolean> mInAttr = new ArrayList<>();
        List<Boolean> mRichAttr = new ArrayList<>();
        List<Character> mQuotes = new ArrayList<>();
        StringBuilder tagged = new StringBuilder(this.prepared.length());
        boolean anyAttr = false;
        Matcher mMatcher = TOKEN.matcher(this.prepared);
        int mEnd = 0;
        while (mMatcher.find()) {
            String literal = this.prepared.substring(mEnd, mMatcher.start());
            mParts.add(literal);
            tagged.append(literal);
            char quote = activeTagQuote(this.prepared, mMatcher.start());
            boolean inAttr = quote != 0xFFFF;
            boolean richAttr = inAttr && isRichMiniMessageAttr(this.prepared, mMatcher.start());
            if (inAttr) {
                anyAttr = true;
                tagged.append(mMatcher.group());
            } else {
                tagged.append("<aether_value_").append(mNames.size()).append('>');
            }
            mNames.add(mMatcher.group(1));
            mInAttr.add(inAttr);
            mRichAttr.add(richAttr);
            mQuotes.add(quote == 0xFFFF ? 0 : quote);
            mEnd = mMatcher.end();
        }
        mParts.add(this.prepared.substring(mEnd));
        tagged.append(mParts.getLast());

        this.markupKeys = mNames.toArray(String[]::new);
        this.markupLiterals = mParts.toArray(String[]::new);
        this.markupInAttribute = new boolean[mInAttr.size()];
        this.markupRichAttr = new boolean[mRichAttr.size()];
        this.markupQuote = new char[mQuotes.size()];
        for (int i = 0; i < mInAttr.size(); i++) {
            this.markupInAttribute[i] = mInAttr.get(i);
            this.markupRichAttr[i] = mRichAttr.get(i);
            this.markupQuote[i] = mQuotes.get(i);
        }
        this.hasAttrTokens = anyAttr;

        this.plain = CompiledPlaceholderTemplate.compileCached(this.raw);
        this.plainParts = keys.length == 0 || plain.isStatic() ? null : rawParts.stream()
                .map(CompiledPlaceholderTemplate::compileCached).toArray(CompiledPlaceholderTemplate[]::new);
        this.markupParts = !anyAttr || plain.isStatic() ? null : mParts.stream()
                .map(CompiledPlaceholderTemplate::compileCached).toArray(CompiledPlaceholderTemplate[]::new);
        this.markup = anyAttr ? null
                : (hasInlineClick || markupKeys.length > 0 ? CompiledPlaceholderTemplate.compileCached(tagged.toString()) : plain);

        boolean reusableMarkup = plain.isStatic() && !hasLang && !hasInlineClick && !anyAttr;
        this.constant = reusableMarkup && markupKeys.length == 0 ? mini().deserialize(this.prepared) : null;
        if (reusableMarkup && markupKeys.length > 0 && this.prepared.indexOf('\uFDD0') < 0 && this.prepared.indexOf('\uFDD1') < 0) {
            var placeholders = TagResolver.builder();
            for (int index = 0; index < markupKeys.length; index++) {
                placeholders.resolver(Placeholder.unparsed("aether_value_" + index, "\uFDD0" + index + "\uFDD1"));
            }
            this.componentTemplate = mini().deserialize(tagged.toString(), placeholders.build());
        } else {
            this.componentTemplate = null;
        }
    }

    public String raw() { return raw; }

    static DialogTemplate cached(String text) { return CACHE.get(text == null ? "" : text, DialogTemplate::new); }
    static void clearCache() { CACHE.invalidateAll(); }

    public boolean playerIndependent() {
        return keys.length == 0 && plain.isStatic() && !hasInlineClick;
    }

    public boolean playerIndependent(MessageBundle messages) {
        if (!playerIndependent()) return false;
        if (!hasLang || messages == null) return true;
        Locale defaultLocale = messages.defaultLocale();
        String expandedDefault = expandLang(raw, defaultLocale, messages, 0);
        if (!expandedDefault.equals(raw) && !cached(expandedDefault).playerIndependent()) return false;
        for (Locale locale : messages.loadedLocales()) {
            if (locale.equals(defaultLocale)) continue;
            String expanded = expandLang(raw, locale, messages, 0);
            if (!expanded.equals(raw) && !cached(expanded).playerIndependent()) return false;
        }
        return true;
    }

    public String plain(Player player, Function<String, ?> variables) {
        return plain(player, null, null, variables);
    }

    public String plain(Player player, Locale locale, MessageBundle messages, Function<String, ?> variables) {
        if (hasLang && messages != null) {
            String expanded = expandLang(raw, locale, messages, 0);
            if (!expanded.equals(raw)) {
                return cached(expanded).plain(player, null, null, variables);
            }
        }
        var backend = AetherText.externalPlaceholderBackend();
        if (keys.length == 0) return plain.evaluatePlain(backend, player, player);
        StringBuilder result = new StringBuilder(raw.length());
        for (int index = 0; index < keys.length; index++) {
            result.append(plainParts == null ? literals[index] : plainParts[index].evaluatePlain(backend, player, player));
            append(result, keys[index], variables.apply(keys[index]));
        }
        int last = keys.length;
        return result.append(plainParts == null ? literals[last] : plainParts[last].evaluatePlain(backend, player, player)).toString();
    }

    private static void append(StringBuilder target, String key, Object value) {
        if (value == null) target.append('{').append(key).append('}');
        else target.append(value);
    }

    public Component component(Player player, Locale locale, MessageBundle messages,
                               Function<String, ?> variables, TagResolver inline) {
        if (hasLang && messages != null) {
            String expanded = expandLang(raw, locale, messages, 0);
            if (!expanded.equals(raw)) {
                return cached(expanded).component(player, locale, null, variables, inline);
            }
        }
        if (constant != null) return constant;
        if (componentTemplate != null) {
            return componentTemplate.replaceText(TextReplacementConfig.builder().match(INSERTION)
                    .replacement((match, _) -> {
                        String key = markupKeys[Integer.parseInt(match.group(1))];
                        Object value = variables.apply(key);
                        return value instanceof Component component ? component
                                : Component.text(value == null ? "{" + key + "}" : value.toString());
                    }).build());
        }
        var tags = TagResolver.builder().resolver(inline);
        var backend = AetherText.externalPlaceholderBackend();
        if (hasAttrTokens) {
            StringBuilder resolved = new StringBuilder(prepared.length() + 16);
            for (int index = 0; index < markupKeys.length; index++) {
                resolved.append(markupParts == null ? markupLiterals[index]
                        : markupParts[index].evaluatePlain(backend, player, player));
                if (markupInAttribute[index]) {
                    Object value = variables.apply(markupKeys[index]);
                    if (value == null) {
                        resolved.append('{').append(markupKeys[index]).append('}');
                    } else if (markupRichAttr[index] && markupQuote[index] != 0) {
                        String tag = "aether_value_" + index;
                        resolved.append('<').append(tag).append('>');
                        bindValue(tags, tag, markupKeys[index], value);
                    } else {
                        String rawValue = value.toString();
                        String sanitized = markupRichAttr[index] ? mini().escapeTags(rawValue) : rawValue;
                        resolved.append(escapeAttribute(sanitized, markupQuote[index]));
                    }
                } else {
                    String tag = "aether_value_" + index;
                    resolved.append('<').append(tag).append('>');
                    bindValue(tags, tag, markupKeys[index], variables.apply(markupKeys[index]));
                }
            }
            int last = markupKeys.length;
            resolved.append(markupParts == null ? markupLiterals[last]
                    : markupParts[last].evaluatePlain(backend, player, player));
            return mini().deserialize(resolved.toString(), tags.build());
        }
        for (int index = 0; index < markupKeys.length; index++) {
            bindValue(tags, "aether_value_" + index, markupKeys[index], variables.apply(markupKeys[index]));
        }
        return markup.renderComponent(backend, player, player, mini(), tags.build());
    }

    private static void bindValue(TagResolver.Builder tags, String tag, String key, Object value) {
        tags.resolver(value instanceof Component component ? Placeholder.component(tag, component)
                : Placeholder.unparsed(tag, value == null ? "{" + key + "}" : value.toString()));
    }

    static String expandLang(String input, Locale locale, MessageBundle messages, int depth) {
        if (depth >= MAX_LANG_DEPTH || messages == null || !input.contains("<lang:")) return input;
        Matcher matcher = LANG.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder out = new StringBuilder(input.length() + 32);
        int end = 0;
        boolean changed = false;
        do {
            String key = matcher.group(1);
            String replacement = messages.rawOrNull(locale, key);
            out.append(input, end, matcher.start());
            if (replacement != null) {
                out.append(replacement);
                changed = true;
            } else {
                out.append(matcher.group());
            }
            end = matcher.end();
        } while (matcher.find());
        out.append(input, end, input.length());
        return changed ? expandLang(out.toString(), locale, messages, depth + 1) : input;
    }

    /**
     * Returns {@code 0xFFFF} if {@code pos} is outside any real MiniMessage tag;
     * otherwise returns the active quote character ({@code '\''}, {@code '"'}, or {@code 0} if unquoted inside a tag).
     */
    private static char activeTagQuote(String text, int pos) {
        int tagDepth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < pos; i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\' && (tagDepth > 0 || (i + 1 < pos && text.charAt(i + 1) == '<'))) {
                escaped = true;
                continue;
            }
            if (tagDepth > 0 && quote != 0) {
                if (c == quote) quote = 0;
            } else if (tagDepth > 0 && (c == '\'' || c == '"')) {
                quote = c;
            } else if (tagDepth > 0 && c == '>') {
                tagDepth--;
            } else if (c == '<' && isRealTagStart(text, i)) {
                tagDepth++;
            }
        }
        return tagDepth > 0 ? quote : (char) 0xFFFF;
    }

    private static boolean isRealTagStart(String text, int openIdx) {
        if (openIdx + 1 >= text.length()) return false;
        char next = text.charAt(openIdx + 1);
        boolean validStart = (next >= 'a' && next <= 'z') || (next >= 'A' && next <= 'Z')
                || next == '/' || next == '#' || next == '!';
        if (!validStart) return false;
        char quote = 0;
        boolean esc = false;
        for (int i = openIdx + 1, n = text.length(); i < n; i++) {
            char c = text.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\') { esc = true; continue; }
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '>') {
                return true;
            } else if (c == '<') {
                return false;
            }
        }
        return false;
    }

    private static boolean isRichMiniMessageAttr(String text, int pos) {
        int tagStart = -1;
        int tagDepth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int i = 0; i < pos; i++) {
            char c = text.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (c == '\\' && (tagDepth > 0 || (i + 1 < pos && text.charAt(i + 1) == '<'))) { escaped = true; continue; }
            if (tagDepth > 0 && quote != 0) {
                if (c == quote) quote = 0;
            } else if (tagDepth > 0 && (c == '\'' || c == '"')) {
                quote = c;
            } else if (tagDepth > 0 && c == '>') {
                tagDepth--;
            } else if (c == '<' && isRealTagStart(text, i)) {
                if (tagDepth == 0) tagStart = i;
                tagDepth++;
            }
        }
        if (tagStart < 0) return false;
        int nameStart = tagStart + 1;
        int nameEnd = nameStart;
        while (nameEnd < pos) {
            char c = text.charAt(nameEnd);
            if (c == ':' || c == '>') break;
            nameEnd++;
        }
        String tagName = text.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
        if (tagName.equals("hover") || tagName.equals("lang") || tagName.equals("tr")
                || tagName.equals("translate") || tagName.equals("lang_or") || tagName.equals("tr_or")
                || tagName.equals("translate_or")) {
            return true;
        }
        if (tagName.equals("dialog_click")) {
            int colons = 0;
            quote = 0;
            escaped = false;
            for (int i = nameEnd; i < pos; i++) {
                char c = text.charAt(i);
                if (escaped) { escaped = false; continue; }
                if (c == '\\') { escaped = true; continue; }
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == ':') {
                    colons++;
                }
            }
            return colons >= 3;
        }
        return false;
    }

    private static String escapeAttribute(String value, char quote) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || (quote != 0 && c == quote)) {
                out.append('\\').append(c);
            } else if (quote == 0 && (c == '>' || c == '<' || c == ':' || c == '\'' || c == '"')) {
                out.append('\\').append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
