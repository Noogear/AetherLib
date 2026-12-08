package com.aether.config.paper;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MessageBundleTest {

    @Test
    void normalizesBracePlaceholdersAndRendersInMemoryBundle() {
        assertEquals("<player> earned <amount>", MessageBundle.normalizePlaceholders("{Player} earned {AMOUNT}"));
        assertEquals("<lang:<item_key>>", MessageBundle.normalizePlaceholders("<lang:{ITEM_KEY}>"));

        MessageBundle bundle = MessageBundle.inMemory(
                Map.of("sold", "Sold {count} items for {money}"),
                "<gray>[Aether] "
        );
        String out = PlainTextComponentSerializer.plainText().serialize(
                bundle.message("sold",
                        MessageBundle.unparsed("count", "64"),
                        MessageBundle.unparsed("money", "1.5K"))
        );
        assertEquals("[Aether] Sold 64 items for 1.5K", out);

        // send(Audience, Locale, ...) must match send(CommandSender, ...) with prefix & brace normalization
        var received = new java.util.ArrayList<String>();
        net.kyori.adventure.audience.Audience sink = new net.kyori.adventure.audience.Audience() {
            @Override
            public void sendMessage(net.kyori.adventure.text.Component message) {
                received.add(PlainTextComponentSerializer.plainText().serialize(message));
            }
        };
        bundle.send(sink, java.util.Locale.US, "sold",
                MessageBundle.unparsed("count", "12"),
                MessageBundle.unparsed("money", "99"));
        assertEquals(java.util.List.of("[Aether] Sold 12 items for 99"), received);

        MessageBundle noPrefixBundle = MessageBundle.inMemory(
                Map.of("header", "<noprefix>=== Header {title} ==="),
                "<gray>[Aether] "
        );
        assertEquals("=== Header Info ===", PlainTextComponentSerializer.plainText().serialize(
                noPrefixBundle.message("header", MessageBundle.unparsed("title", "Info"))
        ));

        MessageBundle customMissing = MessageBundle.inMemory(Map.of(), "");
        customMissing.setMissingKeyFormat("<red>缺少键: {key}");
        String missingText = PlainTextComponentSerializer.plainText().serialize(customMissing.message("no.such.key"));
        assertEquals("缺少键: no.such.key", missingText);
    }

    @Test
    void setDefaultLocaleClearsCachedLocaleFallbackCandidates(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Files.writeString(dir.resolve("en_US.yml"), "hello: Hello\n");
        java.nio.file.Files.writeString(dir.resolve("zh_CN.yml"), "hello: 你好\n");
        var manager = com.aether.config.core.ConfigManager.builder()
                .format(com.aether.config.yaml.YamlFormat.create())
                .build();
        MessageBundle bundle = MessageBundle.builder(manager, dir)
                .defaultLocale(java.util.Locale.US)
                .load();

        assertEquals("Hello", bundle.rawOrNull(java.util.Locale.FRENCH, "hello"));
        bundle.setDefaultLocale(java.util.Locale.SIMPLIFIED_CHINESE);
        assertEquals("你好", bundle.rawOrNull(java.util.Locale.FRENCH, "hello"));
    }
}
