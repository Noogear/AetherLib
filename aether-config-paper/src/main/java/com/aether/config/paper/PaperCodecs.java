package com.aether.config.paper;

import com.aether.runtime.PaperMaterials;
import com.aether.common.format.NumberFormatConfig;
import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.view.ConfigValue;
import com.aether.text.AetherText;
import com.aether.text.CompiledMessage;
import com.aether.text.ParticleSpec;
import com.aether.text.RichMessageSpec;
import com.aether.text.SoundSpec;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.jetbrains.annotations.Nullable;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Biome;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BlockVector;
import org.bukkit.util.Vector;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Paper / Bukkit / Adventure {@link ConfigCodec} suite decoupled from {@code aether-config-core}.
 */
public final class PaperCodecs {

    public static final int DEFAULT_BACKGROUND_COLOR = 0x40000000;

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private PaperCodecs() {
    }

    public static final ConfigCodec<Material> MATERIAL = ConfigCodec.of(
            val -> {
                String name = val.asNonBlankString();
                if (name == null) {
                    throw new ConfigDecodeException("missing material name");
                }
                Material mat = PaperMaterials.find(name);
                if (mat == null) {
                    throw new ConfigDecodeException("unknown Bukkit material '" + name + "'");
                }
                return mat;
            },
            (mat, ctx) -> ConfigNode.ScalarNode.of(mat.name())
    );

    public static final ConfigCodec<Particle> PARTICLE = ConfigCodec.of(
            val -> {
                String name = val.asNonBlankString();
                if (name == null) {
                    throw new ConfigDecodeException("missing particle type");
                }
                Particle resolved = ParticleSpec.resolveParticle(name);
                if (resolved == null) {
                    throw new ConfigDecodeException("unknown Bukkit particle '" + name + "'");
                }
                return resolved;
            },
            (p, ctx) -> ConfigNode.ScalarNode.of(p.name())
    );

    public static final ConfigCodec<SoundSpec> SOUND_SPEC = ConfigCodec.of(
            PaperCodecs::decodeSoundSpec,
            (spec, ctx) -> encodeSoundSpec(spec)
    );

    public static final ConfigCodec<ParticleSpec> PARTICLE_SPEC = ConfigCodec.of(
            PaperCodecs::decodeParticleSpec,
            (spec, ctx) -> encodeParticleSpec(spec)
    );

    public static final ConfigCodec<RichMessageSpec> RICH_MESSAGE_SPEC = ConfigCodec.of(
            PaperCodecs::decodeRichMessageSpec,
            (spec, ctx) -> encodeRichMessageSpec(spec)
    );

    public static final ConfigCodec<NamespacedKey> NAMESPACED_KEY = ConfigCodec.of(
            val -> {
                String raw = val.asNonBlankString();
                if (raw == null) {
                    throw new ConfigDecodeException("missing namespaced key");
                }
                NamespacedKey key = NamespacedKey.fromString(raw.toLowerCase(Locale.ROOT));
                if (key == null) {
                    throw new ConfigDecodeException("invalid namespaced key '" + raw + "'");
                }
                return key;
            },
            (key, ctx) -> ConfigNode.ScalarNode.of(key.asString())
    );

    public static final ConfigCodec<Component> COMPONENT = ConfigCodec.of(
            val -> {
                String text = val.asString("");
                return text == null || text.isEmpty() ? Component.empty() : AetherText.render(text);
            },
            (comp, ctx) -> ConfigNode.ScalarNode.of(MINI_MESSAGE.serialize(comp))
    );

    public static final ConfigCodec<TextColor> TEXT_COLOR = ConfigCodec.of(
            val -> {
                String raw = val.asNonBlankString();
                if (raw == null) {
                    throw new ConfigDecodeException("missing text color");
                }
                TextColor hex = TextColor.fromHexString(raw.startsWith("#") ? raw : "#" + raw);
                if (hex != null) {
                    return hex;
                }
                var named = net.kyori.adventure.text.format.NamedTextColor.NAMES.value(raw.toLowerCase(Locale.ROOT));
                if (named != null) {
                    return named;
                }
                throw new ConfigDecodeException("invalid Adventure TextColor '" + raw + "'");
            },
            (color, ctx) -> ConfigNode.ScalarNode.of(color.asHexString())
    );

