package com.aether.protection.combat;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Predicate;

/**
 * Ecosystem-wide 9-stage skill damage pipeline with Java 25 {@link ScopedValue} re-entrancy tracking,
 * {@code source-tag} tagging, bounded {@code max-chain-depth}, element conversion, and bidirectional
 * {@link EvEStatSource} actor-vs-target stat queries.
 *
 * <p>Sharing {@link #CURRENT_ORIGIN} across plugins (e.g. AetherWeave player skills &amp; AetherPets
 * companion skills) natively prevents cross-plugin damage-event infinite recursion.
 */
public final class DamagePipeline {

    public enum EvalMode { PREVIEW, CONSUME }

    /** Minimal descriptor for a named damage element used by {@link #evaluate}. */
    public interface DamageTypeSpec {
        String id();
        boolean bypassArmor();
    }

    /** Pre-compiled, dense-slot damage element descriptor for zero-allocation {@link #evaluateCompiled}. */
    public record CompiledDamageType(
            int slot,
            String id,
            boolean bypassArmor,
            int resistanceStatSlot,
            boolean isTrueDamage
    ) implements DamageTypeSpec {
        public static final CompiledDamageType PHYSICAL_FALLBACK = new CompiledDamageType(0, "physical", false, -1, false);

        public CompiledDamageType(int slot, String id, boolean bypassArmor, int resistanceStatSlot) {
            this(slot, id, bypassArmor, resistanceStatSlot, "true".equals(id));
        }

        public boolean effectiveBypassArmor() {
            return bypassArmor || isTrueDamage;
        }
    }

    @FunctionalInterface
    public interface EvEStatSource {
        EvEStatSource NONE = (_, _, _, _) -> 0.0;
        double evaluate(UUID actorId, @Nullable UUID targetId, String statKey, EvalMode mode);
    }

    public record DamageOrigin(
            UUID actorId,
            @Nullable String skillId,
            @Nullable String sourceTag,
            int chainDepth
    ) {}

    /** Active skill-damage origin bound strictly to the dynamic call stack via Java 25 ScopedValue. */
    public static final ScopedValue<DamageOrigin> CURRENT_ORIGIN = ScopedValue.newInstance();

    public record DamageRequest(
            UUID actorId,
            @Nullable UUID targetId,
            double baseDamage,
            double addBase,
            String element,
            @Nullable String convertElement,
            double convertRatio,
            double critChance,
            double critMultiplier,
            double critRoll,
            double addCombined,
            double finalMultiplier,
            double armorMitigation,
            double elementResistance,
            double secondaryElementResistance,
            double shieldAmount,
            double lifestealRatio,
            double reflectRatio,
            @Nullable String sourceTag,
            EvalMode mode
    ) {
        public DamageRequest(
                UUID actorId, @Nullable UUID targetId, double baseDamage, double addBase,
                String element, @Nullable String convertElement, double convertRatio,
                double critChance, double critMultiplier, double critRoll,
                double addCombined, double finalMultiplier, double armorMitigation,
                double elementResistance, double shieldAmount, double lifestealRatio,
                double reflectRatio, @Nullable String sourceTag, EvalMode mode
        ) {
            this(actorId, targetId, baseDamage, addBase, element, convertElement, convertRatio,
                    critChance, critMultiplier, critRoll, addCombined, finalMultiplier, armorMitigation,
                    elementResistance, 0.0, shieldAmount, lifestealRatio, reflectRatio, sourceTag, mode);
        }

        public static DamageRequest simple(UUID actorId, @Nullable UUID targetId, double amount, String element, @Nullable String sourceTag) {
            return new DamageRequest(
                    actorId, targetId, amount, 0.0, element, null, 0.0,
                    0.0, 1.5, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, sourceTag, EvalMode.CONSUME
            );
        }
    }

    public record DamageResult(
            double finalDamage,
            double absorbedByShield,
            String primaryElement,
            double primaryDamage,
            boolean primaryBypassArmor,
            @Nullable String secondaryElement,
            double secondaryDamage,
            boolean secondaryBypassArmor,
            boolean critical,
            double lifestealHeal,
            double reflectedDamage,
            @Nullable String sourceTag,
            int chainDepth
    ) {}

