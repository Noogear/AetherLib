package com.aether.text;

import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.ParsingException;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Production-grade non-blocking MiniMessage linter for YAML language files.
 *
 * <p>Unlike raw {@code strict(true)} (which flags idiomatic Minecraft lines like
 * {@code "<red>Error!"} as unclosed), {@link #lint(String)} targets genuine markup defects with
 * zero false positives: unclosed quotes inside tags, malformed/unclosed angle brackets, mismatched
 * closing tags, invalid arguments in {@code <gradient>}/{@code <click>}/{@code <hover>}/
 * {@code <btn_*>}, and unclosed multi-arg interactive/gradient tags. Use {@link #lintStrict(String)}
 * if explicit closing of every color tag is desired.
 */
public final class MiniMessageLinter {

    public record LintIssue(String message, int startIndex, int endIndex) {
    }

    private static final TagResolver ALL_TAGS = TagResolver.resolver(
            StandardTags.defaults(),
            AetherTagPack.build(ThemePalette.DEFAULT, Locale.US)
    );

    private static final MiniMessage STRICT_MM = MiniMessage.builder()
            .strict(true)
            .tags(ALL_TAGS)
            .build();

    private static final java.util.Set<String> REQUIRE_EXPLICIT_CLOSE = java.util.Set.of(
            "click", "hover", "btn_run", "btn_suggest", "btn_copy", "insertion"
    );

    private MiniMessageLinter() {
    }

    /**
     * Lints {@code raw} for genuine MiniMessage syntax defects without flagging idiomatic trailing
     * color/decoration tags such as {@code "<green>Saved!"}.
     */
    public static List<LintIssue> lint(@Nullable String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('<') < 0) {
            return List.of();
        }
        String sanitized = raw.replace("<noprefix>", "");
        String normalized = AetherText.normalizePlaceholders(sanitized, null);
        List<LintIssue> issues = new ArrayList<>(1);

        // 1. Check unclosed quotes inside <...> tags
        checkTagQuotes(normalized, issues);
        if (!issues.isEmpty()) {
            return issues;
        }

        // 2. Run strict parse and filter out benign trailing open color/decoration tags
        try {
            STRICT_MM.deserialize(normalized);
        } catch (ParsingException ex) {
            String detail = ex.detailMessage() != null ? ex.detailMessage() : "";
            if (!isBenignTrailingOpenTag(detail)) {
                issues.add(new LintIssue(detail, ex.startIndex(), ex.endIndex()));
            }
        } catch (Throwable ex) {
            issues.add(new LintIssue(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(), -1, -1));
        }
        return issues;
    }

    /**
     * Strict lint requiring every opened tag (including trailing simple color tags) to be closed.
     */
    public static List<LintIssue> lintStrict(@Nullable String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('<') < 0) {
            return List.of();
        }
        String sanitized = raw.replace("<noprefix>", "");
        String normalized = AetherText.normalizePlaceholders(sanitized, null);
        List<LintIssue> issues = new ArrayList<>(1);
        try {
            STRICT_MM.deserialize(normalized);
        } catch (ParsingException ex) {
            issues.add(new LintIssue(ex.detailMessage(), ex.startIndex(), ex.endIndex()));
        } catch (Throwable ex) {
            issues.add(new LintIssue(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName(), -1, -1));
        }
        return issues;
    }

    private static boolean isBenignTrailingOpenTag(String detail) {
        String marker = "End of string found with open tags:";
        int idx = detail.indexOf(marker);
        if (idx < 0) {
            return false;
        }
        String list = detail.substring(idx + marker.length()).trim();
        if (list.isEmpty()) {
            return true;
        }
        for (String token : list.split(",")) {
            String tag = token.trim().toLowerCase(Locale.ROOT);
            int colon = tag.indexOf(':');
            String base = colon > 0 ? tag.substring(0, colon) : tag;
            if (REQUIRE_EXPLICIT_CLOSE.contains(base)) {
                return false;
            }
        }
        return true;
    }

    private static void checkTagQuotes(String s, List<LintIssue> issues) {
        int len = s.length();
        int i = 0;
        while (i < len) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '<') {
                int open = i;
                char quote = 0;
                boolean closed = false;
                i++;
                while (i < len) {
                    char ch = s.charAt(i);
                    if (ch == '\\' && i + 1 < len) {
                        i += 2;
                        continue;
                    }
                    if (quote != 0) {
                        if (ch == quote) {
                            quote = 0;
                        }
                    } else if (ch == '\'' || ch == '"') {
                        quote = ch;
                    } else if (ch == '>') {
                        closed = true;
                        i++;
                        break;
                    } else if (ch == '\n' || ch == '\r') {
                        break;
                    }
                    i++;
                }
                if (quote != 0) {
                    issues.add(new LintIssue("Unclosed quote inside tag starting at index " + open, open, Math.min(i, len)));
                    return;
                }
                if (!closed && i == len && open + 1 < len && Character.isLetter(s.charAt(open + 1))) {
                    // Only flag if it clearly looks like a malformed tag (e.g. "<gradient:#fff")
                    String tail = s.substring(open + 1);
                    if (tail.contains(":") || tail.startsWith("/")) {
                        issues.add(new LintIssue("Unclosed tag bracket starting at index " + open, open, len));
                        return;
                    }
                }
                continue;
            }
            i++;
        }
    }
}