    public static final ConfigCodec<Color> BUKKIT_COLOR = ConfigCodec.of(
            PaperCodecs::decodeBukkitColor,
            (color, ctx) -> ConfigNode.ScalarNode.of(String.format("#%08X", color.asARGB()))
    );

    public static final ConfigCodec<Integer> ARGB_COLOR = ConfigCodec.of(
            PaperCodecs::decodeArgbColorValue,
            (argb, ctx) -> ConfigNode.ScalarNode.of(String.format("#%08X", argb))
    );

    /**
     * Typed ARGB wrapper registered by default in {@link #registerDefaults(CodecRegistry)} alongside
     * the explicit {@link #ARGB_COLOR} integer codec.
     */
    public record ArgbColor(int argb) {
        public String toHex() {
            return String.format("#%08X", argb);
        }
    }

    public static final ConfigCodec<ArgbColor> ARGB_COLOR_VALUE = ConfigCodec.of(
            val -> new ArgbColor(decodeArgbColorValue(val)),
            (c, ctx) -> ConfigNode.ScalarNode.of(String.format("#%08X", c != null ? c.argb() : DEFAULT_BACKGROUND_COLOR))
    );

    public static final ConfigCodec<NumberFormatConfig> NUMBER_FORMAT_CONFIG = ConfigCodec.of(
            PaperCodecs::decodeNumberFormatConfig,
            (cfg, ctx) -> encodeNumberFormatConfig(cfg)
    );

