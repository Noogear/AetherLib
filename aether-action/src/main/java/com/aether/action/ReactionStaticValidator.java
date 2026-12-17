package com.aether.action;

import com.aether.text.MiniMessageLinter;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared recursive static validator for {@link ReactionSpec} trees, MiniMessage linting,
 * and {@code <lang:...>} translation key verification across {@code aether-gui} and {@code aether-dialog}.
 */
public final class ReactionStaticValidator {

    private static final Pattern LANG_TAG = Pattern.compile("<lang:([a-zA-Z0-9_.:-]+)>");

    private ReactionStaticValidator() {}

    /** Recursively traverses every {@link ReactionSpec.ActionLine} inside a reaction AST tree. */
    public static void walkActionLines(
            @Nullable List<ReactionSpec> reactions,
            Consumer<ReactionSpec.ActionLine> visitor
    ) {
        if (reactions == null || reactions.isEmpty()) return;
        Objects.requireNonNull(visitor, "visitor");
        for (ReactionSpec spec : reactions) {
            if (spec == null) continue;
            switch (spec) {
                case ReactionSpec.ActionLine line -> visitor.accept(line);
                case ReactionSpec.Conditional branch -> {
                    walkActionLines(branch.actions(), visitor);
                    walkActionLines(branch.deny(), visitor);
                }
                case ReactionSpec.Targeted targeted -> walkActionLines(targeted.actions(), visitor);
                case ReactionSpec.WeightedRandom random -> {
                    for (var entry : random.entries()) {
                        walkActionLines(entry.actions(), visitor);
                    }
                }
            }
        }
    }

    /** Recursively parses a raw reaction line into {@code (prefix, payload)} and invokes {@code lineValidator}. */
    public static void validateActionLines(
            @Nullable List<ReactionSpec> reactions,
            BiConsumer<String, String> lineValidator
    ) {
        walkActionLines(reactions, line -> {
            String raw = line.raw().strip();
            if (raw.isEmpty()) return;
            int colon = raw.indexOf(':');
            if (colon <= 0) {
                lineValidator.accept(raw.toLowerCase(Locale.ROOT), "");
            } else {
                String prefix = raw.substring(0, colon).strip().toLowerCase(Locale.ROOT);
                String payload = raw.substring(colon + 1).strip();
                lineValidator.accept(prefix, payload);
            }
        });
    }

    /** Lints MiniMessage syntax and reports every issue message via {@code warnSink}. */
    public static void lintMiniMessage(@Nullable String text, Consumer<String> warnSink) {
        if (text == null || text.isBlank()) return;
        for (var issue : MiniMessageLinter.lint(text)) {
            warnSink.accept(issue.message());
        }
    }

    /**
     * Checks all {@code <lang:...>} keys inside {@code text}, verifying existence via {@code keyExists}
     * and optional missing-locale reporting via {@code missingLocales}.
     */
    public static void checkLangKeys(
            @Nullable String text,
            Predicate<String> keyExists,
            @Nullable Function<String, List<String>> missingLocales,
            Predicate<String> ignoreKey,
            Consumer<String> warnSink
    ) {
        if (text == null || text.isEmpty() || !text.contains("<lang:")) return;
        Matcher matcher = LANG_TAG.matcher(text);
        while (matcher.find()) {
            String key = matcher.group(1);
            if (ignoreKey.test(key)) continue;
            if (!keyExists.test(key)) {
                warnSink.accept("Missing translation " + key);
            } else if (missingLocales != null) {
                List<String> missing = missingLocales.apply(key);
                if (missing != null && !missing.isEmpty()) {
                    warnSink.accept("Translation " + key + " is missing in locales " + missing);
                }
            }
        }
    }
}
