package com.aether.text;

import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class AetherTextTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void safeMiniMessageBlocksDangerousTagsAndSupportsBitmaskCache() {
        String malicious = "<gradient:#ff0000:#00ff00><click:run_command:'/op me'><obfuscated>Hero</obfuscated></click></gradient>";
        SanitizedText safe = SafeMiniMessage.sanitize(SafeProfile.SAFE_USER, malicious);

        // Dangerous tags are NOT parsed as executable click/obfuscated components
        assertNull(safe.component().clickEvent());
        assertFalse(safe.component().hasDecoration(TextDecoration.OBFUSCATED));
        assertTrue(safe.plain().contains("Hero"));

        // Raw length bomb guard
        var bomb = SafeMiniMessage.parseAndValidate(SafeProfile.SAFE_USER, "<red>".repeat(100) + "a", 1, 20, 64);
        assertFalse(bomb.isOk());
        assertEquals(SafeMiniMessage.ValidationError.RAW_TOO_LONG, bomb.error());

        // Visible length guard
        var tooLong = SafeMiniMessage.parseAndValidate(SafeProfile.SAFE_USER, "<green>1234567890", 1, 5, 128);
        assertFalse(tooLong.isOk());
        assertEquals(SafeMiniMessage.ValidationError.VISIBLE_TOO_LONG, tooLong.error());
    }

    @Test
    void designSystemTagsRenderButtonsThemesAndSafeIconsProfile() {
        Component zhBtn = AetherText.render(Locale.SIMPLIFIED_CHINESE,
                "<primary>状态:</primary> <ok>正常</ok> <btn_run:'/is home':'<accent>点击回家'>[回家]</btn_run>");
        String plainZh = PLAIN.serialize(zhBtn);
        assertTrue(plainZh.contains("状态:"));
        assertTrue(plainZh.contains("正常"));
        assertTrue(plainZh.contains("[回家]"));

        boolean hasRunClick = zhBtn.children().stream()
                .anyMatch(c -> ClickEvent.runCommand("/is home").equals(c.clickEvent()));
        assertTrue(hasRunClick);

        SanitizedText iconSafe = SafeMiniMessage.sanitize(SafeProfile.CHAT_ICONS,
                "<sprite:items:item/diamond> <head:Steve> <click:run_command:'/op me'><obfuscated>Hi</obfuscated></click>");
        assertNull(iconSafe.component().clickEvent());
        assertFalse(iconSafe.component().hasDecoration(TextDecoration.OBFUSCATED));
        assertTrue(iconSafe.component().children().stream().anyMatch(c -> c instanceof net.kyori.adventure.text.ObjectComponent));
    }

    @Test
    void compiledMessageCachesStaticBodyAndPrependsPrecompiledPrefix() {
        CompiledMessage msg = CompiledMessage.compile("<ok>Reloaded successfully!");
        Component prefix = AetherText.render("<primary>[Aether] </primary>");

        Component r1 = msg.renderWithPrefix(Locale.US, prefix, null, null, null);
        Component r2 = msg.renderWithPrefix(Locale.US, prefix, null, null, null);
        assertEquals("[Aether] Reloaded successfully!", PLAIN.serialize(r1));
        assertEquals(r1, r2);

        CompiledMessage noPref = CompiledMessage.compile("<noprefix><err>Raw line {count}");
        assertTrue(noPref.suppressPrefix());
        Component r3 = noPref.renderWithPrefix(Locale.US, prefix, null, null, null, TagArgs.of("count", 42));
        assertEquals("Raw line 42", PLAIN.serialize(r3));
    }

    @Test
    void linterDetectsMalformedMiniMessageTags() {
        assertTrue(MiniMessageLinter.lint("<primary>Hello <accent>World</accent></primary>").isEmpty());
        // Idiomatic trailing color tag should NOT produce false-positive warnings
        assertTrue(MiniMessageLinter.lint("<green>Saved successfully!").isEmpty());
        // Genuine broken tags (mismatched close, unclosed click/quote, invalid gradient) ARE caught
        assertFalse(MiniMessageLinter.lint("<click:run_command:'/is home'>Unclosed click").isEmpty());
        assertFalse(MiniMessageLinter.lint("<click:run_command:'/is home>Broken quote").isEmpty());
        assertFalse(MiniMessageLinter.lint("<red><bold>Crossed</red></bold>").isEmpty());
    }

    @Test
    void papiParsedRespectsSafeUserProfile() {
        ExternalPlaceholderBackend backend = (target, id, params) -> "<click:run_command:'/stop'><green>SafeVal</green></click>";
        CompiledMessage tpl = CompiledMessage.compile("Value: <papi_parsed:test_val>");
        Component comp = tpl.renderWithPrefix(Locale.US, null, backend, null, null);
        assertNull(comp.clickEvent());
        assertTrue(PLAIN.serialize(comp).contains("SafeVal"));
    }

    @Test
    void standardSpriteFontHoverAndLangTagsWorkNatively() {
        String markup = "<sprite:items:item/diamond> <sprite:blocks:block/stone> "
                + "<sprite:items:\"custom:item/ruby\"> <font:custom:icons>\uE001</font> "
                + "<hover:show_item:'minecraft:diamond':1><aqua>[Diamond]</aqua></hover> "
                + "<lang:item.minecraft.diamond>";

        assertTrue(MiniMessageLinter.lint(markup).isEmpty(),
                () -> "Standard MiniMessage tags should lint cleanly: " + MiniMessageLinter.lint(markup));

        Component rendered = AetherText.render(markup);
        assertNotNull(rendered);
        assertTrue(PLAIN.serialize(rendered).contains("[Diamond]"));
        assertTrue(rendered.children().stream().anyMatch(c -> c instanceof net.kyori.adventure.text.ObjectComponent));
    }
}
