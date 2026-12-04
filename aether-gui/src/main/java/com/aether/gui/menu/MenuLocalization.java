package com.aether.gui.menu;

import com.aether.config.paper.MessageBundle;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Resolves {@code <lang:key>} and {@code {lang:key}} tokens against a {@link MenuRegistry}'s
 * bound {@link MessageBundle} for the viewing player's locale, supporting recursive expansion
 * (depth-capped) so localized templates can freely embed placeholders and MiniMessage markup.
 */
public final class MenuLocalization {

    private static final int MAX_DEPTH = 3;

    private MenuLocalization() {
    }

    public static boolean containsLangToken(@Nullable String text) {
        if (text == null || text.length() < 8) {
            return false;
        }
        return text.contains("<lang:") || text.contains("{lang:")
                || text.contains("<LANG:") || text.contains("{LANG:");
    }

    public static String expand(@Nullable String text, @Nullable Player viewer, @Nullable MenuRegistry registry) {
        if (text == null || text.isEmpty() || registry == null) {
            return text != null ? text : "";
        }
        MessageBundle bundle = registry.messages();
        if (bundle == null || !containsLangToken(text)) {
            return text;
        }
        Locale locale = registry.resolveLocale(viewer);
        return expand(text, locale, bundle);
    }

    public static String expand(@Nullable String text, @Nullable Locale locale, @Nullable MessageBundle bundle) {
        if (text == null || text.isEmpty() || bundle == null || !containsLangToken(text)) {
            return text != null ? text : "";
        }
        String current = text;
        for (int depth = 0; depth < MAX_DEPTH && containsLangToken(current); depth++) {
            String next = expandOnce(current, locale, bundle);
            if (next.equals(current)) {
                break;
            }
            current = next;
        }
        return current;
    }

    public static Component render(
            @Nullable String text,
            @Nullable Player viewer,
            @Nullable MenuRegistry registry,
            TagResolver... resolvers
    ) {
        if (text == null || text.isEmpty()) {
            return Component.empty();
        }
        MessageBundle bundle = registry != null ? registry.messages() : null;
        if (bundle != null && containsLangToken(text)) {
            Locale locale = registry.resolveLocale(viewer);
            if (!text.contains("{lang:") && !text.contains("{LANG:")) {
                // Fast native MiniMessage <lang:key> TagResolver path (zero multi-pass string expansion)
                TagResolver langRes = bundle.asLangTagResolver(locale, resolvers);
                TagResolver combined = (resolvers == null || resolvers.length == 0)
                        ? langRes
                        : TagResolver.resolver(langRes, TagResolver.resolver(resolvers));
                return GuiItems.mm(text, combined);
            }
            return GuiItems.mm(expand(text, locale, bundle), resolvers);
        }
        return GuiItems.mm(text, resolvers);
    }

    private static String expandOnce(String input, @Nullable Locale locale, MessageBundle bundle) {
        int len = input.length();
        StringBuilder sb = new StringBuilder(len + 16);
        int i = 0;
        while (i < len) {
            char open = input.charAt(i);
            if ((open == '<' || open == '{') && i + 6 < len) {
                boolean isLang = (input.regionMatches(true, i + 1, "lang:", 0, 5));
                if (isLang) {
                    char close = open == '<' ? '>' : '}';
                    int keyStart = i + 6;
                    int keyEnd = input.indexOf(close, keyStart);
                    if (keyEnd > keyStart) {
                        String key = input.substring(keyStart, keyEnd).trim();
                        if (!key.isEmpty() && !key.contains("{") && !key.contains("<") && bundle.hasKey(locale, key)) {
                            sb.append(bundle.raw(locale, key));
                            i = keyEnd + 1;
                            continue;
                        }
                    }
                }
            }
            sb.append(open);
            i++;
        }
        return sb.toString();
    }
}
