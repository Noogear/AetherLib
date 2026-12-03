package com.aether.math;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.diagnostic.ConfigDecodeException;
import com.aether.config.node.ConfigNode;

/**
 * {@link ConfigCodec} factories binding {@link FormulaSpec} directly into {@code aether-config-core}
 * with load-time syntax and variable-name diagnostics.
 */
public final class FormulaCodecs {

    private FormulaCodecs() {
    }

    /**
     * Codec for variable-free or lazily bound formulas (numeric scalars or expression strings),
     * validating syntax eagerly at decode time.
     */
    public static final ConfigCodec<FormulaSpec> FORMULA = ConfigCodec.of(
            val -> {
                Object raw = val.raw();
                if (raw == null) {
                    throw new ConfigDecodeException("missing formula expression");
                }
                if (raw instanceof Number n) {
                    return FormulaSpec.constant(n.doubleValue());
                }
                String expr = String.valueOf(raw).trim();
                if (expr.isEmpty()) {
                    throw new ConfigDecodeException("blank formula expression");
                }
                try {
                    return FormulaSpec.of(expr);
                } catch (IllegalArgumentException ex) {
                    throw new ConfigDecodeException("invalid formula '" + expr + "': " + ex.getMessage(), ex);
                }
            },
            (spec, ctx) -> ConfigNode.ScalarNode.of(spec.expression())
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        return registry.register(FormulaSpec.class, FORMULA);
    }

    /**
     * Strict codec validating and compiling the formula against {@code varNames} during config load,
     * surfacing syntax or unknown-variable errors as {@link ConfigDecodeException}.
     */
    public static ConfigCodec<FormulaSpec> forVariables(String... varNames) {
        String[] copy = varNames != null ? varNames.clone() : new String[0];
        return ConfigCodec.of(
                val -> {
                    Object raw = val.raw();
                    if (raw == null) {
                        throw new ConfigDecodeException("missing formula expression");
                    }
                    String expr = raw instanceof Number n ? Double.toString(n.doubleValue()) : String.valueOf(raw).trim();
                    if (expr.isEmpty()) {
                        throw new ConfigDecodeException("blank formula expression");
                    }
                    try {
                        return FormulaSpec.compile(expr, copy);
                    } catch (IllegalArgumentException ex) {
                        throw new ConfigDecodeException("invalid formula '" + expr + "': " + ex.getMessage(), ex);
                    }
                },
                (spec, ctx) -> ConfigNode.ScalarNode.of(spec.expression())
        );
    }
}
