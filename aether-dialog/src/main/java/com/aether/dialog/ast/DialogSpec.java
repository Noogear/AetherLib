package com.aether.dialog.ast;

import com.aether.action.ConditionExpr;
import com.aether.action.ReactionSpec;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.DialogTemplate;
import com.aether.item.GuiItemSpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public record DialogSpec(String id, DialogTemplate title, DialogTemplate externalTitle, Gate gate,
                         Options options, Map<String, Page> pages, Map<String, List<ReactionSpec>> events,
                         Map<String, Object> extra) {
    public enum Type { NOTICE, CONFIRMATION, MULTI_ACTION, DIALOG_LIST, SERVER_LINKS }
    public enum After { SEAMLESS, CLOSE, NONE, WAIT_FOR_RESPONSE }
    public enum Redraw { FORCE, SKIP_WHEN_HAS_TEXT_INPUT }
    public enum QuickAction { DISABLED, BOOTSTRAP, LAUNCHER }
    public enum NumberFormat { INTEGER, DECIMAL, MONEY }
    public enum ReferenceType { DIALOG, REGISTRY, TAG }

    public record Options(boolean escape, boolean pause, After after, int columns, int buttonWidth,
                          Duration lifetime, long minClickDelay, boolean backOnClose, boolean atomic,
                          String defaultPage, String fallbackDialog, String fallbackMenu, Redraw redraw,
                          DialogTemplate errorFormat, QuickAction quickAction, String quickActionTag,
                          DialogTemplate launcherLabel) {
        public Options(boolean escape, boolean pause, After after, int columns, int buttonWidth,
                       Duration lifetime, long minClickDelay, boolean backOnClose, boolean atomic,
                       String defaultPage, String fallbackDialog, String fallbackMenu, Redraw redraw,
                       DialogTemplate errorFormat, QuickAction quickAction, String quickActionTag) {
            this(escape, pause, after, columns, buttonWidth, lifetime, minClickDelay, backOnClose, atomic,
                    defaultPage, fallbackDialog, fallbackMenu, redraw, errorFormat, quickAction, quickActionTag, null);
        }
    }

    public record Gate(String permission, String expression, ConditionExpr condition) {}

    public record Page(Type type, List<Body> body, List<Input> inputs, List<Button> buttons,
                       Button yes, Button no, Button exit, Button action, List<Reference> dialogs) {}

    public record Reference(ReferenceType type, String id) {}
    public record Source(String id, int perPage) {}
    public record Variant<T>(Gate gate, T node) {}

    public sealed interface Body permits TextBody, ItemBody, Include, ExtensionBody {
        Gate gate();
    }

    public record TextBody(Gate gate, DialogTemplate content, int width, Source source,
                           DialogTemplate template, DialogTemplate emptyText, String join,
                           List<Variant<TextBody>> variants) implements Body {}

    public record ItemBody(Gate gate, DialogTemplate itemRef, String slot, GuiItemSpec display,
                           String emptyFallback, DialogTemplate description, boolean decorations,
                           boolean tooltip, int width, int height) implements Body {}

    public record Include(Gate gate, String id, Map<String, DialogTemplate> params) implements Body {}
    public record ExtensionBody(Gate gate, String type, ConfigSection config) implements Body {}

    public sealed interface Input permits TextInput, Toggle, Slider, Select, MultiOption {
        Field field();
    }

    public record Field(String key, Gate gate, DialogTemplate label, int width, boolean labelVisible,
                        DialogTemplate error) {}

    public record TextInput(Field field, DialogTemplate initial, int maxLength, DialogTemplate lengthOverride,
                            Integer lines, Integer height,
                            boolean trim, boolean required, int minLength, Pattern pattern,
                            NumberFormat format, DialogTemplate scale, String scaleInput, int decimals, DialogTemplate min,
                            DialogTemplate max, DialogTemplate available, DialogTemplate expected,
                            boolean ignoreCase) implements Input {}

    public record Toggle(Field field, DialogTemplate initial, String onTrue, String onFalse) implements Input {}
    public record Slider(Field field, DialogTemplate min, DialogTemplate max, DialogTemplate step,
                         DialogTemplate initial, String labelFormat) implements Input {}
    public record Option(String id, DialogTemplate label, boolean initial) {}
    public record Select(Field field, List<Option> options, Source source, DialogTemplate initial,
                         boolean errorOnEmpty) implements Input {}
    public record MultiOption(Field field, List<Option> options, Source source, int min, int max,
                              String separator) implements Input {}

    public record Button(String id, Gate gate, DialogTemplate label, DialogTemplate tooltip, int width,
                         boolean validate, boolean cancel, Source source, List<ReactionSpec> actions,
                         List<Variant<Button>> variants) {}
}