    /** Reusable primitive output frame for zero-allocation hot-path compiled damage evaluation. */
    public static final class CompiledEvalOut {
        public double finalDamage;
        public double absorbedByShield;
        public double primaryDamage;
        public boolean primaryBypassArmor;
        public double secondaryDamage;
        public boolean secondaryBypassArmor;
        public boolean critical;
        public double lifestealHeal;
        public double reflectedDamage;
    }

    private DamagePipeline() {}

    public static boolean isInsideSkillDamage() {
        return CURRENT_ORIGIN.isBound();
    }

    /**
     * Single-lookup combined check for self-reentrancy (zero-allocation namespace:key comparison)
     * and chain depth cap (1 {@link ScopedValue#isBound()} check).
     */
    public static boolean blocksExecution(String namespace, String key, boolean allowSelfReentry, int maxChainDepth) {
        if (!CURRENT_ORIGIN.isBound()) return false;
        DamageOrigin origin = CURRENT_ORIGIN.get();
        if (origin.chainDepth() > maxChainDepth) return true;
        return !allowSelfReentry && matchesQualifiedId(origin.skillId(), namespace, key);
    }

    /** Single-lookup combined check for self-reentrancy and chain depth cap using a qualified id string. */
    public static boolean blocksExecution(@Nullable String qualifiedId, boolean allowSelfReentry, int maxChainDepth) {
        if (!CURRENT_ORIGIN.isBound()) return false;
        DamageOrigin origin = CURRENT_ORIGIN.get();
        if (origin.chainDepth() > maxChainDepth) return true;
        return !allowSelfReentry && qualifiedId != null && qualifiedId.equals(origin.skillId());
    }

    public static boolean blocksReentry(String namespace, String key, boolean allowSelfReentry) {
        if (allowSelfReentry || !CURRENT_ORIGIN.isBound()) return false;
        return matchesQualifiedId(CURRENT_ORIGIN.get().skillId(), namespace, key);
    }

    public static boolean blocksReentry(@Nullable String qualifiedId, boolean allowSelfReentry) {
        if (allowSelfReentry || qualifiedId == null || !CURRENT_ORIGIN.isBound()) return false;
        return qualifiedId.equals(CURRENT_ORIGIN.get().skillId());
    }

    private static boolean matchesQualifiedId(@Nullable String source, String namespace, String key) {
        if (source == null) return false;
        int split = namespace.length();
        return source.length() == split + 1 + key.length()
                && source.charAt(split) == ':'
                && source.startsWith(namespace)
                && source.endsWith(key);
    }

    public static int currentChainDepth() {
        return CURRENT_ORIGIN.isBound() ? CURRENT_ORIGIN.get().chainDepth() : 0;
    }

    public static boolean currentHasSourceTag(String queryTag) {
        if (!CURRENT_ORIGIN.isBound() || queryTag == null || queryTag.isEmpty()) return false;
        String active = CURRENT_ORIGIN.get().sourceTag();
        if (active == null || active.isEmpty()) return false;
        int qLen = queryTag.length();
        int aLen = active.length();
        if (aLen < qLen) return false;
        return active.regionMatches(true, 0, queryTag, 0, qLen)
                && (aLen == qLen || active.charAt(qLen) == '.');
    }

    /** Executes {@code body} inside a nested {@link ScopedValue} frame incrementing {@code chainDepth}. */
    public static void runWithOrigin(UUID actorId, @Nullable String skillId, @Nullable String sourceTag, Runnable body) {
        runWithOriginAtDepth(actorId, skillId, sourceTag, currentChainDepth() + 1, body);
    }

    /** Executes {@code body} with an explicit {@code chainDepth} (preserves depth across async/Folia region hops). */
    public static void runWithOriginAtDepth(UUID actorId, @Nullable String skillId, @Nullable String sourceTag, int chainDepth, Runnable body) {
        ScopedValue.where(CURRENT_ORIGIN, new DamageOrigin(actorId, skillId, sourceTag, Math.max(1, chainDepth))).run(body);
    }

    public static <T> T callWithOrigin(UUID actorId, @Nullable String skillId, @Nullable String sourceTag, Callable<T> body) throws Exception {
        int nextDepth = currentChainDepth() + 1;
        return ScopedValue.where(CURRENT_ORIGIN, new DamageOrigin(actorId, skillId, sourceTag, nextDepth)).call(body::call);
    }

