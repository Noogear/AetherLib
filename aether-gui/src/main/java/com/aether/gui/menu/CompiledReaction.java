package com.aether.gui.menu;

import com.aether.action.ReactionSpec;

import java.util.List;

sealed interface CompiledReaction {
    record Execute(MenuAction action) implements CompiledReaction {}
    record Branch(MenuCondition condition, int otherwise) implements CompiledReaction {}
    record Jump(int target) implements CompiledReaction {}
    record Draw(ReactionSpec.WeightedRandom random, List<CompiledReaction[]> entries) implements CompiledReaction {}
    record Targeted(String selector, MenuCondition filter, CompiledReaction[] actions) implements CompiledReaction {}
}
