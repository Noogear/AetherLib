package com.aether.objective;

public final class ObjectiveSchema {
    public static final String OBJECTIVE_SCHEMA_JSON = """
            {
              "type": "object",
              "required": ["trigger"],
              "properties": {
                "trigger": {"$ref": "#/$defs/id"},
                "target": {"type": "number", "exclusiveMinimum": 0},
                "amount": {"type": "number", "exclusiveMinimum": 0},
                "currency": {"type": "string"},
                "item": {},
                "consume": {"type": "boolean"},
                "unit": {"enum": ["POINTS", "LEVELS", "points", "levels"]},
                "placeholder": {"type": "string"},
                "operator": {"enum": [">=", ">", "<=", "<", "==", "!=", "contains"]},
                "world": {"type": "string"},
                "x": {"type": "number"},
                "y": {"type": "number"},
                "z": {"type": "number"},
                "min": {"type": "array", "minItems": 3, "maxItems": 3, "items": {"type": "number"}},
                "max": {"type": "array", "minItems": 3, "maxItems": 3, "items": {"type": "number"}},
                "region": {"type": "string"},
                "radius": {"type": "number", "exclusiveMinimum": 0},
                "own-island-only": {"type": "boolean"},
                "remove-blocks": {"type": "boolean"},
                "remove-entities": {"type": "boolean"},
                "blocks": {"$ref": "#/$defs/stringListOrCountMap"},
                "material-tags": {"$ref": "#/$defs/stringListOrCountMap"},
                "fluid-tags": {"$ref": "#/$defs/stringListOrCountMap"},
                "entities": {"$ref": "#/$defs/stringListOrCountMap"},
                "entity-tags": {"$ref": "#/$defs/stringListOrCountMap"},
                "biomes": {"$ref": "#/$defs/stringOrList"},
                "items": {},
                "id": {"$ref": "#/$defs/stringOrList"},
                "statistic": {"$ref": "#/$defs/stringOrList"},
                "biome": {"$ref": "#/$defs/stringOrList"},
                "cause": {"$ref": "#/$defs/stringOrList"},
                "damage_type": {"$ref": "#/$defs/stringOrList"},
                "enchants": {"$ref": "#/$defs/stringOrList"},
                "enchantment": {"$ref": "#/$defs/stringOrList"},
                "condition": {"$ref": "#/$defs/condition"},
                "mode": {"enum": ["INCREMENTAL", "STATEFUL_BOOL", "STATEFUL_VALUE"]},
                "value-var": {"type": "string"},
                "anti-abuse": {
                  "type": "object",
                  "properties": {
                    "ignore-game-modes": {"$ref": "#/$defs/stringOrList"},
                    "world-whitelist": {"$ref": "#/$defs/stringOrList"},
                    "ignore-silk-touch": {"type": "boolean"},
                    "pvp-victim-cooldown": {"type": "string"},
                    "world-blacklist": {"type": "array", "items": {"type": "string"}},
                    "ignore-placed-blocks": {"type": "boolean"},
                    "ignore-spawner": {"type": "boolean"}
                  }
                }
              }
            }""";

    private ObjectiveSchema() {}
}