    /**
     * Evaluates the ordered 9-stage pipeline:
     * {@code BASE -> ADD_BASE -> ELEMENT_CONVERT -> CRIT -> ADD_COMBINED -> MULTIPLY -> MITIGATION -> SHIELD_ABSORB -> POST_HIT}.
     */
    public static DamageResult evaluate(
            DamageRequest req,
            @Nullable Map<String, ? extends DamageTypeSpec> elementRegistry,
            @Nullable EvEStatSource eveSource
    ) {
        Predicate<String> bypassLookup = elementRegistry == null ? null : el -> {
            DamageTypeSpec spec = elementRegistry.get(el);
            return spec != null && spec.bypassArmor();
        };
        return evaluate(req, bypassLookup, eveSource);
    }

    /** Evaluates the ordered 9-stage pipeline using a custom armor-bypass predicate per normalized element id. */
    public static DamageResult evaluate(
            DamageRequest req,
            @Nullable Predicate<String> bypassArmorLookup,
            @Nullable EvEStatSource eveSource
    ) {
        // 1. BASE & 2. ADD_BASE
        double base = Math.max(0.0, req.baseDamage());
        double eveFlat = eveSource != null ? eveSource.evaluate(req.actorId(), req.targetId(), "damage_flat", req.mode()) : 0.0;
        double dmg = Math.max(0.0, base + req.addBase() + eveFlat);

        // 3. ELEMENT_CONVERT
        String primaryEl = normalizeElement(req.element());
        String secondaryEl = null;
        double primaryShare = 1.0;
        double secondaryShare = 0.0;
        if (req.convertElement() != null && !req.convertElement().isBlank() && req.convertRatio() > 0.0) {
            double ratio = Math.min(1.0, req.convertRatio());
            String conv = normalizeElement(req.convertElement());
            if (ratio >= 0.999) {
                primaryEl = conv;
            } else {
                secondaryEl = conv;
                primaryShare = 1.0 - ratio;
                secondaryShare = ratio;
            }
        }

        // 4. CRIT
        double eveCrit = eveSource != null ? eveSource.evaluate(req.actorId(), req.targetId(), "crit_chance", req.mode()) : 0.0;
        double totalCritChance = Math.max(0.0, Math.min(1.0, req.critChance() + eveCrit));
        boolean crit = totalCritChance > 0.0 && req.critRoll() < totalCritChance;
        if (crit) {
            dmg *= Math.max(1.0, req.critMultiplier());
        }

        // 5. ADD_COMBINED & 6. MULTIPLY
        double evePct = eveSource != null ? eveSource.evaluate(req.actorId(), req.targetId(), "damage_multiplier", req.mode()) : 0.0;
        dmg = Math.max(0.0, dmg + req.addCombined());
        dmg *= Math.max(0.0, req.finalMultiplier() * (1.0 + evePct));

        // 7. MITIGATION (TRUE element or bypassArmor=true skips armor mitigation)
        boolean pBypass = "true".equals(primaryEl) || (bypassArmorLookup != null && bypassArmorLookup.test(primaryEl));
        double pDmg = dmg * primaryShare;
        if (!pBypass) {
            pDmg *= (1.0 - clampMitigation(req.armorMitigation()));
        }
        if (!"true".equals(primaryEl)) {
            pDmg *= (1.0 - Math.max(-1.0, Math.min(0.95, req.elementResistance())));
        }

        double sDmg = 0.0;
        boolean sBypass = false;
        if (secondaryEl != null && secondaryShare > 0.0) {
            sBypass = "true".equals(secondaryEl) || (bypassArmorLookup != null && bypassArmorLookup.test(secondaryEl));
            sDmg = dmg * secondaryShare;
            if (!sBypass) sDmg *= (1.0 - clampMitigation(req.armorMitigation()));
            if (!"true".equals(secondaryEl)) {
                sDmg *= (1.0 - Math.max(-1.0, Math.min(0.95, req.secondaryElementResistance())));
            }
        }

        double postMit = Math.max(0.0, pDmg + sDmg);

        // 8. SHIELD_ABSORB
        double shield = Math.max(0.0, req.shieldAmount());
        double absorbed = Math.min(shield, postMit);
        double finalDmg = Math.max(0.0, postMit - absorbed);

        // 9. POST_HIT (lifesteal / reflection)
        double lifesteal = finalDmg * Math.max(0.0, req.lifestealRatio());
        double reflected = postMit * Math.max(0.0, req.reflectRatio());

        return new DamageResult(
                finalDmg, absorbed, primaryEl, pDmg, pBypass, secondaryEl, sDmg, sBypass,
                crit, lifesteal, reflected, req.sourceTag(), currentChainDepth()
        );
    }

