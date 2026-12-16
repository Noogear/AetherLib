package com.aether.action;

import com.aether.runtime.TypedKey;

public interface UiActionHost {
    TypedKey<UiActionHost> KEY = new TypedKey<>("aether.ui_action_host", UiActionHost.class);

    default ActionResult open(String target) {
        return ActionResult.CONTINUE;
    }

    default ActionResult back() {
        return ActionResult.CONTINUE;
    }

    default ActionResult close() {
        return ActionResult.CONTINUE;
    }

    default ActionResult page(String arg) {
        return ActionResult.CONTINUE;
    }

    default ActionResult refresh() {
        return ActionResult.CONTINUE;
    }

    default ActionResult call(String payload) {
        return ActionResult.CONTINUE;
    }
}
