package com.aether.dialog.canvas;

import com.aether.dialog.GlyphBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * Default {@link GlyphBridge} supporting generated shift-font atlases, the built-in 8x8 alpha=1
 * clickable hit-block, and optional reflection-backed CraftEngine lookup.
 */
public final class CanvasGlyphBridge implements GlyphBridge {
    public record AtlasEntry(String prefix, String glyph, int advance) {}

    private static final Key DEFAULT_FONT = Key.key("minecraft:default");
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private final String namespace;
    private final Map<String, AtlasEntry> local = new ConcurrentHashMap<>();
    private final GlyphBridge external;

    public CanvasGlyphBridge(String namespace, GlyphBridge external) {
        this.namespace = namespace == null || namespace.isBlank() ? "aether_dialog" : namespace;
        this.external = external;
    }

    public CanvasGlyphBridge(String namespace) {
        this(namespace, detectExternal());
    }

    public CanvasGlyphBridge register(String id, String fontPrefix, String glyph, int advance) {
        local.put(id, new AtlasEntry(fontPrefix, glyph, advance));
        return this;
    }

    public CanvasGlyphBridge registerNineSlice(String id, String fontPrefix, Map<String, String> tileChars) {
        tileChars.forEach((part, ch) -> register(id + "/" + part, fontPrefix + "_", ch, 8));
        return this;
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
        return external == null ? null : external.find(id, clampedY);
    }

    public static GlyphBridge detectExternal() {
        if (Bukkit.getServer() == null) return null;
        var pm = Bukkit.getPluginManager();
        Plugin plugin = pm.getPlugin("CraftEngine");
        if (plugin != null && pm.isPluginEnabled(plugin)) {
            return new CraftEngineGlyphBridge(plugin.getClass().getClassLoader());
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

    private static final class CraftEngineGlyphBridge implements GlyphBridge {
        private static final int MAX_HITS = 4096;
        private static final int MAX_MISSES = 512;
        private static final long MISS_TTL_NANOS = TimeUnit.SECONDS.toNanos(10);

        private final ClassLoader loader;
        private final Map<String, Glyph> hits = new ConcurrentHashMap<>();
        private final Map<String, Long> misses = new ConcurrentHashMap<>();

        CraftEngineGlyphBridge(ClassLoader loader) {
            this.loader = loader;
        }

        @Override
        public Glyph find(String id, int y) {
            Glyph hit = hits.get(id);
            if (hit != null) return hit;
            long now = System.nanoTime();
            Long missUntil = misses.get(id);
            if (missUntil != null && now < missUntil) return null;
            Glyph resolved = resolve(id, y);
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

        private Glyph resolve(String id, int y) {
            try {
                return resolveCraftEngine(id, y);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private Glyph resolveCraftEngine(String id, int y) throws Throwable {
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
        }
    }
}
