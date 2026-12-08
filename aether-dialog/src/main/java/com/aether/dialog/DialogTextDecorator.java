package com.aether.dialog;

import net.kyori.adventure.text.Component;

@FunctionalInterface
public interface DialogTextDecorator {
    Component decorate(DialogActionContext context, Component content);
}
