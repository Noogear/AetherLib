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
    }
}
