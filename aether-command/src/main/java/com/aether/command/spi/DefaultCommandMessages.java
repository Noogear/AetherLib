package com.aether.command.spi;

import com.aether.text.AetherText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.Locale;
import java.util.Map;

/**
 * Built-in zero-config Chinese/English {@link CommandMessages} using {@code aether-text}'s
 * semantic theme tags and safe interactive button tags.
 */
public final class DefaultCommandMessages implements CommandMessages {

    public static final DefaultCommandMessages INSTANCE = new DefaultCommandMessages();

    private static final Map<String, String> ZH = Map.ofEntries(
            Map.entry(KEY_PLAYER_ONLY, "<err>该命令只能由在线玩家执行。</err>"),
            Map.entry(KEY_NO_PERMISSION, "<err>你没有执行此命令的权限。</err>"),
            Map.entry(KEY_COOLDOWN, "<warn>操作过于频繁，请在 <accent><remaining></accent> 后重试。</warn>"),
            Map.entry(KEY_CONFIRM_PROMPT, "<warn>高危操作确认：请在 <accent><seconds>秒</accent> 内再次执行或点击 <btn_run:'/<command>':'<ok>点击立即确认执行</ok>'><ok><bold>[确认执行]</bold></ok></btn_run>。</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_TITLE, "<warn>高危操作确认</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_BODY, "<warn>确定要执行 /<command> 吗？</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_YES, "<ok>确认执行</ok>"),
            Map.entry(KEY_CONFIRM_DIALOG_NO, "<muted>取消</muted>"),
            Map.entry(KEY_DISABLED, "<err>该子命令已被管理员禁用。</err>"),
            Map.entry(KEY_INVALID_ARG, "<err>参数 <accent><arg></accent> 无效：<muted><value></muted></err>"),
            Map.entry(KEY_RICHTEXT_RAW_TOO_LONG, "<err>输入包含过多格式标签（上限 <accent><limit></accent> 字符）。</err>"),
            Map.entry(KEY_RICHTEXT_TOO_SHORT, "<err>文本长度不能少于 <accent><limit></accent> 个可见字符。</err>"),
            Map.entry(KEY_RICHTEXT_TOO_LONG, "<err>文本长度不能超过 <accent><limit></accent> 个可见字符。</err>"),
            Map.entry(KEY_INTERNAL_ERROR, "<err>执行命令时发生内部错误：<muted><error></muted></err>"),
            Map.entry(KEY_HELP_HEADER, "<primary><bold>═══ /<root> 命令帮助</bold></primary> <muted>(<page>/<total_pages> · 共 <total> 条)</muted>"),
            Map.entry(KEY_HELP_ENTRY, " <btn_suggest:'/<root> <literal> ':'<muted>点击自动填充命令</muted>'><cmd>/<root> <usage></cmd></btn_suggest> <muted>- <desc></muted>"),
            Map.entry(KEY_HELP_EMPTY, "<muted>当前没有可用的子命令。</muted>"),
            Map.entry(KEY_HELP_PREV, "<btn_run:'/<root> <help_path> <prev_page><cat_suffix>':'<accent>上一页</accent>'><primary>[◀ 上一页]</primary></btn_run>"),
            Map.entry(KEY_HELP_NEXT, "<btn_run:'/<root> <help_path> <next_page><cat_suffix>':'<accent>下一页</accent>'><primary>[下一页 ▶]</primary></btn_run>")
    );

    private static final Map<String, String> EN = Map.ofEntries(
            Map.entry(KEY_PLAYER_ONLY, "<err>This command can only be used by an online player.</err>"),
            Map.entry(KEY_NO_PERMISSION, "<err>You do not have permission to use this command.</err>"),
            Map.entry(KEY_COOLDOWN, "<warn>Please wait <accent><remaining></accent> before using this command again.</warn>"),
            Map.entry(KEY_CONFIRM_PROMPT, "<warn>Confirmation required: run again within <accent><seconds>s</accent> or click <btn_run:'/<command>':'<ok>Click to confirm now</ok>'><ok><bold>[Confirm]</bold></ok></btn_run>.</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_TITLE, "<warn>Confirm Action</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_BODY, "<warn>Do you want to run /<command>?</warn>"),
            Map.entry(KEY_CONFIRM_DIALOG_YES, "<ok>Confirm</ok>"),
            Map.entry(KEY_CONFIRM_DIALOG_NO, "<muted>Cancel</muted>"),
            Map.entry(KEY_DISABLED, "<err>This subcommand has been disabled by the server administrator.</err>"),
            Map.entry(KEY_INVALID_ARG, "<err>Invalid value for <accent><arg></accent>: <muted><value></muted></err>"),
            Map.entry(KEY_RICHTEXT_RAW_TOO_LONG, "<err>Input exceeds maximum markup length (<accent><limit></accent> chars).</err>"),
            Map.entry(KEY_RICHTEXT_TOO_SHORT, "<err>Text must be at least <accent><limit></accent> visible characters.</err>"),
            Map.entry(KEY_RICHTEXT_TOO_LONG, "<err>Text cannot exceed <accent><limit></accent> visible characters.</err>"),
            Map.entry(KEY_INTERNAL_ERROR, "<err>An internal error occurred: <muted><error></muted></err>"),
            Map.entry(KEY_HELP_HEADER, "<primary><bold>═══ /<root> Help</bold></primary> <muted>(<page>/<total_pages> · <total> commands)</muted>"),
            Map.entry(KEY_HELP_ENTRY, " <btn_suggest:'/<root> <literal> ':'<muted>Click to fill command</muted>'><cmd>/<root> <usage></cmd></btn_suggest> <muted>- <desc></muted>"),
            Map.entry(KEY_HELP_EMPTY, "<muted>No available subcommands.</muted>"),
            Map.entry(KEY_HELP_PREV, "<btn_run:'/<root> <help_path> <prev_page><cat_suffix>':'<accent>Previous page</accent>'><primary>[◀ Prev]</primary></btn_run>"),
            Map.entry(KEY_HELP_NEXT, "<btn_run:'/<root> <help_path> <next_page><cat_suffix>':'<accent>Next page</accent>'><primary>[Next ▶]</primary></btn_run>")
    );

    @Override
    public Component render(Locale locale, String key, TagResolver resolver) {
        String template = lookup(locale, key);
        if (template == null) {
            return AetherText.render(locale, key, resolver);
        }
        return AetherText.render(locale, template, resolver);
    }

    @Override
    public boolean hasKey(Locale locale, String key) {
        return lookup(locale, key) != null;
    }

    @Override
    public Component renderIfPresent(Locale locale, String key, TagResolver resolver) {
        String template = lookup(locale, key);
        return template != null ? AetherText.render(locale, template, resolver) : null;
    }

    public static String lookup(Locale locale, String key) {
        boolean zh = locale != null && "zh".equalsIgnoreCase(locale.getLanguage());
        String val = (zh ? ZH : EN).get(key);
        return val != null ? val : EN.get(key);
    }
}
