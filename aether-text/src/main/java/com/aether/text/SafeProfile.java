package com.aether.text;

/**
 * Tiered MiniMessage tag-security profiles governing which Adventure tags are allowed when parsing
 * untrusted player input vs. trusted server configuration.
 */
public enum SafeProfile {
    /** Plain literal text only; zero MiniMessage tag interpretation. */
    PLAIN,
    /** Named &amp; hex colors + reset only. */
    COLOR_BASIC,
    /** Named &amp; hex colors + gradient / rainbow / transition + reset. */
    COLOR_GRADIENT,
    /** Safe user styling: colors, gradients, rainbow, bold/italic/underlined/strikethrough (no obfuscated, click, hover, selector, nbt, translatable, font). */
    SAFE_USER,
    /** Safe user styling plus hover and non-executable click actions (suggest_command / copy_to_clipboard only). */
    CHAT_INTERACTIVE,
    /** Interactive chat styling plus native inline sprite and player-head icons (no run_command / obfuscated / nbt). */
    CHAT_ICONS,
    /** Full trusted MiniMessage with Aether design-system semantic tags (config/admin only). */
    TRUSTED_CONFIG
}