    /**
     * Zero-parse, zero-allocation 9-stage evaluation directly over pre-compiled {@link CompiledDamageType}s.
     * Writes identical mathematical results to {@link #evaluate} into {@code out} with zero map lookups,
     * zero string normalization, and zero record/lambda allocations.
     */
    public static void evaluateCompiled(
            double baseDamage,
            double addBase,
            CompiledDamageType primaryDt,
            @Nullable CompiledDamageType secondaryDt,
            double convertRatio,
            double critChance,
            double critMultiplier,
            double critRoll,
            double addCombined,
            double finalMultiplier,
            double armorMitigation,
            double elementResistance,
            double secondaryElementResistance,
            double shieldAmount,
            double lifestealRatio,
            double reflectRatio,
            double eveFlat,
            double eveCritChance,
            double eveDamageMultiplier,
            CompiledEvalOut out
    ) {
        // 1. BASE & 2. ADD_BASE
        double dmg = Math.max(0.0, Math.max(0.0, baseDamage) + addBase + eveFlat);

        // 3. ELEMENT_CONVERT
        CompiledDamageType pDt = primaryDt;
        CompiledDamageType sDt = null;
        double primaryShare = 1.0;
        double secondaryShare = 0.0;
        if (secondaryDt != null && convertRatio > 0.0) {
            double ratio = Math.min(1.0, convertRatio);
            if (ratio >= 0.999) {
                pDt = secondaryDt;
            } else {
                sDt = secondaryDt;
                primaryShare = 1.0 - ratio;
                secondaryShare = ratio;
            }
        }

        // 4. CRIT
        double totalCritChance = Math.max(0.0, Math.min(1.0, critChance + eveCritChance));
        boolean crit = totalCritChance > 0.0 && critRoll < totalCritChance;
        if (crit) {
            dmg *= Math.max(1.0, critMultiplier);
        }

        // 5. ADD_COMBINED & 6. MULTIPLY
        dmg = Math.max(0.0, dmg + addCombined);
        dmg *= Math.max(0.0, finalMultiplier * (1.0 + eveDamageMultiplier));

        // 7. MITIGATION
        boolean pBypass = pDt.effectiveBypassArmor();
        double pDmg = dmg * primaryShare;
        if (!pBypass) {
            pDmg *= (1.0 - clampMitigation(armorMitigation));
        }
        if (!pDt.isTrueDamage()) {
            pDmg *= (1.0 - Math.max(-1.0, Math.min(0.95, elementResistance)));
        }

        double sDmg = 0.0;
        boolean sBypass = false;
        if (sDt != null && secondaryShare > 0.0) {
            sBypass = sDt.effectiveBypassArmor();
            sDmg = dmg * secondaryShare;
            if (!sBypass) {
                sDmg *= (1.0 - clampMitigation(armorMitigation));
            }
            if (!sDt.isTrueDamage()) {
                sDmg *= (1.0 - Math.max(-1.0, Math.min(0.95, secondaryElementResistance)));
            }
        }

        double postMit = Math.max(0.0, pDmg + sDmg);

        // 8. SHIELD_ABSORB
        double shield = Math.max(0.0, shieldAmount);
        double absorbed = Math.min(shield, postMit);
        double finalDmg = Math.max(0.0, postMit - absorbed);

        // 9. POST_HIT
        out.finalDamage = finalDmg;
        out.absorbedByShield = absorbed;
        out.primaryDamage = pDmg;
        out.primaryBypassArmor = pBypass;
        out.secondaryDamage = sDmg;
        out.secondaryBypassArmor = sBypass;
        out.critical = crit;
        out.lifestealHeal = finalDmg * Math.max(0.0, lifestealRatio);
        out.reflectedDamage = postMit * Math.max(0.0, reflectRatio);
    }

    private static String normalizeElement(@Nullable String raw) {
        return (raw == null || raw.isBlank()) ? "physical" : raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    }

    private static double clampMitigation(double v) {
        return Math.max(0.0, Math.min(0.95, v));
    }
}
