package com.aether.config.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AetherMessageServiceTest {

    @Test
    void normalizesBraceAndLangPlaceholders() {
        assertEquals("<player> earned <amount>", AetherMessageService.normalizePlaceholders("{Player} earned {AMOUNT}"));
        assertEquals("<lang:<item_key>>", AetherMessageService.normalizePlaceholders("<lang:{ITEM_KEY}>"));
    }

    @Test
    void rendersPrefixedAndParameterizedMessages() {
        AetherMessageService<Void> svc = new AetherMessageService<>(
                Map.of("sold", "<green>Sold {count} items for <gold><money></gold>!"),
                "<gray>[Aether] "
        );
        Component rendered = svc.render(
                "sold",
                AetherMessageService.placeholder("count", 64),
                AetherMessageService.placeholder("money", "1.5K")
        );
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("[Aether] Sold 64 items for 1.5K!", plain);

        Component raw = svc.renderRaw(
                "sold",
                AetherMessageService.placeholder("count", 10),
                AetherMessageService.placeholder("money", "50")
        );
        assertEquals("Sold 10 items for 50!", PlainTextComponentSerializer.plainText().serialize(raw));
    }
}
