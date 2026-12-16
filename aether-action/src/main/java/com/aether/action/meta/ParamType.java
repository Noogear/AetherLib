package com.aether.action.meta;

/**
 * Strongly-typed parameter kinds used by {@link ParamSpec} so visual editors
 * (such as Aether Studio) can automatically render appropriate widgets, pickers,
 * and client-side validators.
 */
public enum ParamType {
    FORMULA,
    ACTION_LINE,
    STRING,
    MINIMESSAGE,
    INT,
    DOUBLE,
    BOOLEAN,
    DURATION,
    CRON,
    TIMESTAMP,
    ENUM,
    SELECT,
    DYNAMIC_REF,
    ITEM_SPEC,
    BLOCK_SPEC,
    ENTITY_SPEC,
    FLUID_TAG,
    BIOME,
    ENCHANTMENT,
    POTION_EFFECT,
    STATISTIC,
    DAMAGE_CAUSE,
    DAMAGE_TYPE,
    WORLD,
    CURRENCY,
    SOUND,
    PARTICLE,
    COMMAND,
    LOCATION,
    LOCATION_RADIUS,
    AABB_REGION,
    LIST,
    COUNT_MAP,
    CONDITION_EXPR,
    REACTION_PLAN,
    PAPI_PLACEHOLDER,
    STATE_KEY,
    VARIABLE_KEY
}
