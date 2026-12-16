package com.aether.dialog.canvas;

import com.aether.dialog.GlyphBridge;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.zip.ZipFile;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

public final class CanvasGlyphBridge implements GlyphBridge {
    public record AtlasEntry(String prefix, String glyph, int advance) {}

    private static final Key DEFAULT_FONT = Key.key("minecraft:default");
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final List<Supplier<GlyphBridge>> EXTERNAL_PROVIDERS = new CopyOnWriteArrayList<>();

    private final String namespace;
    private final Map<String, AtlasEntry> local = new ConcurrentHashMap<>();
    private final Map<String, Glyph> packFonts = new ConcurrentHashMap<>();
    private final GlyphBridge external;

    public CanvasGlyphBridge(String namespace, GlyphBridge external) {
        this.namespace = namespace == null || namespace.isBlank() ? "aether_dialog" : namespace;
        this.external = external;
    }

    public CanvasGlyphBridge(String namespace) {
        this(namespace, detectExternal());
    }

    public static AutoCloseable registerExternalProvider(Supplier<GlyphBridge> provider) {
        Objects.requireNonNull(provider, "provider");
        EXTERNAL_PROVIDERS.add(provider);
        return () -> EXTERNAL_PROVIDERS.remove(provider);
    }

    public CanvasGlyphBridge register(String id, String fontPrefix, String glyph, int advance) {
        local.put(id, new AtlasEntry(fontPrefix, glyph, advance));
        return this;
    }

    public CanvasGlyphBridge registerFixed(String id, Key font, String glyph, int advance) {
        packFonts.put(id, new Glyph(glyph, font, Math.max(1, advance)));
        return this;
    }

    public CanvasGlyphBridge registerNineSlice(String id, String fontPrefix, Map<String, String> tileChars) {
        tileChars.forEach((part, ch) -> register(id + "/" + part, fontPrefix + "_", ch, 8));
        return this;
    }

