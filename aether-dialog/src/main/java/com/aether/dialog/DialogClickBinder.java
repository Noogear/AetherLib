package com.aether.dialog;

import com.aether.action.ActionResult;

@FunctionalInterface
public interface DialogClickBinder {
    ActionResult click(DialogActionContext context, String argument);
}
