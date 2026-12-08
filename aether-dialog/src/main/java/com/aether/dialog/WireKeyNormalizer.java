package com.aether.dialog;

public final class WireKeyNormalizer {
    private WireKeyNormalizer() {}

    public static String normalize(String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("Input key must not be null or empty");
        }
        char[] out = null;
        for (int i = 0, n = key.length(); i < n; i++) {
            char c = key.charAt(i);
            char mapped;
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                mapped = c;
            } else if (c >= 'A' && c <= 'Z') {
                mapped = (char) (c + ('a' - 'A'));
            } else if (c == '-') {
                mapped = '_';
            } else {
                throw new IllegalArgumentException("Input key must contain only ASCII letters, digits, '-' or '_': " + key);
            }
            if (mapped != c && out == null) {
                out = key.toCharArray();
            }
            if (out != null) out[i] = mapped;
        }
        return out == null ? key : new String(out);
    }
}
