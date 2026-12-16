package com.aether.dialog;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ParamSpec;

final class DialogActionTypes {
    static final String NAMESPACE = "aether_dialog";

    private DialogActionTypes() {}

    static void registerAll(ActionRegistry registry) {
        registry.registerIdempotent(ActionType.state(ActionKeys.of(NAMESPACE, "set"),
                raw -> new VariableAction(new DialogTemplate(raw), false),
                ParamSpec.string("key", true),
                ParamSpec.string("value", true)));
        registry.registerIdempotent(ActionType.state(ActionKeys.of(NAMESPACE, "clear"),
                raw -> new VariableAction(new DialogTemplate(raw), true),
                ParamSpec.string("key", true)));
        registry.registerIdempotent(ActionType.feedback(ActionKeys.of(NAMESPACE, "error"),
                raw -> {
                    var template = new DialogTemplate(raw);
                    return ctx -> {
                        if (ctx instanceof DialogActionContext dialog) {
                            var messages = dialog.manager == null ? null : dialog.manager.registry().messages();
                            dialog.error(template.plain(dialog.player(), dialog.locale(), messages, dialog::value));
                        }
                        return ActionResult.CONTINUE;
                    };
                },
                ParamSpec.miniMessage("message", true)));
    }

    static final class InvalidVariableException extends IllegalArgumentException {
        InvalidVariableException(String message) {
            super(message);
        }
    }

    record VariableAction(DialogTemplate template, boolean clear) implements Action {
        Action prepare(DialogActionContext preview) {
            var messages = preview.manager == null ? null : preview.manager.registry().messages();
            String value = template.plain(preview.player(), preview.locale(), messages, preview::value);
            var pair = value.split("\\s+", 2);
            if (value.isBlank() || (!clear && pair.length != 2)) {
                throw new InvalidVariableException("Invalid variable action: " + value);
            }
            String key = clear ? value : pair[0];
            String next = clear ? null : pair[1];
            return context -> {
                if (context instanceof DialogActionContext dialog) {
                    dialog.set(key, next);
                }
                return ActionResult.CONTINUE;
            };
        }

        @Override
        public ActionResult execute(EvalContext context) {
            if (!(context instanceof DialogActionContext dialog)) {
                return ActionResult.CONTINUE;
            }
            try {
                return prepare(dialog).execute(context);
            } catch (InvalidVariableException invalid) {
                return ActionResult.fail("INVALID_VARIABLE", DialogMessages.KEY_ACTION_FAILED);
            }
        }
    }
}
