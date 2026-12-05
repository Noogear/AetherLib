package com.aether.command.argument;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SuggestTest {

    @Test
    void matchesPartialVariantsAndRanksLiteralPrefixesFirst() {
        var candidates = List.of("zombie:baby", "z:battle", "skeleton:adult");
        var matches = Suggest.matchStrings(candidates, new SuggestionsBuilder("z:b", 0)).join();
        assertEquals(List.of("z:battle", "zombie:baby"),
                matches.getList().stream().map(Suggestion::getText).toList());
        assertEquals(300, Suggest.score("z:", "zombie:baby"));
        assertEquals(300, Suggest.score("r2_t", "r2d2_test"));
        assertEquals(200, Suggest.score("zb", "zombie:baby"));
        assertEquals(100, Suggest.score("ombi", "zombie:baby"));
        assertEquals(0, Suggest.score("z_b", "zombie:baby"));
    }
}
