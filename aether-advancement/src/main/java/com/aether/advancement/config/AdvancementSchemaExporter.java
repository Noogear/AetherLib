package com.aether.advancement.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class AdvancementSchemaExporter {
    private AdvancementSchemaExporter() {}

    public static Path export(Path root) throws IOException {
        Path file = root.resolve("schema/achievements.schema.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "title": "Aether advancement pack",
                  "type": "object",
                  "required": ["nodes"],
                  "oneOf": [{"required": ["tab"]}, {"required": ["attach-to-tab"]}],
                  "properties": {
                    "tab": {
                      "type": "object", "required": ["id"],
                      "properties": {
                        "id": {"$ref": "#/$defs/id"},
                        "title": {"type": "string"},
                        "enabled": {"type": "boolean"},
                        "permission": {"type": "string"},
                        "requirements": {"$ref": "#/$defs/condition"},
                        "rewards": {},
                        "tab-hint": {"type": "string"},
                        "icon": {"type": "string"},
                        "background": {"type": "string"},
                        "order": {"type": "integer"},
                        "discover-on-trigger": {"type": "boolean"},
                        "default-scope": {"enum": ["player", "island", "team", "server"]},
                        "default-visibility": {"enum": ["vanilla", "parent-granted", "always", "hidden"]},
                        "spacing": {"type": "object", "properties": {
                          "x": {"type": "number", "exclusiveMinimum": 0},
                          "y": {"type": "number", "exclusiveMinimum": 0}
                        }}
                      }
                    },
                    "attach-to-tab": {"$ref": "#/$defs/id"},
                    "nodes": {"type": "object", "propertyNames": {"$ref": "#/$defs/id"},
                      "additionalProperties": {"$ref": "#/$defs/node"}}
                  },
                  "$defs": {
                    "id": {"type": "string", "pattern": "^(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+$", "maxLength": 96},
                    "stringOrList": {"oneOf": [{"type": "string"}, {"type": "array", "items": {"type": "string"}}]},
                    "stringListOrCountMap": {
                      "oneOf": [
                        {"type": "string"},
                        {"type": "array", "items": {"type": "string"}},
                        {"type": "object", "additionalProperties": {"type": "number", "exclusiveMinimum": 0}}
                      ]
                    },
                    "condition": {
                      "oneOf": [
                        {"type": "string"},
                        {"type": "boolean"},
                        {"type": "array", "items": {"$ref": "#/$defs/condition"}},
                        {
                          "type": "object",
                          "oneOf": [
                            {"required": ["all"], "properties": {"all": {"type": "array", "items": {"$ref": "#/$defs/condition"}}}, "additionalProperties": false},
                            {"required": ["any"], "properties": {"any": {"type": "array", "items": {"$ref": "#/$defs/condition"}}}, "additionalProperties": false},
                            {"required": ["not"], "properties": {"not": {"$ref": "#/$defs/condition"}}, "additionalProperties": false},
                            {"required": ["group"], "properties": {"group": {"type": "string"}}, "additionalProperties": false}
                          ]
                        }
                      ]
                    },
                    "objective": {"type": "object", "required": ["trigger"], "properties": {
                      "trigger": {"$ref": "#/$defs/id"},
                      "target": {"type": "number", "exclusiveMinimum": 0},
                      "amount": {"type": "number", "exclusiveMinimum": 0},
                      "currency": {"type": "string"},
                      "item": {},
                      "consume": {"type": "boolean"},
                      "placeholder": {"type": "string"},
                      "operator": {"enum": [">=", ">", "<=", "<", "==", "!=", "contains"]},
                      "radius": {"type": "number", "exclusiveMinimum": 0},
                      "own-island-only": {"type": "boolean"},
                      "condition": {"$ref": "#/$defs/condition"},
                      "mode": {"enum": ["INCREMENTAL", "STATEFUL_BOOL", "STATEFUL_VALUE"]},
                      "value-var": {"type": "string"},
                      "blocks": {"$ref": "#/$defs/stringListOrCountMap"},
                      "entities": {"$ref": "#/$defs/stringListOrCountMap"},
                      "items": {},
                      "id": {"$ref": "#/$defs/stringOrList"},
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
                    }},
                    "node": {"type": "object", "properties": {
                      "title": {"type": "string"},
                      "description": {"type": "string"},
                      "icon": {"type": "string"},
                      "frame": {"enum": ["task", "goal", "challenge"]},
                      "tags": {"type": "array", "items": {"type": "string"}},
                      "enabled": {"type": "boolean"},
                      "requirements": {"$ref": "#/$defs/condition"},
                      "min-parents": {"type": "integer", "minimum": 0},
                      "objective-mode": {"enum": ["ALL", "ANY", "MIN"]},
                      "min-objectives": {"type": "integer", "minimum": 1},
                      "on-progress": {},
                      "on-complete": {},
                      "on-first-clear": {},
                      "on-deny": {},
                      "leave-policy": {"enum": ["keep", "reset-if-incomplete", "reset-always"]},
                      "disband-policy": {"enum": ["keep", "reset"]},
                      "track-contributions": {"type": "boolean"},
                      "min-contribution": {"type": "number", "minimum": 0},
                      "min-online-ratio": {"type": "number", "minimum": 0, "maximum": 1},
                      "atomic-submit": {"type": "boolean"},
                      "parent": {"$ref": "#/$defs/id"},
                      "parents": {"type": "array", "items": {"$ref": "#/$defs/id"}, "uniqueItems": true},
                      "pos": {"type": "array", "minItems": 2, "maxItems": 2, "items": {"type": "number"}},
                      "scope": {"enum": ["player", "island", "team", "server"]},
                      "visibility": {"enum": ["vanilla", "parent-granted", "always", "hidden"]},
                      "silhouette": {"type": "boolean"},
                      "silhouette-hint": {"type": "string"},
                      "reward-scope": {"enum": ["per-player", "per-team", "both"]},
                      "claim-mode": {"enum": ["auto", "claim", "mail"]},
                      "overflow-channel": {"type": "string"},
                      "solo-policy": {"enum": ["locked", "fallback-player"]},
                      "claim-policy": {"enum": ["any-member", "joined-before-complete", "contributed-min"]},
                      "announce": {"type": "boolean"},
                      "first-clear": {"type": "boolean"},
                      "points": {"type": "integer", "minimum": 0},
                      "rewards": {},
                      "player-rewards": {},
                      "team-rewards": {},
                      "objective": {"$ref": "#/$defs/objective"},
                      "objectives": {"type": "array", "minItems": 1, "items": {"$ref": "#/$defs/objective"}},
                      "tiers": {"type": "array", "minItems": 1, "items": {"type": "object"}}
                    }}
                  }
                }
                """, StandardCharsets.UTF_8);
        return file;
    }
}
