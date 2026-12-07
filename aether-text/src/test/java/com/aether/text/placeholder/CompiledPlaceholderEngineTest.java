package com.aether.text.placeholder;

import com.aether.text.AetherText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CompiledPlaceholderEngineTest {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void compiledTemplateSupportsStandardOwnerViewerRelationalAndNestedTokens() {
        UUID ownerId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        Player owner = mockPlayer(ownerId, "OwnerBob");
        Player viewer = mockPlayer(viewerId, "ViewerAlice");

        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override
            public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
                String who = target != null ? target.getName() : "none";
                if ("player".equals(identifier) && "name".equals(params)) {
                    return who;
                }
                if ("vault".equals(identifier) && "balance".equals(params)) {
                    return who.equals("OwnerBob") ? "500" : "999";
                }
                if ("math".equals(identifier)) {
                    return "calc(" + params + ")";
                }
                return null;
            }

            @Override
            public @Nullable String resolveRelational(@Nullable Player v, @Nullable Player t, String identifier, String params) {
                if ("aethersky".equals(identifier) && "relation".equals(params)) {
                    return (v != null ? v.getName() : "?") + "->" + (t != null ? t.getName() : "?");
                }
                return null;
            }
        };

        CompiledPlaceholderTemplate ownerOnly = CompiledPlaceholderTemplate.compile("Owner=%vault_balance% %owner:player_name%");
        assertFalse(ownerOnly.isStatic());
        assertFalse(ownerOnly.requiresViewer());
        assertEquals("Owner=500 OwnerBob", ownerOnly.evaluatePlain(backend, owner, viewer));

        CompiledPlaceholderTemplate withViewerAndRel = CompiledPlaceholderTemplate.compile(
                "Rel=%rel_aethersky_relation% Viewer=%viewer:vault_balance% Nested=%math_{vault_balance}+1% {local_var}"
        );
        assertTrue(withViewerAndRel.requiresViewer());
        assertEquals(
                "Rel=ViewerAlice->OwnerBob Viewer=999 Nested=calc(500+1) {local_var}",
                withViewerAndRel.evaluatePlain(backend, owner, viewer)
        );

        CompiledPlaceholderTemplate staticTpl = CompiledPlaceholderTemplate.compile("Plain text with {owner} and 50% off");
        assertTrue(staticTpl.isStatic());
        assertFalse(staticTpl.requiresViewer());
    }

    @Test
    void handlePinningAndEvalScopeEliminateRepeatedLookups() {
        AtomicLong gen = new AtomicLong(1L);
        AtomicInteger handleLookups = new AtomicInteger();
        AtomicInteger evalCalls = new AtomicInteger();
        Player viewer = mockPlayer(UUID.randomUUID(), "Alice");

        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override
            public long generation() {
                return gen.get();
            }

            @Override
            public @Nullable Object lookupHandle(String identifier) {
                handleLookups.incrementAndGet();
                return "vault".equals(identifier) ? "HANDLE_VAULT" : null;
            }

            @Override
            public @Nullable String resolveWithHandle(Object handle, @Nullable OfflinePlayer target, String params) {
                evalCalls.incrementAndGet();
                return "1234";
            }

            @Override
            public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
                fail("Should have used pinned handle");
                return null;
            }
        };

        CompiledPlaceholderTemplate tpl = CompiledPlaceholderTemplate.compile("%vault_bal% / %vault_bal% / %unknown_x%");
        PlaceholderEvalScope.run(() -> {
            PlaceholderEvalScope.run(() -> {
                assertEquals("1234 / 1234 / %unknown_x%", tpl.evaluatePlain(backend, viewer, viewer));
                assertEquals("1234 / 1234 / %unknown_x%", tpl.evaluatePlain(backend, viewer, viewer));
            });
        });
        // 3 compiled tokens -> each pins its handle once; %vault_bal% evaluated only ONCE across entire scope!
        assertEquals(3, handleLookups.get());
        assertEquals(1, evalCalls.get());

        // Subsequent evaluation outside scope reuses pinned handles (0 new lookups)
        assertEquals("1234 / 1234 / %unknown_x%", tpl.evaluatePlain(backend, viewer, viewer));
        assertEquals(3, handleLookups.get());
        assertEquals(3, evalCalls.get());

        // Bumping generation invalidates pinned handles cleanly
        gen.incrementAndGet();
        assertEquals("1234 / 1234 / %unknown_x%", tpl.evaluatePlain(backend, viewer, viewer));
        assertEquals(6, handleLookups.get());
    }

    @Test
    void preventsMiniMessageInjectionConvertsLegacyColorsAndSupportsNativePapiTags() {
        Player player = mockPlayer(UUID.randomUUID(), "Steve");
        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override
            public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
                if ("evil".equals(identifier)) {
                    return "<click:run_command:/op Steve><red>HACKED</red></click>";
                }
                if ("rank".equals(identifier)) {
                    return "&a[VIP] &#ff00aaStar";
                }
                if ("rich".equals(identifier)) {
                    return "<gold>Trusted</gold>";
                }
                if ("checkitem".equals(identifier) && "mat:STONE".equals(params)) {
                    return "YES";
                }
                return null;
            }
        };

        // Injection prevention: untrusted <click> tag is preserved literally as text, NOT executed as MiniMessage
        CompiledPlaceholderTemplate evilTpl = CompiledPlaceholderTemplate.compile("<gray>Name: %evil_nick%");
        Component evilComp = evilTpl.renderComponent(backend, player, player, MM);
        assertEquals("Name: <click:run_command:/op Steve><red>HACKED</red></click>", PLAIN.serialize(evilComp));

        // Legacy color conversion: &a and &#ff00aa render as clean Adventure components without raw codes
        CompiledPlaceholderTemplate rankTpl = CompiledPlaceholderTemplate.compile("<gray>Rank: %rank_prefix%");
        Component rankComp = rankTpl.renderComponent(backend, player, player, MM);
        assertEquals("Rank: [VIP] Star", PLAIN.serialize(rankComp));

        // Native MiniMessage tags including colons in params & hover attribute nesting & opt-in parsed mode
        CompiledPlaceholderTemplate nativeTpl = CompiledPlaceholderTemplate.compile(
                "<hover:show_text:'<papi:checkitem_mat:STONE>'>Item=<papi:checkitem_mat:STONE> Rich=<papi_parsed:rich_tag></hover>"
        );
        assertTrue(nativeTpl.hasNativePapiTags());
        assertFalse(nativeTpl.isStatic());
        Component nativeComp = nativeTpl.renderComponent(backend, player, player, MM);
        assertEquals("Item=YES Rich=Trusted", PLAIN.serialize(nativeComp));
    }

    @Test
    void nativeSnapshotsRenderNestedHoverAndSafeParsedTagsWithoutCallingBackendAgain() {
        AtomicInteger calls = new AtomicInteger();
        ExternalPlaceholderBackend backend = (target, id, params) -> {
            calls.incrementAndGet();
            return id.equals("checkitem") ? params : "<gold>Trusted</gold><click:run_command:test> text</click>";
        };
        var template = CompiledPlaceholderTemplate.compile(
                "<hover:show_text:'<papi:\"checkitem_mat:STONE\">'>Item=<papi:\"checkitem_mat:STONE\"> "
                        + "<papi_parsed:rich_tag></hover>");
        assertEquals(2, template.tokenCount());
        String[] values = template.evaluateTokenValues(backend, null, null);
        assertEquals(2, calls.get());
        Component rendered = template.renderComponentFromValues(values, backend, null, null, MM);
        assertEquals(2, calls.get());
        assertTrue(PLAIN.serialize(rendered).startsWith("Item=mat:STONE Trusted"));
        Component item = rendered.children().stream().filter(child -> child.hoverEvent() != null).findFirst().orElse(rendered);
        assertNotNull(item.hoverEvent());
        assertEquals("mat:STONE", PLAIN.serialize((Component) item.hoverEvent().value()));
        assertFalse(rendered.children().stream().anyMatch(child -> child.clickEvent() != null));
    }

    @Test
    void compiledMessageKeepsStaticFastPathAliveWhenExternalBackendEnabled() {
        AtomicInteger backendCalls = new AtomicInteger();
        ExternalPlaceholderBackend backend = (target, id, params) -> {
            backendCalls.incrementAndGet();
            return "42";
        };
        Player player = mockPlayer(UUID.randomUUID(), "Alex");

        com.aether.text.CompiledMessage staticMsg = com.aether.text.CompiledMessage.compile("<green>Hello static world!", Locale.US);
        com.aether.text.CompiledMessage dynMsg = com.aether.text.CompiledMessage.compile("<gold>Balance: %vault_bal%", Locale.US);
        Component prefix = com.aether.text.AetherText.render("<gray>[Aether] ");

        Component first = staticMsg.render(Locale.US);
        Component second = staticMsg.render(Locale.US);
        assertSame(first, second, "Static message without % tokens MUST hit precompiled staticBody!");
        assertEquals(0, backendCalls.get());

        Component dyn = dynMsg.renderWithPrefix(Locale.US, prefix, backend, player, player);
        assertEquals("[Aether] Balance: 42", PLAIN.serialize(dyn));
        assertEquals(1, backendCalls.get());
    }

    private static Player mockPlayer(UUID uuid, String name) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getName" -> name;
                    case "getPlayer" -> proxy;
                    case "isOnline" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> uuid.hashCode();
                    default -> null;
                }
        );
    }
}
