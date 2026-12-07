package com.aether.prompt;

public final class AetherDialogs {
    private static final DialogAdapter NATIVE = new PaperDialogBackend();

    private AetherDialogs() {
    }

    public static DialogAdapter nativeDialogs() {
        return NATIVE;
    }
}
