package com.aether.gui.menu;

sealed interface CompiledReaction {
    record Execute(MenuAction action) implements CompiledReaction {}
    record Branch(MenuCondition condition, int otherwise) implements CompiledReaction {}
    record Jump(int target) implements CompiledReaction {}
}
