package com.aether.dialog;

import com.aether.config.paper.MessageBundle;
import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;

final class DialogMessages {
    static final String KEY_INVALID_VALUE = "aether.dialog.invalid_value";
    static final String KEY_FIELDS_CHANGED = "aether.dialog.fields_changed";
    static final String KEY_ACTION_FAILED = "aether.dialog.action_failed";
    static final String KEY_UNKNOWN_ACTION = "aether.dialog.unknown_action";
    static final String KEY_UNKNOWN_DIALOG = "aether.dialog.unknown_dialog";
    static final String KEY_UNKNOWN_SCREEN = "aether.dialog.unknown_screen";
    static final String KEY_UNKNOWN_PAGE = "aether.dialog.unknown_page";
    static final String KEY_EMPTY_OPTIONS = "aether.dialog.empty_options";
    static final String KEY_INVALID_COMMAND = "aether.dialog.invalid_command";
    static final String KEY_RELOADED = "aether.dialog.reloaded";

    static final String DEFAULT_INVALID_VALUE = "<lang:" + KEY_INVALID_VALUE + ">";

    private static final Map<String, String> ZH = Map.of(
            KEY_INVALID_VALUE, "输入内容无效，请检查后重试。",
            KEY_FIELDS_CHANGED, "可用表单字段已变化，请重新检查表单。",
            KEY_ACTION_FAILED, "操作执行失败，请稍后重试。",
            KEY_UNKNOWN_ACTION, "未找到对应的交互动作。",
            KEY_UNKNOWN_DIALOG, "目标对话框不存在。",
            KEY_UNKNOWN_SCREEN, "目标界面不存在。",
            KEY_UNKNOWN_PAGE, "目标页面不存在。",
            KEY_EMPTY_OPTIONS, "当前没有可选项。",
            KEY_INVALID_COMMAND, "命令参数包含非法字符或格式无效。",
            KEY_RELOADED, "界面配置已重载，请重新打开。"
    );

    private static final Map<String, String> EN = Map.of(
            KEY_INVALID_VALUE, "Invalid input. Please check and try again.",
            KEY_FIELDS_CHANGED, "Available form fields changed. Please review the form.",
            KEY_ACTION_FAILED, "Action failed. Please try again.",
            KEY_UNKNOWN_ACTION, "Unknown dialog action.",
            KEY_UNKNOWN_DIALOG, "Target dialog does not exist.",
            KEY_UNKNOWN_SCREEN, "Target screen does not exist.",
            KEY_UNKNOWN_PAGE, "Target page does not exist.",
            KEY_EMPTY_OPTIONS, "No options available.",
            KEY_INVALID_COMMAND, "Command arguments are invalid or contain unsafe characters.",
            KEY_RELOADED, "Dialog definitions were reloaded. Please reopen it."
    );

    static String builtin(Locale locale, String key) {
        boolean zh = locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
        String val = (zh ? ZH : EN).get(key);
        return val != null ? val : EN.get(key);
    }

    static Component resolve(MessageBundle messages, Player player, Locale locale,
                             String key, String fallbackTranslationKey, String fallbackText,
                             Map<String, ?> vars) {
        Function<String, ?> lookup = vars == null || vars.isEmpty() ? _ -> null : vars::get;
        if (messages != null && messages.rawOrNull(locale, key) != null) {
            return DialogTemplate.cached("<lang:" + key + ">")
                    .component(player, locale, messages, lookup, TagResolver.empty());
        }
        String defaultText = builtin(locale, key);
        if (defaultText != null) {
            return DialogTemplate.cached(defaultText)
                    .component(player, locale, messages, lookup, TagResolver.empty());
        }
        if (fallbackTranslationKey != null && !fallbackTranslationKey.isEmpty()) {
            return Component.translatable(fallbackTranslationKey);
        }
        return Component.text(fallbackText == null ? "" : fallbackText);
    }

    static Component resolveError(MessageBundle messages, Player player, Locale locale,
                                  DialogTemplate template, Function<String, ?> variables) {
        if (template == null || template.raw().isEmpty()) {
            return resolve(messages, player, locale, KEY_INVALID_VALUE, null, "", Map.of());
        }
        if (DEFAULT_INVALID_VALUE.equals(template.raw())
                && (messages == null || messages.rawOrNull(locale, KEY_INVALID_VALUE) == null)) {
            return Component.text(builtin(locale, KEY_INVALID_VALUE));
        }
        return template.component(player, locale, messages, variables, TagResolver.empty());
    }

    static Component resolveMessage(MessageBundle messages, Player player, Locale locale,
                                    String raw, Function<String, ?> variables) {
        if (raw == null || raw.isBlank()) {
            return resolve(messages, player, locale, KEY_ACTION_FAILED, null, "", Map.of());
        }
        if (messages != null && messages.rawOrNull(locale, raw) != null) {
            return DialogTemplate.cached("<lang:" + raw + ">")
                    .component(player, locale, messages, variables, TagResolver.empty());
        }
        String defaultText = builtin(locale, raw);
        if (defaultText != null) {
            return DialogTemplate.cached(defaultText)
                    .component(player, locale, messages, variables, TagResolver.empty());
        }
        if (raw.startsWith("<lang:") && raw.endsWith(">") && raw.indexOf('>') == raw.length() - 1) {
            String key = raw.substring(6, raw.length() - 1);
            if (messages != null && messages.rawOrNull(locale, key) != null) {
                return DialogTemplate.cached(raw)
                        .component(player, locale, messages, variables, TagResolver.empty());
            }
            String built = builtin(locale, key);
            return built != null ? Component.text(built) : Component.translatable(key);
        }
        if (raw.contains("<") && raw.contains(">")) {
            // Untrusted/dynamic error strings only allow safe formatting tags (no click/hover/show_item injection).
            String expanded = messages == null ? raw : DialogTemplate.expandLang(raw, locale, messages, 0);
            var safe = SafeMiniMessage.forProfile(SafeProfile.SAFE_USER);
            if (expanded.indexOf('{') < 0) return safe.deserialize(expanded);
            var tags = TagResolver.builder();
            StringBuilder out = new StringBuilder(expanded.length());
            int index = 0;
            int pos = 0;
            while (pos < expanded.length()) {
                int open = expanded.indexOf('{', pos);
                if (open < 0) { out.append(expanded, pos, expanded.length()); break; }
                int close = expanded.indexOf('}', open + 1);
                if (close < 0) { out.append(expanded, pos, expanded.length()); break; }
                String key = expanded.substring(open + 1, close);
                Object val = variables.apply(key);
                out.append(expanded, pos, open);
                if (val == null) {
                    out.append(expanded, open, close + 1);
                } else {
                    String tag = "aether_err_" + (index++);
                    out.append('<').append(tag).append('>');
                    tags.resolver(val instanceof Component c ? Placeholder.component(tag, c)
                            : Placeholder.unparsed(tag, val.toString()));
                }
                pos = close + 1;
            }
            return safe.deserialize(out.toString(), tags.build());
        }
        return Component.text(raw);
    }

    private DialogMessages() {}
}