    public int loadResourcePackFonts(Path packPath) throws IOException {
        if (packPath == null || !Files.exists(packPath)) return 0;
        int loaded = 0;
        if (Files.isRegularFile(packPath) && packPath.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            try (ZipFile zip = new ZipFile(packPath.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (entry.isDirectory()) continue;
                    String norm = entry.getName().replace('\\', '/');
                    Key fontKey = extractFontKey(norm);
                    if (fontKey == null) continue;
                    try (var reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
                        loaded += parseFontJson(fontKey, JsonParser.parseReader(reader));
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return loaded;
        }
        try (var stream = Files.walk(packPath, 10)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                String norm = packPath.relativize(file).toString().replace('\\', '/');
                Key fontKey = extractFontKey(norm);
                if (fontKey == null) continue;
                try {
                    String content = Files.readString(file, StandardCharsets.UTF_8);
                    loaded += parseFontJson(fontKey, JsonParser.parseString(content));
                } catch (RuntimeException ignored) {
                }
            }
        }
        return loaded;
    }

    private static Key extractFontKey(String normPath) {
        String lower = normPath.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf("assets/");
        if (idx < 0 || !lower.endsWith(".json")) return null;
        String sub = lower.substring(idx + 7);
        int slash = sub.indexOf('/');
        if (slash <= 0) return null;
        String ns = sub.substring(0, slash);
        String rest = sub.substring(slash + 1);
        if (!rest.startsWith("font/")) return null;
        String fontName = rest.substring(5, rest.length() - 5);
        if (fontName.isBlank()) return null;
        try {
            return Key.key(ns, fontName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private int parseFontJson(Key fontKey, JsonElement root) {
        if (root == null || !root.isJsonObject()) return 0;
        var providers = root.getAsJsonObject().getAsJsonArray("providers");
        if (providers == null) return 0;
        int count = 0;
        for (JsonElement elem : providers) {
            if (!elem.isJsonObject()) continue;
            JsonObject prov = elem.getAsJsonObject();
            String type = prov.has("type") ? prov.get("type").getAsString() : "";
            if (!"bitmap".equalsIgnoreCase(type) || !prov.has("file") || !prov.has("chars")) continue;
            String file = prov.get("file").getAsString().trim();
            int height = prov.has("height") && prov.get("height").isJsonPrimitive() ? prov.get("height").getAsInt() : 8;
            int advance = Math.max(1, height);
            var charsArr = prov.getAsJsonArray("chars");
            if (charsArr == null || charsArr.isEmpty()) continue;
            String baseName = file.replaceFirst("^.*:", "").replaceFirst("\\.png$", "").replaceFirst("^(font|gui|ui)/", "");
            int rows = charsArr.size();
            for (int r = 0; r < rows; r++) {
                String row = charsArr.get(r).getAsString();
                int[] cps = row.codePoints().toArray();
                for (int c = 0; c < cps.length; c++) {
                    int cp = cps[c];
                    if (cp == 0 || cp == ' ') continue;
                    String ch = new String(Character.toChars(cp));
                    String suffix = (rows > 1 || cps.length > 1) ? ("_" + r + "_" + c) : "";
                    String id = baseName.isEmpty()
                            ? fontKey.asString() + "/u" + String.format("%04X", cp)
                            : fontKey.namespace() + ":" + baseName + suffix;
                    Glyph glyph = new Glyph(ch, fontKey, advance);
                    packFonts.putIfAbsent(id, glyph);
                    if (!baseName.isEmpty()) {
                        packFonts.putIfAbsent(baseName + suffix, glyph);
                    }
                    count++;
                }
            }
        }
        return count;
    }

    public Set<String> registeredGlyphIds() {
        var ids = new LinkedHashSet<String>(local.keySet());
        ids.addAll(packFonts.keySet());
        return Collections.unmodifiableSet(ids);
    }

    @Override
    public Glyph find(String id, int y) {
        if (id == null || id.isBlank()) return null;
        int clampedY = Math.max(0, y);
        if ("hit".equals(id) || "aether:hit".equals(id)) {
            return new Glyph("\uE000", Key.key(namespace, "hit" + clampedY), 8);
        }
        AtlasEntry entry = local.get(id);
        if (entry != null) {
            return new Glyph(entry.glyph(), Key.key(namespace, entry.prefix() + clampedY), entry.advance());
        }
        Glyph packGlyph = packFonts.get(id);
        if (packGlyph != null) return packGlyph;
        return external == null ? null : external.find(id, clampedY);
    }

    public static GlyphBridge detectExternal() {
        for (var provider : EXTERNAL_PROVIDERS) {
            try {
                GlyphBridge bridge = provider.get();
                if (bridge != null) return bridge;
            } catch (RuntimeException ignored) {
            }
        }
        if (Bukkit.getServer() == null) return null;
        var pm = Bukkit.getPluginManager();
        Plugin plugin = pm.getPlugin("CraftEngine");
        if (plugin != null && pm.isPluginEnabled(plugin)) {
            return new ReflectivePackGlyphBridge(plugin.getClass().getClassLoader());
        }
        return null;
    }

    static Glyph parseMiniMessageGlyph(String markup, int width) {
        if (markup == null || markup.isEmpty()) return null;
        Component parsed = markup.indexOf('<') >= 0 ? MINI.deserialize(markup) : Component.text(markup);
        StringBuilder chars = new StringBuilder();
        Key[] font = {null};
        collectGlyphText(parsed, null, chars, font);
        if (chars.isEmpty()) return null;
        return new Glyph(chars.toString(), font[0] != null ? font[0] : DEFAULT_FONT, Math.max(1, width));
    }

    private static void collectGlyphText(Component comp, Key inheritedFont, StringBuilder out, Key[] firstFont) {
        Key effective = comp.style().font() != null ? comp.style().font() : inheritedFont;
        if (comp instanceof TextComponent tc && !tc.content().isEmpty()) {
            out.append(tc.content());
            if (firstFont[0] == null && effective != null) firstFont[0] = effective;
        }
        for (Component child : comp.children()) {
            collectGlyphText(child, effective, out, firstFont);
        }
    }

    private static Key toKey(Object raw) {
        if (raw == null) return DEFAULT_FONT;
        if (raw instanceof Key k) return k;
        String str = raw.toString();
        if (str.isBlank()) return DEFAULT_FONT;
        try {
            return Key.key(str);
        } catch (IllegalArgumentException ignored) {
            return DEFAULT_FONT;
        }
    }

    private static final ClassValue<ConcurrentHashMap<String, MethodHandle>> OPTIONAL_GETTERS = new ClassValue<>() {
        @Override
        protected ConcurrentHashMap<String, MethodHandle> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };
    private static final MethodHandle NO_METHOD = MethodHandles.constant(Object.class, null);

    private static Object invokeOptional(Object target, String... names) {
        Class<?> cls = target.getClass();
        var cache = OPTIONAL_GETTERS.get(cls);
        for (String name : names) {
            MethodHandle handle = cache.computeIfAbsent(name, key -> {
                try {
                    var method = cls.getMethod(key);
                    return MethodHandles.publicLookup().unreflect(method);
                } catch (ReflectiveOperationException ignored) {
                    return NO_METHOD;
                }
            });
            if (handle == NO_METHOD) continue;
            try {
                return handle.invoke(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final class ReflectivePackGlyphBridge implements GlyphBridge {
        private static final int MAX_HITS = 4096;
        private static final int MAX_MISSES = 512;
        private static final long MISS_TTL_NANOS = TimeUnit.SECONDS.toNanos(10);

        private final ClassLoader loader;
        private final Map<String, Glyph> hits = new ConcurrentHashMap<>();
        private final Map<String, Long> misses = new ConcurrentHashMap<>();

        ReflectivePackGlyphBridge(ClassLoader loader) {
            this.loader = loader;
        }

        @Override
        public Glyph find(String id, int y) {
            Glyph hit = hits.get(id);
            if (hit != null) return hit;
            long now = System.nanoTime();
            Long missUntil = misses.get(id);
            if (missUntil != null && now < missUntil) return null;
            Glyph resolved = resolve(id);
            if (resolved != null) {
                misses.remove(id);
                if (hits.size() >= MAX_HITS) hits.clear();
                hits.put(id, resolved);
                return resolved;
            }
            if (misses.size() >= MAX_MISSES) misses.clear();
            misses.put(id, now + MISS_TTL_NANOS);
            return null;
        }

        private Glyph resolve(String id) {
            try {
                Class<?> api = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineImages", false, loader);
                Class<?> keyCls = Class.forName("net.momirealms.craftengine.core.util.Key", false, loader);
                Object ceKey = keyCls.getMethod("of", String.class).invoke(null, id);
                Object image = api.getMethod("byId", keyCls).invoke(null, ceKey);
                if (image == null) return null;
                Object rawWidth = invokeOptional(image, "width", "getWidth", "advance", "height", "getHeight");
                int width = rawWidth instanceof Number n && n.intValue() > 0 ? n.intValue() : 8;
                try {
                    var cpHandle = MethodHandles.publicLookup().unreflect(image.getClass().getMethod("codepointAt", int.class, int.class));
                    Object cpObj = cpHandle.invoke(image, 0, 0);
                    Object fontObj = invokeOptional(image, "font", "getFont");
                    if (cpObj instanceof Number cp && fontObj != null) {
                        String ch = new String(Character.toChars(cp.intValue()));
                        return new Glyph(ch, toKey(fontObj), width);
                    }
                } catch (Throwable ignored) {
                }
                Object mmObj = MethodHandles.publicLookup()
                        .unreflect(image.getClass().getMethod("miniMessageAt", int.class, int.class))
                        .invoke(image, 0, 0);
                if (mmObj == null) return null;
                return parseMiniMessageGlyph(mmObj.toString(), width);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
