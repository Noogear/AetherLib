package com.aether.dialog;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;

@FunctionalInterface
public interface GlyphBridge {
    record Glyph(String value, Key font, int advance) {
        public Glyph {
            if (value.isEmpty() || advance < 1) throw new IllegalArgumentException("Invalid dialog glyph");
        }
        public Component component() { return Component.text(value).font(font); }
    }

    Glyph find(String id, int y);
}
