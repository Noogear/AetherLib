package com.aether.dialog;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class DialogSchemaRegistry {
    public record Property(String key, String type, boolean required) {}
    private static final Map<String, List<Property>> GLOBAL_NODES = new ConcurrentHashMap<>();
    private final Map<String, List<Property>> nodes = new ConcurrentHashMap<>();

    public DialogSchemaRegistry() {
        registerBuiltins();
        nodes.putAll(GLOBAL_NODES);
    }

    public static DialogSchemaRegistry defaults() {
        return new DialogSchemaRegistry();
    }

    private void registerBuiltins() {
        nodes.put("dialog", List.of(
                new Property("title", "template", true),
                new Property("external-title", "template", false),
                new Property("type", "enum(auto,notice,confirmation,multi-action,dialog-list,server-links)", false),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("options", "section", false),
                new Property("pages", "map<page>", false),
                new Property("body", "map<body>", false),
                new Property("inputs", "map<input>", false),
                new Property("buttons", "map<button>", false),
                new Property("yes", "button", false),
                new Property("no", "button", false),
                new Property("action", "button", false),
                new Property("exit", "button", false),
                new Property("dialogs", "list<reference>", false),
                new Property("events", "map<reactions>", false),
                new Property("extra", "map", false)));
        nodes.put("options", List.of(
                new Property("can-close-with-escape", "boolean", false),
                new Property("pause", "boolean", false),
                new Property("after-action", "enum(seamless,close,none,wait-for-response)", false),
                new Property("columns", "int", false),
                new Property("button-width", "int(1..1024)", false),
                new Property("lifetime", "duration", false),
                new Property("min-click-delay", "int", false),
                new Property("back-on-close", "boolean", false),
                new Property("atomic", "boolean", false),
                new Property("default-page", "string", false),
                new Property("fallback-dialog", "dialog-id", false),
                new Property("fallback-menu", "menu-id", false),
                new Property("redraw-policy", "enum(skip-when-has-text-input,force)", false),
                new Property("error-format", "template", false),
                new Property("quick-action", "section", false)));
        nodes.put("quick-action", List.of(
                new Property("mode", "enum(disabled,bootstrap,launcher)", false),
                new Property("tag", "enum(quick-actions,pause-screen-additions)", false),
                new Property("launcher-label", "template", false)));
        nodes.put("body.text", List.of(
                new Property("type", "enum(text,plain-message)", false),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("content", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("source", "source-id", false),
                new Property("per-page", "int", false),
                new Property("template", "template", false),
                new Property("empty-text", "template", false),
                new Property("join", "string", false),
                new Property("variants", "list<body.text>", false)));
        nodes.put("body.item", List.of(
                new Property("type", "literal(item)", true),
                new Property("permission", "string", false),
                new Property("condition", "condition", false),
                new Property("visible-if", "condition", false),
                new Property("item-ref", "template", false),
                new Property("slot", "enum(mainhand,offhand)", false),
                new Property("display", "gui-item", false),
                new Property("material", "item-spec", false),
                new Property("item-model", "key", false),
                new Property("tooltip-style", "key", false),
                new Property("name", "template", false),
                new Property("lore", "list<template>", false),
                new Property("glow", "boolean", false),
                new Property("head", "template", false),
                new Property("empty-fallback", "string", false),
                new Property("description", "template", false),
                new Property("show-decorations", "boolean", false),
                new Property("show-tooltip", "boolean", false),
                new Property("width", "int(1..256)", false),
                new Property("height", "int(1..256)", false)));
        nodes.put("body.include", List.of(
                new Property("type", "literal(include)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("include", "template-id", true),
                new Property("params", "map<template>", false)));
        nodes.put("input.text", List.of(
                new Property("type", "literal(text)", false),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("label-visible", "boolean", false),
                new Property("initial", "template", false),
                new Property("max-length", "int(1..32767)", false),
                new Property("min-length", "int", false),
                new Property("trim", "boolean", false),
                new Property("required", "boolean", false),
                new Property("pattern", "regex", false),
                new Property("multiline", "section(max-lines,height)", false),
                new Property("error", "template", false)));
        nodes.put("input.number-field", List.of(
                new Property("type", "literal(number-field)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("label-visible", "boolean", false),
                new Property("initial", "template", false),
                new Property("max-length", "int(1..32767)", false),
                new Property("min-length", "int", false),
                new Property("trim", "boolean", false),
                new Property("required", "boolean", false),
                new Property("format", "enum(integer,decimal,money)", false),
                new Property("scale", "template", false),
                new Property("scale-input", "input-key", false),
                new Property("decimals", "int(0..10)", false),
                new Property("min", "template", false),
                new Property("max", "template", false),
                new Property("available", "template", false),
                new Property("error", "template", false)));
        nodes.put("input.confirm-text", List.of(
                new Property("type", "literal(confirm-text)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("label-visible", "boolean", false),
                new Property("initial", "template", false),
                new Property("max-length", "int(1..32767)", false),
                new Property("trim", "boolean", false),
                new Property("required", "boolean", false),
                new Property("expected", "template", true),
                new Property("ignore-case", "boolean", false),
                new Property("error", "template", false)));
        nodes.put("input.boolean", List.of(
                new Property("type", "enum(boolean,toggle)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("initial", "template", false),
                new Property("on-true", "string", false),
                new Property("on-false", "string", false),
                new Property("error", "template", false)));
        nodes.put("input.number-range", List.of(
                new Property("type", "enum(number-range,slider)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("min", "template", false),
                new Property("max", "template", false),
                new Property("start", "template", false),
                new Property("end", "template", false),
                new Property("step", "template", false),
                new Property("initial", "template", false),
                new Property("label-format", "string", false),
                new Property("error", "template", false)));
        nodes.put("input.single-option", List.of(
                new Property("type", "enum(single-option,select)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("label-visible", "boolean", false),
                new Property("options", "map-or-list", false),
                new Property("source", "option-source-id", false),
                new Property("initial", "template", false),
                new Property("empty-policy", "enum(hide,error)", false),
                new Property("error", "template", false)));
        nodes.put("input.multi-option", List.of(
                new Property("type", "literal(multi-option)", true),
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("options", "map-or-list", false),
                new Property("source", "option-source-id", false),
                new Property("min-selected", "int", false),
                new Property("max-selected", "int", false),
                new Property("separator", "string", false),
                new Property("error", "template", false)));
        nodes.put("button", List.of(
                new Property("permission", "string", false),
                new Property("condition", "expression", false),
                new Property("visible-if", "expression", false),
                new Property("label", "template", false),
                new Property("tooltip", "template", false),
                new Property("width", "int(1..1024)", false),
                new Property("validate", "boolean", false),
                new Property("cancel", "boolean", false),
                new Property("source", "source-id", false),
                new Property("per-page", "int", false),
                new Property("actions", "reactions", false),
                new Property("variants", "list<button>", false)));
    }

    public List<Property> properties(String node) { return nodes.getOrDefault(node, List.of()); }
    public Map<String, List<Property>> nodes() { return Map.copyOf(nodes); }

    public Map<String, List<Map<String, Object>>> toSchemaMap() {
        var out = new java.util.LinkedHashMap<String, List<Map<String, Object>>>();
        nodes.keySet().stream().sorted().forEach(key -> {
            var props = nodes.get(key).stream().map(p -> {
                var m = new java.util.LinkedHashMap<String, Object>();
                m.put("key", p.key());
                m.put("type", p.type());
                m.put("required", p.required());
                return (Map<String, Object>) m;
            }).toList();
            out.put(key, props);
        });
        return java.util.Collections.unmodifiableMap(out);
    }

    public AutoCloseable register(String node, List<Property> properties) {
        var schema = List.copyOf(properties);
        if (nodes.putIfAbsent(node, schema) != null) throw new IllegalArgumentException("Duplicate schema " + node);
        return () -> nodes.remove(node, schema);
    }

    public AutoCloseable registerIfAbsent(String node, List<Property> properties) {
        var schema = List.copyOf(properties);
        if (nodes.putIfAbsent(node, schema) != null) return () -> {};
        return () -> nodes.remove(node, schema);
    }

    public static AutoCloseable registerGlobal(String node, List<Property> properties) {
        var schema = List.copyOf(properties);
        GLOBAL_NODES.put(node, schema);
        return () -> GLOBAL_NODES.remove(node, schema);
    }
}