    /**
     * Parses a TextDisplay ARGB background color string ({@code #AARRGGBB}, {@code #RRGGBB},
     * {@code 0x...}, {@code r,g,b}, {@code a,r,g,b}, {@code transparent}/{@code none},
     * {@code default} = {@code 0x40000000}, or signed decimal integer).
     */
    public static int decodeArgbColor(@Nullable String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("transparent") || trimmed.equalsIgnoreCase("none")) {
            return 0;
        }
        if (trimmed.equalsIgnoreCase("default")) {
            return DEFAULT_BACKGROUND_COLOR;
        }
        if (trimmed.contains(",")) {
            String[] parts = trimmed.split(",");
            try {
                if (parts.length == 3) {
                    return Color.fromRGB(
                            Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim()),
                            Integer.parseInt(parts[2].trim())
                    ).asARGB();
                }
                if (parts.length == 4) {
                    return Color.fromARGB(
                            Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim()),
                            Integer.parseInt(parts[2].trim()),
                            Integer.parseInt(parts[3].trim())
                    ).asARGB();
                }
            } catch (IllegalArgumentException ignored) {
                return fallback;
            }
            return fallback;
        }
        if (!trimmed.startsWith("#") && !trimmed.startsWith("0x") && !trimmed.startsWith("0X")) {
            try {
                return Integer.parseInt(trimmed);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        String hex = trimmed.startsWith("#") ? trimmed.substring(1) : trimmed.substring(2);
        try {
            if (hex.length() == 6) {
                return (0xFF << 24) | Integer.parseUnsignedInt(hex, 16);
            }
            if (hex.length() == 8) {
                return Integer.parseUnsignedInt(hex, 16);
            }
        } catch (NumberFormatException ignored) {
        }
        return fallback;
    }

    /**
     * Reads an ARGB color field from {@code section} with structured diagnostic warning on invalid syntax.
     */
    public static int parseArgbColor(ConfigSection section, String key, int defaultValue) {
        if (!section.has(key)) {
            return defaultValue;
        }
        ConfigValue value = section.valueExact(key);
        String raw = value.asString(null);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return decodeArgbColorValue(value);
        } catch (ConfigDecodeException ex) {
            value.diagnostics().warn(
                    DiagnosticCategory.TYPE,
                    value.span(),
                    value.path(),
                    ex.getMessage() + "; using default."
            );
            return defaultValue;
        }
    }

    /**
     * Lenient enum codec normalizing {@code -} to {@code _} and logging a warning + falling back
     * on unknown values instead of aborting config load.
     */
    public static <E extends Enum<E>> ConfigCodec<E> lenientEnumCodec(Class<E> enumType, E fallback, String label) {
        return ConfigCodec.of(
                val -> {
                    String raw = val.asNonBlankString();
                    if (raw == null) {
                        return fallback;
                    }
                    try {
                        return Enum.valueOf(enumType, raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
                    } catch (IllegalArgumentException ex) {
                        val.diagnostics().warn(
                                DiagnosticCategory.TYPE,
                                val.span(),
                                val.path(),
                                "Unknown " + label + " '" + raw + "'; falling back to " + fallback.name() + "."
                        );
                        return fallback;
                    }
                },
                (e, ctx) -> ConfigNode.ScalarNode.of(e.name())
        );
    }

    public static final ConfigCodec<CompiledMessage> COMPILED_MESSAGE = ConfigCodec.of(
            val -> {
                if (val.isNull()) {
                    return CompiledMessage.EMPTY;
                }
                String text = val.asString("");
                return CompiledMessage.compile(text != null ? text : "");
            },
            (tpl, ctx) -> ConfigNode.ScalarNode.of(tpl.raw())
    );

    public static final ConfigCodec<Key> ADVENTURE_KEY = ConfigCodec.of(
            val -> {
                String raw = val.asNonBlankString();
                if (raw == null) {
                    throw new ConfigDecodeException("missing Adventure Key");
                }
                try {
                    return Key.key(raw.trim().toLowerCase(Locale.ROOT));
                } catch (RuntimeException ex) {
                    throw new ConfigDecodeException("invalid Adventure Key '" + raw + "'", ex);
                }
            },
            (key, ctx) -> ConfigNode.ScalarNode.of(key.asString())
    );

    public static final ConfigCodec<Vector> VECTOR = ConfigCodec.of(
            PaperCodecs::decodeVector,
            (v, ctx) -> ConfigNode.ScalarNode.of(v.getX() + "," + v.getY() + "," + v.getZ())
    );

    public static final ConfigCodec<BlockVector> BLOCK_VECTOR = ConfigCodec.of(
            val -> {
                Vector v = decodeVector(val);
                return new BlockVector(v.getBlockX(), v.getBlockY(), v.getBlockZ());
            },
            (v, ctx) -> ConfigNode.ScalarNode.of(v.getBlockX() + "," + v.getBlockY() + "," + v.getBlockZ())
    );

    public static final ConfigCodec<Sound> SOUND = registryCodec(RegistryKey.SOUND_EVENT, "sound");

    public static final ConfigCodec<PotionEffectType> POTION_EFFECT_TYPE = registryCodec(RegistryKey.MOB_EFFECT, "potion effect");

    public static final ConfigCodec<Attribute> ATTRIBUTE = registryCodec(RegistryKey.ATTRIBUTE, "attribute");

    public static final ConfigCodec<Biome> BIOME = registryCodec(RegistryKey.BIOME, "biome");

    public static final ConfigCodec<Enchantment> ENCHANTMENT = registryCodec(RegistryKey.ENCHANTMENT, "enchantment");

    public static final ConfigCodec<EntityType> ENTITY_TYPE = ConfigCodec.of(
            val -> {
                String raw = val.asNonBlankString();
                if (raw == null) {
                    throw new ConfigDecodeException("missing entity type");
                }
                if (Bukkit.getServer() != null) {
                    NamespacedKey exact = NamespacedKey.fromString(raw.toLowerCase(Locale.ROOT));
                    Registry<EntityType> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE);
                    EntityType matched = (exact != null && registry != null) ? registry.get(exact) : null;
                    if (matched != null) {
                        return matched;
                    }
                }
                String normalized = raw.trim().replace(':', '_').replace('-', '_').toUpperCase(Locale.ROOT);
                if (normalized.startsWith("MINECRAFT_")) {
                    normalized = normalized.substring("MINECRAFT_".length());
                }
                try {
                    return EntityType.valueOf(normalized);
                } catch (IllegalArgumentException ex) {
                    throw new ConfigDecodeException("unknown Bukkit entity type '" + raw + "'");
                }
            },
            (et, ctx) -> ConfigNode.ScalarNode.of(et.key().asString())
    );

    public static <T extends Keyed> ConfigCodec<T> registryCodec(RegistryKey<T> registryKey, String label) {
        return registryCodec(() -> RegistryAccess.registryAccess().getRegistry(registryKey), label);
    }

    public static <T extends Keyed> ConfigCodec<T> registryCodec(
            Supplier<Registry<T>> registrySupplier,
            String label
    ) {
        return ConfigCodec.of(
                val -> {
                    String raw = val.asNonBlankString();
                    if (raw == null) {
                        throw new ConfigDecodeException("missing " + label);
                    }
                    if (Bukkit.getServer() == null) {
                        throw new ConfigDecodeException("Bukkit server not running; cannot resolve " + label + " '" + raw + "'");
                    }
                    Registry<T> registry = registrySupplier.get();
                    NamespacedKey exact = NamespacedKey.fromString(raw.toLowerCase(Locale.ROOT));
                    T matched = exact != null ? registry.get(exact) : null;
                    if (matched == null) {
                        throw new ConfigDecodeException("unknown Bukkit " + label + " '" + raw + "'");
                    }
                    return matched;
                },
                (value, ctx) -> ConfigNode.ScalarNode.of(registrySupplier.get().getKeyOrThrow(value).asString())
        );
    }

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        return registry
                .register(Material.class, MATERIAL)
                .register(Particle.class, PARTICLE)
                .register(SoundSpec.class, SOUND_SPEC)
                .register(ParticleSpec.class, PARTICLE_SPEC)
                .register(RichMessageSpec.class, RICH_MESSAGE_SPEC)
                .register(NumberFormatConfig.class, NUMBER_FORMAT_CONFIG)
                .register(ArgbColor.class, ARGB_COLOR_VALUE)
                .register(NamespacedKey.class, NAMESPACED_KEY)
                .register(Key.class, ADVENTURE_KEY)
                .register(Component.class, COMPONENT)
                .register(CompiledMessage.class, COMPILED_MESSAGE)
                .register(TextColor.class, TEXT_COLOR)
                .register(Color.class, BUKKIT_COLOR)
                .register(Vector.class, VECTOR)
                .register(BlockVector.class, BLOCK_VECTOR)
                .register(Sound.class, SOUND)
                .register(PotionEffectType.class, POTION_EFFECT_TYPE)
                .register(Attribute.class, ATTRIBUTE)
                .register(Biome.class, BIOME)
                .register(Enchantment.class, ENCHANTMENT)
                .register(EntityType.class, ENTITY_TYPE);
    }

    private static SoundSpec decodeSoundSpec(ConfigValue val) {
        if (val.isNull()) {
            return SoundSpec.NONE;
        }
        if (val.node() instanceof ConfigNode.MapNode) {
            ConfigSection sec = val.asSection();
            if (!sec.getBoolean("enabled", true)) {
                return SoundSpec.NONE;
            }
            String key = sec.getString("key", sec.getString("sound", sec.getString("name", "")));
            if (key == null || key.isBlank()) {
                return SoundSpec.NONE;
            }
            net.kyori.adventure.sound.Sound.Source src = SoundSpec.trySource(sec.getString("source", "MASTER"));
            float vol = (float) sec.getDouble("volume", 1.0);
            float pitch = (float) sec.getDouble("pitch", 1.0);
            return new SoundSpec(key, src != null ? src : net.kyori.adventure.sound.Sound.Source.MASTER, vol, pitch);
        }
        return SoundSpec.parse(val.asString(""));
    }

    private static ConfigNode encodeSoundSpec(SoundSpec spec) {
        if (spec == null || spec.isSilent()) {
            return ConfigNode.ScalarNode.of("none");
        }
        return ConfigNode.ScalarNode.of(spec.toCompactString());
    }

    private static ParticleSpec decodeParticleSpec(ConfigValue val) {
        if (val.isNull()) {
            return ParticleSpec.NONE;
        }
        if (val.node() instanceof ConfigNode.MapNode) {
            ConfigSection sec = val.asSection();
            if (!sec.getBoolean("enabled", true)) {
                return ParticleSpec.NONE;
            }
            String type = sec.getString("type", sec.getString("particle", ""));
            if (type == null || type.isBlank()) {
                return ParticleSpec.NONE;
            }
            int count = sec.getInt("count", 6);
            double uniformOffset = sec.getDouble("offset", 0.0);
            double ox = sec.has("offset-x") ? sec.getDouble("offset-x", uniformOffset) : uniformOffset;
            double oy = sec.has("offset-y") ? sec.getDouble("offset-y", uniformOffset) : uniformOffset;
            double oz = sec.has("offset-z") ? sec.getDouble("offset-z", uniformOffset) : uniformOffset;
            double speed = sec.getDouble("speed", 0.02);
            boolean longDistance = sec.getBoolean("long-distance", false);
            Color dustColor = null;
            if (sec.has("dust-color") || sec.has("color")) {
                String rawColor = sec.has("dust-color") ? sec.getString("dust-color", "") : sec.getString("color", "");
                if (rawColor != null && !rawColor.isBlank()) {
                    dustColor = Color.fromARGB(decodeArgbColor(rawColor, Color.WHITE.asARGB()));
                }
            }
            float dustSize = (float) sec.getDouble("dust-size", 1.0);
            Material blockMat = sec.has("block") ? PaperMaterials.find(sec.getString("block", "")) : null;
            Material itemMat = sec.has("item") ? PaperMaterials.find(sec.getString("item", "")) : null;
            return new ParticleSpec(type, count, ox, oy, oz, speed, longDistance, dustColor, dustSize, blockMat, itemMat);
        }
        return ParticleSpec.parse(val.asString(""));
    }

    private static ConfigNode encodeParticleSpec(ParticleSpec spec) {
        if (spec == null || spec.isDisabled()) {
            return ConfigNode.ScalarNode.of("none");
        }
        java.util.List<ConfigNode.MapEntry> entries = new java.util.ArrayList<>();
        entries.add(ConfigNode.MapEntry.of("type", ConfigNode.ScalarNode.of(spec.type())));
        entries.add(ConfigNode.MapEntry.of("count", ConfigNode.ScalarNode.of(spec.count())));
        entries.add(ConfigNode.MapEntry.of("offset-x", ConfigNode.ScalarNode.of(spec.offsetX())));
        entries.add(ConfigNode.MapEntry.of("offset-y", ConfigNode.ScalarNode.of(spec.offsetY())));
        entries.add(ConfigNode.MapEntry.of("offset-z", ConfigNode.ScalarNode.of(spec.offsetZ())));
        entries.add(ConfigNode.MapEntry.of("speed", ConfigNode.ScalarNode.of(spec.speed())));
        if (spec.longDistance()) {
            entries.add(ConfigNode.MapEntry.of("long-distance", ConfigNode.ScalarNode.of(true)));
        }
        if (spec.dustColor() != null) {
            entries.add(ConfigNode.MapEntry.of("dust-color", ConfigNode.ScalarNode.of(String.format("#%06X", spec.dustColor().asRGB()))));
            entries.add(ConfigNode.MapEntry.of("dust-size", ConfigNode.ScalarNode.of(spec.dustSize())));
        }
        if (spec.blockMaterial() != null) {
            entries.add(ConfigNode.MapEntry.of("block", ConfigNode.ScalarNode.of(spec.blockMaterial().name())));
        }
        if (spec.itemMaterial() != null) {
            entries.add(ConfigNode.MapEntry.of("item", ConfigNode.ScalarNode.of(spec.itemMaterial().name())));
        }
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static RichMessageSpec decodeRichMessageSpec(ConfigValue val) {
        if (val.isNull()) {
            return new RichMessageSpec(null, null, null, null, RichMessageSpec.DEFAULT_FADE_IN_MS,
                    RichMessageSpec.DEFAULT_STAY_MS, RichMessageSpec.DEFAULT_FADE_OUT_MS, null);
        }
        if (val.node() instanceof ConfigNode.MapNode) {
            ConfigSection sec = val.asSection();
            String chat = sec.has("chat") ? sec.getString("chat", null) : null;
            String actionbar = sec.has("actionbar") ? sec.getString("actionbar", null) : null;
            String title = sec.has("title") ? sec.getString("title", null) : null;
            String subtitle = sec.has("subtitle") ? sec.getString("subtitle", null) : null;
            long fadeIn = sec.getLong("fade-in", RichMessageSpec.DEFAULT_FADE_IN_MS);
            long stay = sec.getLong("stay", RichMessageSpec.DEFAULT_STAY_MS);
            long fadeOut = sec.getLong("fade-out", RichMessageSpec.DEFAULT_FADE_OUT_MS);
            SoundSpec sound = sec.has("sound") ? decodeSoundSpec(sec.valueExact("sound")) : null;
            String bossbar = sec.has("bossbar") ? sec.getString("bossbar", null) : null;
            BossBar.Color barColor = RichMessageSpec.parseBossBarColor(sec.getString("bossbar-color", null), BossBar.Color.PURPLE);
            BossBar.Overlay barOverlay = RichMessageSpec.parseBossBarOverlay(sec.getString("bossbar-overlay", null), BossBar.Overlay.PROGRESS);
            float barProgress = (float) sec.getDouble("bossbar-progress", 1.0);
            long barDuration = sec.getLong("bossbar-duration-ms", RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS);
            return new RichMessageSpec(
                    chat, actionbar, title, subtitle, fadeIn, stay, fadeOut, sound,
                    bossbar, barColor, barOverlay, barProgress, barDuration
            );
        }
        return new RichMessageSpec(val.asString(""), null, null, null,
                RichMessageSpec.DEFAULT_FADE_IN_MS, RichMessageSpec.DEFAULT_STAY_MS, RichMessageSpec.DEFAULT_FADE_OUT_MS, null);
    }

    private static ConfigNode encodeRichMessageSpec(RichMessageSpec spec) {
        if (spec == null || spec.isEmpty()) {
            return ConfigNode.ScalarNode.of("");
        }
        if (spec.actionbar() == null && spec.title() == null && spec.subtitle() == null
                && spec.bossbar() == null && (spec.sound() == null || spec.sound().isSilent())) {
            return ConfigNode.ScalarNode.of(spec.chat() != null ? spec.chat() : "");
        }
        java.util.List<ConfigNode.MapEntry> entries = new java.util.ArrayList<>();
        if (spec.chat() != null) entries.add(ConfigNode.MapEntry.of("chat", ConfigNode.ScalarNode.of(spec.chat())));
        if (spec.actionbar() != null) entries.add(ConfigNode.MapEntry.of("actionbar", ConfigNode.ScalarNode.of(spec.actionbar())));
        if (spec.title() != null) entries.add(ConfigNode.MapEntry.of("title", ConfigNode.ScalarNode.of(spec.title())));
        if (spec.subtitle() != null) entries.add(ConfigNode.MapEntry.of("subtitle", ConfigNode.ScalarNode.of(spec.subtitle())));
        if (spec.fadeInMs() != RichMessageSpec.DEFAULT_FADE_IN_MS) entries.add(ConfigNode.MapEntry.of("fade-in", ConfigNode.ScalarNode.of(spec.fadeInMs())));
        if (spec.stayMs() != RichMessageSpec.DEFAULT_STAY_MS) entries.add(ConfigNode.MapEntry.of("stay", ConfigNode.ScalarNode.of(spec.stayMs())));
        if (spec.fadeOutMs() != RichMessageSpec.DEFAULT_FADE_OUT_MS) entries.add(ConfigNode.MapEntry.of("fade-out", ConfigNode.ScalarNode.of(spec.fadeOutMs())));
        if (spec.bossbar() != null) {
            entries.add(ConfigNode.MapEntry.of("bossbar", ConfigNode.ScalarNode.of(spec.bossbar())));
            if (spec.bossbarColor() != BossBar.Color.PURPLE) {
                entries.add(ConfigNode.MapEntry.of("bossbar-color", ConfigNode.ScalarNode.of(spec.bossbarColor().name())));
            }
            if (spec.bossbarOverlay() != BossBar.Overlay.PROGRESS) {
                entries.add(ConfigNode.MapEntry.of("bossbar-overlay", ConfigNode.ScalarNode.of(spec.bossbarOverlay().name())));
            }
            if (Math.abs(spec.bossbarProgress() - 1.0f) > 0.001f) {
                entries.add(ConfigNode.MapEntry.of("bossbar-progress", ConfigNode.ScalarNode.of(spec.bossbarProgress())));
            }
            if (spec.bossbarDurationMs() != RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS) {
                entries.add(ConfigNode.MapEntry.of("bossbar-duration-ms", ConfigNode.ScalarNode.of(spec.bossbarDurationMs())));
            }
        }
        if (spec.sound() != null && !spec.sound().isSilent()) {
            entries.add(ConfigNode.MapEntry.of("sound", encodeSoundSpec(spec.sound())));
        }
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static NumberFormatConfig decodeNumberFormatConfig(ConfigValue val) {
        if (val.isNull()) {
            return NumberFormatConfig.DEFAULT;
        }
        if (val.node() instanceof ConfigNode.ScalarNode) {
            String preset = val.asString("DEFAULT").trim().toUpperCase(Locale.ROOT).replace('-', '_');
            return "ZH_CN".equals(preset) || "ZH".equals(preset) ? NumberFormatConfig.ZH_CN : NumberFormatConfig.DEFAULT;
        }
        ConfigSection sec = val.asSection();
        String localeRaw = sec.getString("locale", "en_US");
        Locale locale = (localeRaw != null && !localeRaw.isBlank())
                ? Locale.forLanguageTag(localeRaw.trim().replace('_', '-'))
                : Locale.US;
        boolean compact = sec.getBoolean("compact", true);
        int precision = sec.getInt("precision", 2);
        RoundingMode rm = RoundingMode.HALF_UP;
        String rmRaw = sec.getString("rounding-mode", null);
        if (rmRaw != null && !rmRaw.isBlank()) {
            try {
                rm = RoundingMode.valueOf(rmRaw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
            } catch (IllegalArgumentException ignored) {
            }
        }
        long step = sec.getLong("compact-step", locale.getLanguage().equals("zh") ? 10_000L : 1_000L);
        List<String> suffixes = sec.has("compact-suffixes")
                ? sec.getStringList("compact-suffixes")
                : (step >= 10_000L ? NumberFormatConfig.DEFAULT_ZH_SUFFIXES : NumberFormatConfig.DEFAULT_WESTERN_SUFFIXES);
        String symbol = sec.getString("currency-symbol", NumberFormatConfig.DEFAULT.currencySymbol());
        boolean prefix = sec.getBoolean("currency-prefix", true);
        String sep = sec.getString("currency-separator", "");
        return new NumberFormatConfig(locale, compact, precision, rm, step, suffixes, symbol, prefix, sep);
    }

    private static ConfigNode encodeNumberFormatConfig(NumberFormatConfig cfg) {
        NumberFormatConfig c = cfg != null ? cfg : NumberFormatConfig.DEFAULT;
        List<ConfigNode.MapEntry> entries = new ArrayList<>();
        entries.add(ConfigNode.MapEntry.of("locale", ConfigNode.ScalarNode.of(c.locale().toString())));
        entries.add(ConfigNode.MapEntry.of("compact", ConfigNode.ScalarNode.of(c.compact())));
        entries.add(ConfigNode.MapEntry.of("precision", ConfigNode.ScalarNode.of(c.precision())));
        entries.add(ConfigNode.MapEntry.of("rounding-mode", ConfigNode.ScalarNode.of(c.roundingMode().name())));
        entries.add(ConfigNode.MapEntry.of("compact-step", ConfigNode.ScalarNode.of(c.compactStep())));
        entries.add(ConfigNode.MapEntry.of("compact-suffixes", ConfigNode.ListNode.of(
                c.compactSuffixes().stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList())));
        entries.add(ConfigNode.MapEntry.of("currency-symbol", ConfigNode.ScalarNode.of(c.currencySymbol())));
        entries.add(ConfigNode.MapEntry.of("currency-prefix", ConfigNode.ScalarNode.of(c.currencyPrefix())));
        entries.add(ConfigNode.MapEntry.of("currency-separator", ConfigNode.ScalarNode.of(c.currencySeparator())));
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static Vector decodeVector(ConfigValue val) {
        if (val.node() instanceof ConfigNode.MapNode) {
            var sec = val.asSection();
            return new Vector(sec.getDouble("x", 0.0), sec.getDouble("y", 0.0), sec.getDouble("z", 0.0));
        }
        String raw = val.asNonBlankString();
        if (raw == null) {
            throw new ConfigDecodeException("missing vector");
        }
        String[] parts = raw.trim().split(",");
        if (parts.length != 3) {
            throw new ConfigDecodeException("invalid vector '" + raw + "' (expected 'x,y,z' or {x,y,z})");
        }
        try {
            return new Vector(
                    Double.parseDouble(parts[0].trim()),
                    Double.parseDouble(parts[1].trim()),
                    Double.parseDouble(parts[2].trim())
            );
        } catch (NumberFormatException ex) {
            throw new ConfigDecodeException("invalid numeric vector '" + raw + "'", ex);
        }
    }

    private static int decodeArgbColorValue(ConfigValue val) {
        String raw = val.asNonBlankString();
        if (raw == null) {
            throw new ConfigDecodeException("missing ARGB color");
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("default")) {
            return DEFAULT_BACKGROUND_COLOR;
        }
        if (!trimmed.contains(",") && !trimmed.startsWith("#")
                && !trimmed.startsWith("0x") && !trimmed.startsWith("0X")
                && !trimmed.equalsIgnoreCase("transparent") && !trimmed.equalsIgnoreCase("none")) {
            try {
                return Integer.parseInt(trimmed);
            } catch (NumberFormatException ignored) {
                throw new ConfigDecodeException("invalid ARGB color '" + raw + "' (expected #AARRGGBB, #RRGGBB, r,g,b, 'transparent', 'default', or integer)");
            }
        }
        return decodeBukkitColor(val).asARGB();
    }

    private static Color decodeBukkitColor(ConfigValue val) {
        String raw = val.asNonBlankString();
        if (raw == null) {
            throw new ConfigDecodeException("missing color");
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("transparent") || trimmed.equalsIgnoreCase("none")) {
            return Color.fromARGB(0);
        }
        if (trimmed.contains(",")) {
            String[] parts = trimmed.split(",");
            if (parts.length == 3 || parts.length == 4) {
                try {
                    if (parts.length == 3) {
                        return Color.fromRGB(
                                Integer.parseInt(parts[0].trim()),
                                Integer.parseInt(parts[1].trim()),
                                Integer.parseInt(parts[2].trim())
                        );
                    }
                    return Color.fromARGB(
                            Integer.parseInt(parts[0].trim()),
                            Integer.parseInt(parts[1].trim()),
                            Integer.parseInt(parts[2].trim()),
                            Integer.parseInt(parts[3].trim())
                    );
                } catch (IllegalArgumentException ex) {
                    throw new ConfigDecodeException("invalid RGB/ARGB color '" + raw + "'", ex);
                }
            }
        }
        String hex = trimmed;
        if (hex.startsWith("#")) {
            hex = hex.substring(1);
        } else if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        try {
            if (hex.length() == 6) {
                return Color.fromRGB(Integer.parseUnsignedInt(hex, 16));
            }
            if (hex.length() == 8) {
                return Color.fromARGB(Integer.parseUnsignedInt(hex, 16));
            }
        } catch (NumberFormatException ignored) {
        }
        throw new ConfigDecodeException("invalid color '" + raw + "' (expected #RRGGBB, #AARRGGBB, r,g,b, or 'transparent')");
    }
}
