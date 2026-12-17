package com.aether.dialog;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.dialog.ast.DialogSpec;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DialogCoreTest {
    @TempDir Path root;

    @Test void parsesUnquotedConfirmationKeysAndSeparatesStaticCallbacks() throws Exception {
        Files.writeString(root.resolve("static.yml"), """
                title: Static
                action:
                  label: Copy
                  actions: ['copy: example']
                """);
        Files.writeString(root.resolve("dynamic.yml"), """
                title: Confirmation
                yes:
                  label: 'Yes'
                  actions: ['call: example:save']
                no:
                  label: 'No'
                """);
        var registry = new DialogRegistry(null);
        var result = registry.reload(root);
        assertFalse(result.hasErrors(), result::formatAll);
        assertEquals(CompiledDialog.Tier.STATIC_DIALOG, registry.compiled("static").tier());
        var dynamic = registry.compiled("dynamic");
        assertEquals(CompiledDialog.Tier.TEMPLATE_DIALOG, dynamic.tier());
        assertEquals(DialogSpec.Type.CONFIRMATION, dynamic.spec().pages().get("main").type());
    }

    @Test void reloadIsAtomicAndSuccessfulReloadInvalidatesOldCompiledIdentity() throws Exception {
        Path file = root.resolve("form.yml");
        Files.writeString(file, "title: Good");
        var registry = new DialogRegistry(null);
        assertFalse(registry.reload(root).hasErrors());
        var previous = registry.compiled("form");
        Files.writeString(file, """
                title: Invalid
                inputs:
                  product-id: {label: first}
                  product_id: {label: duplicate}
                """);
        assertTrue(registry.reload(root).hasErrors());
        assertSame(previous, registry.compiled("form"));
        Files.writeString(file, "title: Changed");
        assertFalse(registry.reload(root).hasErrors());
        assertNotSame(previous, registry.compiled("form"));
    }

    @Test void invalidNativeActionAndDynamicBootstrapReturnDiagnostics() throws Exception {
        Files.writeString(root.resolve("quick.yml"), """
                title: 'Hello {player}'
                options: {quick-action: {mode: bootstrap}}
                action:
                  label: Done
                  actions: ['url: ftp://example.test']
                """);
        var registry = new DialogRegistry(null);
        assertTrue(registry.reload(root).formatAll().contains("HTTP or HTTPS"));
        Files.writeString(root.resolve("quick.yml"), """
                title: 'Hello {player}'
                options: {quick-action: {mode: bootstrap}}
                """);
        assertTrue(registry.reload(root).formatAll().contains("Bootstrap dialog must be static"));
    }

    @Test void validatesTextMoneyAndUnknownSelectionAgainstServerSnapshot() {
        var spec = parse("""
                title: Form
                inputs:
                  amount: {type: number-field, format: money, scale: 2, available: 1500}
                  select: {type: single-option, options: {buy: Buy, sell: Sell}}
                """);
        var inputs = spec.pages().get("main").inputs();
        var money = (DialogSpec.TextInput) inputs.getFirst();
        var limits = java.util.List.of(FormValidationPipeline.text(money, money.maxLength(), null, null, null, "1500", "2"),
                FormValidationPipeline.select(inputs.getLast().field(), java.util.Set.of("buy", "sell")));
        var valid = FormValidationPipeline.validate(limits, Map.of("amount", "half", "select", "sell"), Map.of(), Map.of());
        assertNull(valid.error());
        assertEquals(750L, valid.submission().require("amount", Long.class));
        assertEquals("half", valid.draft().get("amount"));
        var invalid = FormValidationPipeline.validate(limits, Map.of("amount", "1.001", "select", "forged"), Map.of(), Map.of());
        assertNotNull(invalid.error());
        assertTrue(invalid.submission().values().isEmpty());
        assertEquals("1.001", invalid.draft().get("amount"));
    }

    @Test void textValuesDoNotCreateMiniMessageOrPlaceholderTagsAndCommandsValidateBeforeExecution() {
        String value = "<red>%%player_name%%</red>";
        var rendered = new DialogTemplate("<green>{value}</green>").component(null, Locale.ROOT, null,
                _ -> value, TagResolver.empty());
        assertEquals(value, PlainTextComponentSerializer.plainText().serialize(rendered));
        assertEquals(value, new DialogTemplate("{value}").plain(null, _ -> value));
        assertThrows(IllegalArgumentException.class, () -> DialogTaintGuard.command("give {name}", _ -> "@a other"));
        assertThrows(IllegalArgumentException.class, () -> DialogTaintGuard.command("say {value|raw}", _ -> "first\nsecond"));
        assertEquals("say \"hello world\"", DialogTaintGuard.command("say {value|json}", _ -> "hello world"));
    }

    @Test void registryGuardRejectsReplaysWhileInFlightAndDuringCooldown() {
        var guard = new DialogClickRouter.ClickGuard();
        UUID id = UUID.randomUUID();
        var release = guard.acquire(id, 0);
        assertNotNull(release);
        assertNull(guard.acquire(id, 500_000_000));
        release.run();
        assertNull(guard.acquire(id, 249_999_999));
        assertNotNull(guard.acquire(id, 250_000_000));
    }

    @Test void inlineClickPreservesActionNamespaceAndRawArgumentTemplate() {
        var seen = new java.util.ArrayList<java.util.List<String>>();
        var resolver = TagResolver.resolver("dialog_click", (arguments, _) -> {
            var values = new java.util.ArrayList<String>();
            while (arguments.hasNext()) values.add(arguments.pop().value());
            seen.add(java.util.List.copyOf(values));
            return net.kyori.adventure.text.minimessage.tag.Tag.inserting(net.kyori.adventure.text.Component.empty());
        });
        new DialogTemplate("<dialog_click:social:choose {row.uuid}|{row.label}>")
                .component(null, Locale.ROOT, null, _ -> null, resolver);
        assertFalse(seen.isEmpty());
        assertTrue(seen.stream().allMatch(java.util.List.of("social:choose", "{row.uuid}", "{row.label}")::equals), seen::toString);
    }

    @Test void dialogOwnershipRejectsAReplacedWindowWithoutClosingItsSuccessor() {
        UUID id = UUID.randomUUID();
        Object old = new Object();
        Object next = new Object();
        PresentedDialogs.show(id, old);
        PresentedDialogs.show(id, next);
        assertFalse(PresentedDialogs.owns(id, old));
        assertFalse(PresentedDialogs.release(id, old));
        assertTrue(PresentedDialogs.release(id, next));
    }

    @Test void langExpansionPreservesVariablesAndPlainModeAndSupportsVanillaKeys() {
        var bundle = com.aether.config.paper.MessageBundle.inMemory(Map.of(
                "shop.price", "<gold>Price: {price}</gold>",
                "shop.wrap", "<lang:shop.price> ({currency})"
        ), Locale.US, null);
        var tpl = new DialogTemplate("<lang:shop.wrap>");
        var comp = tpl.component(null, Locale.US, bundle, key -> switch (key) {
            case "price" -> "42";
            case "currency" -> "gold";
            default -> null;
        }, TagResolver.empty());
        assertEquals("Price: 42 (gold)", PlainTextComponentSerializer.plainText().serialize(comp));
        assertEquals("<gold>Price: 42</gold> (gold)", tpl.plain(null, Locale.US, bundle, key -> switch (key) {
            case "price" -> "42";
            case "currency" -> "gold";
            default -> null;
        }));
        var vanilla = new DialogTemplate("<lang:gui.done>").component(null, Locale.US, bundle, _ -> null, TagResolver.empty());
        assertInstanceOf(net.kyori.adventure.text.TranslatableComponent.class, vanilla);
        assertEquals("gui.done", ((net.kyori.adventure.text.TranslatableComponent) vanilla).key());
    }

    @Test void variablesExpandAfterLiteralLessThanAndInsideTagAttributes() {
        var afterLess = new DialogTemplate("Price < 100: {price}").component(null, Locale.ROOT, null,
                k -> "price".equals(k) ? "42" : null, TagResolver.empty());
        assertEquals("Price < 100: 42", PlainTextComponentSerializer.plainText().serialize(afterLess));

        var withHover = new DialogTemplate("<hover:show_text:'Desc: {desc}'>Item</hover>")
                .component(null, Locale.ROOT, null, k -> "desc".equals(k) ? "Magic" : null, TagResolver.empty());
        assertEquals("Item", PlainTextComponentSerializer.plainText().serialize(withHover));
        assertNotNull(withHover.hoverEvent());
        assertEquals("Desc: Magic", PlainTextComponentSerializer.plainText().serialize(
                (net.kyori.adventure.text.Component) withHover.hoverEvent().value()));
    }

    @Test void wrappingInlineClickAndParserAliasesAndValidationEngineWork() throws Exception {
        String prepared = InlineClickTagResolver.prepare("<dialog_click:social:pick {row.id}><gold>{row.name}</gold></dialog_click>");
        assertEquals("<dialog_click:'social:pick':'{row.id}'><gold>{row.name}</gold></dialog_click>", prepared);
        assertEquals(java.util.List.of("social:pick"), InlineClickTagResolver.extractActionIds(
                "<dialog_click:social:pick {row.id}><gold>{row.name}</gold></dialog_click>"));

        var parsed = parse("""
                title: Links
                type: server-links
                body:
                  info: {type: plain-message, content: Hello}
                """);
        assertEquals(DialogSpec.Type.SERVER_LINKS, parsed.pages().get("main").type());
        assertEquals(1, parsed.pages().get("main").body().size());

        Files.writeString(root.resolve("broken_open.yml"), """
                title: Broken
                action:
                  label: Go
                  actions: ['open: dialog:does_not_exist']
                """);
        var reg = new DialogRegistry(null);
        var diag = reg.reload(root);
        assertTrue(diag.hasErrors());
        assertTrue(diag.formatAll().contains("Unknown open dialog target does_not_exist"));

        Files.deleteIfExists(root.resolve("broken_open.yml"));
        Files.writeString(root.resolve("dyn_native.yml"), """
                title: Dynamic Native
                action:
                  label: Open
                  actions: ['url: https://example.test/{player}']
                """);
        Files.writeString(root.resolve("bad_cmd_tpl.yml"), """
                title: Bad Macro
                action:
                  label: Run
                  actions: ['command-template: say $(bad-key!)']
                """);
        var diag2 = reg.reload(root);
        assertTrue(diag2.hasErrors());
        assertTrue(diag2.formatAll().contains("command-template"));
        Files.deleteIfExists(root.resolve("bad_cmd_tpl.yml"));
        assertFalse(reg.reload(root).hasErrors());
        assertEquals(CompiledDialog.Tier.TEMPLATE_DIALOG, reg.compiled("dyn_native").tier());
        assertFalse(com.aether.dialog.element.DialogElementTypes.defaults().allSchemas().isEmpty());
        assertEquals("my_dialog/sub_page", BootstrapDialogRegistrar.sanitizeKeyPath("My Dialog/Sub_Page"));
    }

    @Test void multiOptionPreservesDraftOnFailureAndActionContextFormatsInputs() throws Exception {
        var spec = parse("""
                title: Multi
                inputs:
                  tags:
                    type: multi-option
                    label: Tags
                    min-selected: 2
                    separator: ' | '
                    options: {a: Alpha, b: Beta, c: Gamma}
                  flag:
                    type: boolean
                    label: Flag
                    on-true: ENABLED
                    on-false: DISABLED
                """);
        var multi = (DialogSpec.MultiOption) spec.pages().get("main").inputs().getFirst();
        var wires = java.util.List.of(
                new FormValidationPipeline.Wire("tags__0", FormValidationPipeline.Kind.BOOLEAN),
                new FormValidationPipeline.Wire("tags__1", FormValidationPipeline.Kind.BOOLEAN),
                new FormValidationPipeline.Wire("tags__2", FormValidationPipeline.Kind.BOOLEAN));
        var limit = FormValidationPipeline.multi(multi.field(), wires, java.util.List.of("a", "b", "c"), 2, 3);
        var failed = FormValidationPipeline.validate(java.util.List.of(limit),
                Map.of("tags__0", true, "tags__1", false, "tags__2", false), Map.of(), Map.of());
        assertNotNull(failed.error());
        assertEquals(java.util.List.of("a"), failed.draft().get("tags"));

        Files.writeString(root.resolve("ctx.yml"), """
                title: Multi
                inputs:
                  tags:
                    type: multi-option
                    label: Tags
                    separator: ' | '
                    options: {a: Alpha, b: Beta}
                  flag:
                    type: boolean
                    label: Flag
                    on-true: ENABLED
                    on-false: DISABLED
                """);
        var reg = new DialogRegistry(null);
        assertFalse(reg.reload(root).hasErrors());
        var submission = new DialogSubmission(Map.of("tags", java.util.List.of("a", "b"), "flag", true));
        var ctx = new DialogActionContext(null, null, reg.compiled("ctx"), null, submission, Map.of());
        assertEquals("a | b", ctx.variable("input.tags"));
        assertEquals("2", ctx.variable("input.tags.count"));
        assertEquals("ENABLED", ctx.variable("input.flag.text"));
        assertEquals("a | b", ctx.variables().get("input.tags"));
    }

    @Test void attributeInterpolationBlocksMiniMessageAndPapiInjection() {
        String malicious = "<red><click:run_command:/op>x</click></red> 'q' \\ %evil_papi%";
        var prev = com.aether.text.AetherText.externalPlaceholderBackend();
        try {
            com.aether.text.AetherText.setExternalPlaceholderBackend((target, identifier, params) -> {
                if ("evil".equals(identifier) && "papi".equals(params)) return "PWNED";
                if ("static".equals(identifier) && "ok".equals(params)) return "OK";
                return null;
            });
            var rendered = new DialogTemplate("<hover:show_text:'%static_ok%: {desc}'>Item</hover>")
                    .component(null, Locale.ROOT, null, k -> "desc".equals(k) ? malicious : null, TagResolver.empty());
            var hover = (net.kyori.adventure.text.Component) rendered.hoverEvent().value();
            String plain = PlainTextComponentSerializer.plainText().serialize(hover);
            assertEquals("OK: " + malicious, plain);
            assertNull(hover.clickEvent());
            assertTrue(hover.children().stream().allMatch(c -> c.clickEvent() == null && c.color() == null));
        } finally {
            com.aether.text.AetherText.setExternalPlaceholderBackend(prev);
        }
    }

    @Test void rejectsScientificNotationExponentDosAndCrossPageDuplicatesAndBareTypos() throws Exception {
        var spec = parse("""
                title: Num
                inputs:
                  count: {type: number-field, format: integer}
                  ratio: {type: number-field, format: decimal}
                """);
        var count = (DialogSpec.TextInput) spec.pages().get("main").inputs().get(0);
        var ratio = (DialogSpec.TextInput) spec.pages().get("main").inputs().get(1);
        var limits = java.util.List.of(
                FormValidationPipeline.text(count, 24, null, null, null, null, "2"),
                FormValidationPipeline.text(ratio, 24, null, null, null, null, "2"));
        var res = FormValidationPipeline.validate(limits, Map.of("count", "1e9999999", "ratio", "1E9999999"), Map.of(), Map.of());
        assertNotNull(res.error());
        assertTrue(res.submission().values().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> parse("""
                title: MultiPage
                pages:
                  p1:
                    inputs: {name: {label: A}}
                  p2:
                    inputs: {name: {label: B}}
                """));
        assertThrows(IllegalArgumentException.class, () -> WireKeyNormalizer.normalize(null));

        Files.writeString(root.resolve("typo.yml"), """
                title: Typo
                action:
                  label: Run
                  actions: ['clsoe']
                """);
        var reg = new DialogRegistry(null);
        assertTrue(reg.reload(root).hasErrors());
        Files.deleteIfExists(root.resolve("typo.yml"));

        Files.writeString(root.resolve("canvas_disabled.yml"), """
                title: Chat
                body:
                  board: {type: canvas, width: 100, height: 100}
                """);
        var load = new DialogDirectoryLoader(new DialogParser(reg.actionEngine().actions())).load(root);
        new DialogValidatorEngine(reg, load, root, true).validate();
        assertFalse(load.diagnostics().hasErrors(), load.diagnostics()::formatAll);
    }

    @Test void messagesProvideBilingualDefaultsAndSanitizeErrorTags() {
        var zh = DialogMessages.resolveMessage(null, null, Locale.SIMPLIFIED_CHINESE, DialogMessages.KEY_ACTION_FAILED, _ -> null);
        var en = DialogMessages.resolveMessage(null, null, Locale.US, DialogMessages.KEY_ACTION_FAILED, _ -> null);
        assertFalse(PlainTextComponentSerializer.plainText().serialize(zh).contains("aether.dialog."));
        assertFalse(PlainTextComponentSerializer.plainText().serialize(en).contains("aether.dialog."));
        var safe = DialogMessages.resolveMessage(null, null, Locale.US, "<red>Bad <click:run_command:/op>click</click></red>", _ -> null);
        assertNull(safe.clickEvent());
        assertTrue(safe.children().stream().allMatch(c -> c.clickEvent() == null));
        assertTrue(com.aether.text.MiniMessageLinter.lint("<red><lang:ui-menus.confirm.yes></red>").isEmpty());
    }

    @Test void checksAllLoadedLocalesForStaticTierAndRecordProbeTypes() throws Exception {
        Path langDir = root.resolve("lang");
        Files.createDirectories(langDir);
        Files.writeString(langDir.resolve("en_US.yml"), "greet: 'Hello'\n");
        Files.writeString(langDir.resolve("zh_CN.yml"), "greet: '你好 {player}'\n");
        var cm = com.aether.config.core.ConfigManager.builder().format(YamlFormat.create()).build();
        var bundle = com.aether.config.paper.MessageBundle.builder(cm, langDir).defaultLocale(Locale.US).load();
        assertFalse(new DialogTemplate("<lang:greet>").playerIndependent(bundle));

        Path dialogsDir = root.resolve("dialogs");
        Files.createDirectories(dialogsDir);
        Files.writeString(dialogsDir.resolve("typed.yml"), """
                title: Typed
                inputs:
                  qty: {type: number-field, format: integer}
                """);
        record Form(String qty) {}
        var reg = new DialogRegistry(null);
        reg.registerRecordValidator("typed", sub -> new Form(sub.require("qty", String.class)),
                new DialogSubmission(Map.of("qty", "not_a_long")), _ -> null);
        assertTrue(reg.reload(dialogsDir).formatAll().contains("incompatible type"));
    }

    @Test void itemBodyAcceptsUnifiedFlatAndShorthandSpecsAndSchemaExportsToMap() throws Exception {
        var spec = parse("""
                title: Items
                body:
                  flat:
                    type: item
                    material: PAPER
                    item-model: aether:quest/scroll
                    tooltip-style: aether:parchment
                    name: '<gold>Quest Scroll'
                    lore:
                      - '<gray>Line 1'
                    description: 'Scroll desc'
                  shorthand:
                    type: item
                    display: 'model:aether:icon/star'
                """);
        var bodies = spec.pages().get("main").body();
        assertEquals(2, bodies.size());
        var flat = (DialogSpec.ItemBody) bodies.get(0);
        assertEquals("PAPER", flat.display().material());
        assertEquals("aether:quest/scroll", flat.display().itemModel());
        assertEquals("aether:parchment", flat.display().tooltipStyle());
        assertEquals("<gold>Quest Scroll", flat.display().name());
        assertEquals(java.util.List.of("<gray>Line 1"), flat.display().lore());
        assertNotNull(flat.description());

        var shorthand = (DialogSpec.ItemBody) bodies.get(1);
        assertEquals("aether:icon/star", shorthand.display().itemModel());

        var schemaMap = com.aether.dialog.element.DialogElementTypes.defaults().toSchemaMap();
        assertTrue(schemaMap.containsKey("body.item"));
        var propKeys = schemaMap.get("body.item").stream().map(m -> String.valueOf(m.get("key"))).toList();
        assertTrue(propKeys.contains("item-model"));
        assertTrue(propKeys.contains("tooltip-style"));

        Files.writeString(root.resolve("sample.yml"), "title: Sample\n");
        var reg = new DialogRegistry(null);
        reg.registerActionHandle("demo:act", _ -> com.aether.action.ActionResult.CONTINUE);
        reg.registerDataSourceHandle("demo:src", _ -> java.util.List.of());
        reg.registerOptionSourceHandle("demo:opt", _ -> java.util.List.of());
        assertFalse(reg.reload(root).hasErrors());
        assertTrue(reg.dialogIds().contains("sample"));
        assertTrue(reg.actionHandlerIds().contains("demo:act"));
        assertTrue(reg.dataSourceIds().contains("demo:src"));
        assertTrue(reg.optionSourceIds().contains("demo:opt"));
    }

    private static DialogSpec parse(String source) {
        var diagnostics = new ConfigDiagnostics();
        var raw = YamlFormat.create().parse("test.yml", new StringReader(source), diagnostics);
        var section = ConfigSection.ofNode("test.yml", "", raw, diagnostics, CodecRegistry.defaults());
        var spec = new DialogParser(new DialogActionEngine().actions()).parse("test", section);
        assertFalse(diagnostics.hasErrors(), diagnostics::formatAll);
        return spec;
    }
}
