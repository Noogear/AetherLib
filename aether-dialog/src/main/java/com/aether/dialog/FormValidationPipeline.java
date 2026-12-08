package com.aether.dialog;

import com.aether.common.MoneyParser;
import com.aether.dialog.ast.DialogSpec.Field;
import com.aether.dialog.ast.DialogSpec.TextInput;
import io.papermc.paper.dialog.DialogResponseView;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class FormValidationPipeline {
    enum Kind { TEXT, BOOLEAN, NUMBER }

    record Wire(String key, Kind kind) {
        Object read(DialogResponseView view) {
            return switch (kind) {
                case TEXT -> view.getText(key);
                case BOOLEAN -> view.getBoolean(key);
                case NUMBER -> view.getFloat(key);
            };
        }
    }

    record InputLimits(Field field, List<Wire> wires, Function<Map<String, Object>, Object> decode,
                       Function<Map<String, Object>, Object> draftExtractor) {
        InputLimits(Field field, List<Wire> wires, Function<Map<String, Object>, Object> decode) {
            this(field, wires, decode, null);
        }
    }
    record Result(DialogSubmission submission, Map<String, Object> draft, DialogTemplate error) {}

    static Map<String, Object> read(List<InputLimits> limits, DialogResponseView response) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (var limit : limits) {
            for (var wire : limit.wires()) {
                Object value = wire.read(response);
                if (value != null) data.put(wire.key(), value);
            }
        }
        return Map.copyOf(data);
    }

    static Result validate(List<InputLimits> limits, Map<String, Object> wire,
                           Map<String, Object> previous, Map<String, Object> previousDraft) {
        Map<String, Object> valid = new LinkedHashMap<>(previous);
        Map<String, Object> draft = new LinkedHashMap<>(previousDraft);
        DialogTemplate error = null;
        for (var limit : limits) {
            String key = limit.field().key();
            valid.remove(key);
            try {
                Object value = limit.decode().apply(wire);
                if (value != null) {
                    valid.put(key, value);
                    Object original = limit.wires().size() == 1 && limit.wires().getFirst().kind() == Kind.TEXT
                            ? wire.get(limit.wires().getFirst().key()) : null;
                    draft.put(key, original == null ? value : original);
                } else draft.remove(key);
            } catch (IllegalArgumentException | ArithmeticException failure) {
                if (error == null) error = limit.field().error();
                if (limit.draftExtractor() != null) {
                    Object partial = limit.draftExtractor().apply(wire);
                    if (partial != null) draft.put(key, partial);
                } else if (limit.wires().size() == 1) {
                    Object input = wire.get(limit.wires().getFirst().key());
                    if (input != null) draft.put(key, input);
                }
            }
        }
        return new Result(new DialogSubmission(valid), Map.copyOf(draft), error);
    }

    static InputLimits text(TextInput node, int maxLength, String expected, String min, String max, String available,
                            String currencyScale) {
        return text(node, maxLength, expected, min, max, available, currencyScale, Map.of());
    }

    static InputLimits text(TextInput node, int maxLength, String expected, String min, String max, String available,
                            String currencyScale, Map<?, ?> currencyScales) {
        String key = node.field().key();
        return new InputLimits(node.field(), List.of(new Wire(key, Kind.TEXT)), values -> {
            String raw = (String) values.getOrDefault(key, "");
            require(raw.length() <= maxLength);
            String input = node.trim() ? raw.strip() : raw;
            if (input.isEmpty() && !node.required() && node.expected() == null && node.minLength() == 0) {
                return node.format() == null ? "" : null;
            }
            require((!node.required() || !input.isBlank()) && input.length() >= node.minLength());
            require(node.pattern() == null || node.pattern().matcher(input).matches());
            require(expected == null || (node.ignoreCase() ? expected.equalsIgnoreCase(input) : expected.equals(input)));
            if (node.format() == null) return input;
            return switch (node.format()) {
                case MONEY -> {
                    long minimum = min == null ? 1L : safeLong(min);
                    long maximum = max == null ? Long.MAX_VALUE : safeLong(max);
                    long balance = available == null ? maximum : safeLong(available);
                    require(node.scaleInput() == null || values.containsKey(node.scaleInput()));
                    Object configured = node.scaleInput() == null ? currencyScale
                            : currencyScales.get(values.get(node.scaleInput()));
                    require(configured != null);
                    int scale = Integer.parseInt(configured.toString());
                    require(scale >= 0 && scale <= 6);
                    var result = MoneyParser.parse(input, scale, balance, minimum, maximum);
                    require(result.valid());
                    yield result.amount();
                }
                case INTEGER -> {
                    if (input.indexOf('.') < 0 && input.indexOf('e') < 0 && input.indexOf('E') < 0) {
                        long parsed = Long.parseLong(input);
                        require(min == null || BigDecimal.valueOf(parsed).compareTo(safeDecimal(min)) >= 0);
                        require(max == null || BigDecimal.valueOf(parsed).compareTo(safeDecimal(max)) <= 0);
                        yield parsed;
                    }
                    yield bounded(safeDecimal(input), min, max).longValueExact();
                }
                case DECIMAL -> {
                    var value = bounded(safeDecimal(input), min, max);
                    require(value.stripTrailingZeros().scale() <= node.decimals());
                    yield value;
                }
            };
        });
    }

    static InputLimits toggle(Field field) {
        return one(field, Kind.BOOLEAN, value -> value instanceof Boolean);
    }

    static InputLimits slider(Field field, float min, float max, Float step) {
        String key = field.key();
        double start = Double.parseDouble(Float.toString(min));
        double end = Double.parseDouble(Float.toString(max));
        return new InputLimits(field, List.of(new Wire(key, Kind.NUMBER)), values -> {
            Object raw = values.get(key);
            require(raw instanceof Float value && Float.isFinite(value));
            double number = Double.parseDouble(Float.toString((Float) raw));
            double epsilon = Math.max(1e-6, Math.ulp((Float) raw));
            require(number >= start - epsilon && number <= end + epsilon);
            if (step != null && Math.abs(number - end) > epsilon) {
                double spacing = Double.parseDouble(Float.toString(step));
                double count = (number - start) / spacing;
                require(Math.abs(count - Math.rint(count)) * spacing <= epsilon);
            }
            return Math.clamp(number, start, end);
        });
    }

    static InputLimits select(Field field, java.util.Set<String> options) {
        return one(field, Kind.TEXT, options::contains);
    }

    static InputLimits multi(Field field, List<Wire> wires, List<String> options, int min, int max) {
        Function<Map<String, Object>, Object> partial = values -> {
            var selected = new java.util.ArrayList<String>();
            for (int index = 0; index < wires.size(); index++) {
                if (Boolean.TRUE.equals(values.get(wires.get(index).key()))) selected.add(options.get(index));
            }
            return List.copyOf(selected);
        };
        return new InputLimits(field, wires, values -> {
            var selected = new java.util.ArrayList<String>();
            for (int index = 0; index < wires.size(); index++) {
                Object value = values.get(wires.get(index).key());
                require(value instanceof Boolean);
                if (Boolean.TRUE.equals(value)) selected.add(options.get(index));
            }
            require(selected.size() >= min && selected.size() <= max);
            return List.copyOf(selected);
        }, partial);
    }

    private static InputLimits one(Field field, Kind kind, java.util.function.Predicate<Object> valid) {
        return new InputLimits(field, List.of(new Wire(field.key(), kind)), values -> {
            Object value = values.get(field.key());
            require(value != null && valid.test(value));
            return value;
        });
    }

    static BigDecimal safeDecimal(String raw) {
        require(raw != null && !raw.isEmpty() && raw.length() <= 64);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == 'e' || c == 'E') {
                throw new IllegalArgumentException("Scientific notation is not allowed");
            }
        }
        BigDecimal value = new BigDecimal(raw);
        require(value.precision() <= 64 && Math.abs(value.scale()) <= 64);
        return value;
    }

    private static long safeLong(String raw) {
        if (raw.indexOf('.') < 0 && raw.indexOf('e') < 0 && raw.indexOf('E') < 0) {
            return Long.parseLong(raw);
        }
        return safeDecimal(raw).longValueExact();
    }

    private static BigDecimal bounded(BigDecimal value, String min, String max) {
        require(min == null || value.compareTo(safeDecimal(min)) >= 0);
        require(max == null || value.compareTo(safeDecimal(max)) <= 0);
        return value;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid dialog input");
    }

    private FormValidationPipeline() {}
}
