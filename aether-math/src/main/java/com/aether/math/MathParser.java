package com.aether.math;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static java.util.Map.entry;

/**
 * Shunting-Yard mathematical expression parser with constant folding and algebraic simplification.
 */
public final class MathParser {

    public enum ParseMode {
        FULL,
        ARITHMETIC_ONLY
    }

    private static final Map<String, Double> NAMED_CONSTANTS = Map.ofEntries(
            entry("pi", Math.PI),
            entry("tau", Math.PI * 2.0),
            entry("e", Math.E),
            entry("true", 1.0),
            entry("false", 0.0)
    );

    private final String input;
    private final ParseMode mode;
    private final boolean safeMath;
    private int pos = 0;
    private Token prevToken = null;

    private MathParser(String input, ParseMode mode, boolean safeMath) {
        this.input = input != null ? input : "";
        this.mode = mode;
        this.safeMath = safeMath;
    }

    public static MathNode parse(String expression) {
        return new MathParser(expression, ParseMode.FULL, false).parseExpression();
    }

    public static MathNode parse(String expression, ParseMode mode) {
        return new MathParser(expression, mode, false).parseExpression();
    }

    public static MathNode parseWithIndex(String expression, Map<String, Integer> varIndex) {
        return parseWithIndex(expression, varIndex, false);
    }

    public static MathNode parseWithIndex(String expression, Map<String, Integer> varIndex, boolean safeMath) {
        MathNode root = new MathParser(expression, ParseMode.FULL, safeMath).parseExpression();
        return bindIndex(root, varIndex, expression);
    }

    private static MathNode tryFoldIdentity(MathNode left, MathNode right, Operator op) {
        return switch (op) {
            case ADD -> {
                if (isZero(left)) yield right;
                if (isZero(right)) yield left;
                yield null;
            }
            case SUBTRACT -> {
                if (isZero(right)) yield left;
                if (isZero(left)) yield new MathNode.UnaryNode(right, true);
                yield null;
            }
            case MULTIPLY -> {
                if (isZero(left) || isZero(right)) yield new MathNode.LiteralNode(0.0);
                if (isOne(left)) yield right;
                if (isOne(right)) yield left;
                if (isNegOne(left)) yield new MathNode.UnaryNode(right, true);
                if (isNegOne(right)) yield new MathNode.UnaryNode(left, true);
                if (sameVar(left, right))
                    yield new MathNode.BinaryNode(left, new MathNode.LiteralNode(2.0), Operator.POWER);
                if (left instanceof MathNode.BinaryNode(MathNode l1, MathNode r1, Operator op1)
                        && op1 == Operator.POWER
                        && r1 instanceof MathNode.LiteralNode(double value)
                        && sameVar(l1, right))
                    yield new MathNode.BinaryNode(l1, new MathNode.LiteralNode(value + 1.0), Operator.POWER);
                if (right instanceof MathNode.BinaryNode(MathNode l1, MathNode r1, Operator op1)
                        && op1 == Operator.POWER
                        && r1 instanceof MathNode.LiteralNode(double value)
                        && sameVar(left, l1))
                    yield new MathNode.BinaryNode(l1, new MathNode.LiteralNode(value + 1.0), Operator.POWER);
                if (left instanceof MathNode.BinaryNode(MathNode lBase, MathNode lExp, Operator lOp)
                        && lOp == Operator.POWER
                        && lExp instanceof MathNode.LiteralNode(double n)
                        && right instanceof MathNode.BinaryNode(MathNode rBase, MathNode rExp, Operator rOp)
                        && rOp == Operator.POWER
                        && rExp instanceof MathNode.LiteralNode(double m)
                        && sameVar(lBase, rBase))
                    yield new MathNode.BinaryNode(lBase, new MathNode.LiteralNode(n + m), Operator.POWER);
                yield null;
            }
            case DIVIDE -> isOne(right) ? left : null;
            case POWER -> {
                if (isZero(right)) yield new MathNode.LiteralNode(1.0);
                if (isOne(right)) yield left;
                yield null;
            }
            case AND -> (isZero(left) || isZero(right)) ? new MathNode.LiteralNode(0.0) : null;
            case OR -> (isNonZeroLiteral(left) || isNonZeroLiteral(right)) ? new MathNode.LiteralNode(1.0) : null;
            default -> null;
        };
    }

    private static boolean isZero(MathNode n) {
        return n instanceof MathNode.LiteralNode(double value) && value == 0.0;
    }

    private static boolean isOne(MathNode n) {
        return n instanceof MathNode.LiteralNode(double value) && value == 1.0;
    }

    private static boolean isNegOne(MathNode n) {
        return n instanceof MathNode.LiteralNode(double value) && value == -1.0;
    }

    private static boolean isNonZeroLiteral(MathNode n) {
        return n instanceof MathNode.LiteralNode(double value) && value != 0.0;
    }

    private static boolean sameVar(MathNode a, MathNode b) {
        if (a instanceof MathNode.VariableNode va && b instanceof MathNode.VariableNode vb) {
            if (va.hasDefault() != vb.hasDefault()) return false;
            return va.index() >= 0 ? va.index() == vb.index() : va.name().equals(vb.name());
        }
        return false;
    }

    private static MathNode foldNode(MathNode node, boolean safeMath) {
        return switch (node) {
            case MathNode.LiteralNode lit -> lit;
            case MathNode.VariableNode v -> v;

            case MathNode.UnaryNode u -> {
                MathNode operand = foldNode(u.operand(), safeMath);
                if (!u.isNegation()) yield operand;
                if (operand instanceof MathNode.LiteralNode(double value))
                    yield new MathNode.LiteralNode(-value);
                if (operand instanceof MathNode.UnaryNode(MathNode inner, boolean neg) && neg)
                    yield inner;
                yield operand == u.operand() ? u : new MathNode.UnaryNode(operand, true);
            }

            case MathNode.FunctionNode f -> {
                List<MathNode> newArgs = new ArrayList<>(f.arguments().size());
                boolean allLit = true;
                boolean changed = false;
                for (int i = 0; i < f.arguments().size(); i++) {
                    MathNode folded = foldNode(f.arguments().get(i), safeMath);
                    newArgs.add(folded);
                    if (!(folded instanceof MathNode.LiteralNode)) allLit = false;
                    if (folded != f.arguments().get(i)) changed = true;
                }
                if (f.function().isFoldable() && allLit) {
                    double[] vals = new double[newArgs.size()];
                    for (int i = 0; i < newArgs.size(); i++) {
                        vals[i] = ((MathNode.LiteralNode) newArgs.get(i)).value();
                    }
                    double foldedVal = (safeMath && f.function() == MathFunction.SQRT)
                            ? MathFunction.safeSqrt(vals[0])
                            : f.function().apply(vals);
                    yield new MathNode.LiteralNode(foldedVal);
                }
                yield changed ? new MathNode.FunctionNode(f.function(), newArgs) : f;
            }

            case MathNode.BinaryNode b -> {
                MathNode left = foldNode(b.left(), safeMath);
                MathNode right = foldNode(b.right(), safeMath);
                if (left instanceof MathNode.LiteralNode(double lVal)
                        && right instanceof MathNode.LiteralNode(double rVal)) {
                    double foldedVal;
                    if (safeMath && b.op() == Operator.DIVIDE) {
                        foldedVal = MathFunction.safeDiv(lVal, rVal);
                    } else if (safeMath && b.op() == Operator.MODULO) {
                        foldedVal = MathFunction.safeMod(lVal, rVal);
                    } else {
                        foldedVal = b.op().apply(lVal, rVal);
                    }
                    yield new MathNode.LiteralNode(foldedVal);
                }
                MathNode folded = tryFoldIdentity(left, right, b.op());
                if (folded != null) yield foldNode(folded, safeMath);
                yield (left == b.left() && right == b.right()) ? b : new MathNode.BinaryNode(left, right, b.op());
            }

            case MathNode.TernaryNode t -> {
                MathNode cond = foldNode(t.condition(), safeMath);
                MathNode trueE = foldNode(t.trueExpr(), safeMath);
                MathNode falseE = foldNode(t.falseExpr(), safeMath);
                if (cond instanceof MathNode.LiteralNode(double value)) {
                    yield value != 0.0 ? trueE : falseE;
                }
                yield (cond == t.condition() && trueE == t.trueExpr() && falseE == t.falseExpr())
                        ? t : new MathNode.TernaryNode(cond, trueE, falseE);
            }

            case MathNode.CustomFunctionNode cf -> {
                List<MathNode> newArgs = new ArrayList<>(cf.arguments().size());
                boolean allLit = true;
                boolean changed = false;
                for (int i = 0; i < cf.arguments().size(); i++) {
                    MathNode folded = foldNode(cf.arguments().get(i), safeMath);
                    newArgs.add(folded);
                    if (!(folded instanceof MathNode.LiteralNode)) allLit = false;
                    if (folded != cf.arguments().get(i)) changed = true;
                }
                if (cf.foldable() && allLit) {
                    MathFunction.RegisteredFunction reg = MathFunction.lookupCustom(cf.name());
                    if (reg != null) {
                        double[] vals = new double[newArgs.size()];
                        for (int i = 0; i < newArgs.size(); i++) {
                            vals[i] = ((MathNode.LiteralNode) newArgs.get(i)).value();
                        }
                        yield new MathNode.LiteralNode(reg.evaluator().apply(vals));
                    }
                }
                yield changed ? new MathNode.CustomFunctionNode(cf.name(), newArgs, cf.foldable()) : cf;
            }

            case MathNode.SumNode s -> {
                MathNode start = foldNode(s.startExpr(), safeMath);
                MathNode end = foldNode(s.endExpr(), safeMath);
                MathNode body = foldNode(s.body(), safeMath);
                yield (start == s.startExpr() && end == s.endExpr() && body == s.body())
                        ? s : new MathNode.SumNode(s.loopVar(), s.depth(), start, end, body);
            }
        };
    }

    private static MathNode bindIndex(MathNode node, Map<String, Integer> varIndex, String rawExpression) {
        return bindIndex(node, varIndex, Map.of(), 0, rawExpression);
    }

    private static MathNode bindIndex(MathNode node, Map<String, Integer> varIndex,
                                      Map<String, Integer> loopVars, int sumDepth, String rawExpression) {
        return switch (node) {
            case MathNode.LiteralNode lit -> lit;
            case MathNode.VariableNode v -> {
                Integer loopIdx = loopVars.get(v.name());
                if (loopIdx != null) {
                    yield new MathNode.VariableNode(v.name(), loopIdx, v.defaultVal());
                }
                Integer idx = varIndex.get(v.name());
                if (idx == null || idx < 0) {
                    throw new MathParseException(rawExpression, 0, "Unknown variable in expression: " + v.name());
                }
                yield new MathNode.VariableNode(v.name(), idx, v.defaultVal());
            }
            case MathNode.UnaryNode u -> new MathNode.UnaryNode(
                    bindIndex(u.operand(), varIndex, loopVars, sumDepth, rawExpression), u.isNegation());
            case MathNode.BinaryNode b -> new MathNode.BinaryNode(
                    bindIndex(b.left(), varIndex, loopVars, sumDepth, rawExpression),
                    bindIndex(b.right(), varIndex, loopVars, sumDepth, rawExpression),
                    b.op()
            );
            case MathNode.FunctionNode f -> {
                List<MathNode> newArgs = new ArrayList<>(f.arguments().size());
                for (MathNode arg : f.arguments()) newArgs.add(bindIndex(arg, varIndex, loopVars, sumDepth, rawExpression));
                yield new MathNode.FunctionNode(f.function(), newArgs);
            }
            case MathNode.TernaryNode t -> new MathNode.TernaryNode(
                    bindIndex(t.condition(), varIndex, loopVars, sumDepth, rawExpression),
                    bindIndex(t.trueExpr(), varIndex, loopVars, sumDepth, rawExpression),
                    bindIndex(t.falseExpr(), varIndex, loopVars, sumDepth, rawExpression)
            );
            case MathNode.CustomFunctionNode cf -> {
                List<MathNode> newArgs = new ArrayList<>(cf.arguments().size());
                for (MathNode arg : cf.arguments()) newArgs.add(bindIndex(arg, varIndex, loopVars, sumDepth, rawExpression));
                yield new MathNode.CustomFunctionNode(cf.name(), newArgs, cf.foldable());
            }
            case MathNode.SumNode s -> {
                MathNode start = bindIndex(s.startExpr(), varIndex, loopVars, sumDepth, rawExpression);
                MathNode end = bindIndex(s.endExpr(), varIndex, loopVars, sumDepth, rawExpression);
                Map<String, Integer> innerLoops = new java.util.HashMap<>(loopVars);
                innerLoops.put(s.loopVar(), MathNode.LOOP_VAR_INDEX_BASE - sumDepth);
                MathNode body = bindIndex(s.body(), varIndex, innerLoops, sumDepth + 1, rawExpression);
                yield new MathNode.SumNode(s.loopVar(), sumDepth, start, end, body);
            }
        };
    }

    private MathParseException parseError(String message) {
        return new MathParseException(input, pos, message);
    }

    private MathParseException parseError(String message, int offset) {
        return new MathParseException(input, offset, message);
    }

    private MathNode parseExpression() {
        prevToken = null;
        MathNode result = parseShuntingYard();
        if (pos < input.length() && input.charAt(pos) == '?') {
            pos++;
            prevToken = null;
            MathNode trueExpr = parseShuntingYard();
            if (pos >= input.length() || input.charAt(pos) != ':') {
                throw parseError("Expected ':' in ternary expression");
            }
            pos++;
            MathNode falseExpr = parseExpression();
            result = new MathNode.TernaryNode(result, trueExpr, falseExpr);
        }
        return foldNode(result, safeMath);
    }

    private MathNode parseShuntingYard() {
        Deque<MathNode> nodes = new ArrayDeque<>();
        Deque<Object> operators = new ArrayDeque<>();

        while (pos < input.length()) {
            char c = input.charAt(pos);

            if (Character.isWhitespace(c)) {
                pos++;
                continue;
            }

            if (c == '?' || c == ':' || c == ')' || c == ',') break;

            if (c == '(') {
                pos++;
                MathNode sub = parseExpression();
                if (pos >= input.length() || input.charAt(pos) != ')') {
                    throw parseError("Mismatched parentheses");
                }
                pos++;
                nodes.push(sub);
                prevToken = new Token(TokenType.RPAREN, ')');
            } else if (isOperatorStartChar(c)) {
                String twoChar = (pos + 1 < input.length()) ? String.valueOf(c) + input.charAt(pos + 1) : null;
                Operator twoOp = (twoChar != null) ? Operator.fromSymbol(twoChar) : null;

                if (twoOp != null) {
                    pushBinaryOp(twoOp, operators, nodes);
                    prevToken = new Token(TokenType.OPERATOR, twoChar);
                    pos += 2;
                } else if (c == '!') {
                    operators.push("UNARY_NOT");
                    prevToken = new Token(TokenType.OPERATOR, c);
                    pos++;
                } else {
                    Operator op = Operator.fromSymbol(c);
                    boolean isUnary = (c == '-' || c == '+') &&
                            (prevToken == null || prevToken.type == TokenType.LPAREN
                                    || prevToken.type == TokenType.COMMA
                                    || prevToken.type == TokenType.OPERATOR);

                    if (isUnary) {
                        operators.push(c == '-' ? "UNARY_MINUS" : "UNARY_PLUS");
                    } else {
                        if (op == null) throw parseError("Unknown operator: " + c);
                        pushBinaryOp(op, operators, nodes);
                    }
                    prevToken = new Token(TokenType.OPERATOR, c);
                    pos++;
                }
            } else if (Character.isDigit(c) || c == '.') {
                int start = pos;
                while (pos < input.length() && (Character.isDigit(input.charAt(pos)) || input.charAt(pos) == '.')) {
                    pos++;
                }
                if (pos < input.length() && (input.charAt(pos) == 'E' || input.charAt(pos) == 'e')) {
                    int ePos = pos;
                    pos++;
                    if (pos < input.length() && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                        pos++;
                    }
                    if (pos < input.length() && Character.isDigit(input.charAt(pos))) {
                        while (pos < input.length() && Character.isDigit(input.charAt(pos))) pos++;
                    } else {
                        pos = ePos;
                    }
                }
                double val = Double.parseDouble(input.substring(start, pos));
                nodes.push(new MathNode.LiteralNode(val));
                prevToken = new Token(TokenType.NUMBER, val);
            } else if (Character.isLetter(c) || c == '_' || c == '{') {
                if (c == '{') {
                    pos++;
                    int nameStart = pos;
                    while (pos < input.length() && input.charAt(pos) != '}' && input.charAt(pos) != ':') {
                        pos++;
                    }
                    int nameEnd = pos;
                    double defaultVal = Double.NaN;
                    if (pos < input.length() && input.charAt(pos) == ':'
                            && pos + 1 < input.length() && input.charAt(pos + 1) == '-') {
                        pos += 2;
                        int defStart = pos;
                        if (pos < input.length() && input.charAt(pos) == '-') pos++;
                        while (pos < input.length() && (Character.isDigit(input.charAt(pos)) || input.charAt(pos) == '.')) {
                            pos++;
                        }
                        if (pos > defStart) {
                            defaultVal = Double.parseDouble(input.substring(defStart, pos));
                        }
                    }
                    if (pos >= input.length() || input.charAt(pos) != '}') {
                        throw parseError("Unclosed '{' in variable reference");
                    }
                    pos++;
                    String identifier = input.substring(nameStart, nameEnd);
                    nodes.push(Double.isNaN(defaultVal)
                            ? new MathNode.VariableNode(identifier)
                            : new MathNode.VariableNode(identifier, defaultVal));
                    prevToken = new Token(TokenType.VARIABLE, identifier);
                } else {
                    int start = pos;
                    while (pos < input.length()
                            && (Character.isLetterOrDigit(input.charAt(pos)) || input.charAt(pos) == '_')) {
                        pos++;
                    }
                    String identifier = input.substring(start, pos);

                    Double namedConst = NAMED_CONSTANTS.get(identifier.toLowerCase(Locale.ROOT));
                    if (namedConst != null) {
                        nodes.push(new MathNode.LiteralNode(namedConst));
                        prevToken = new Token(TokenType.NUMBER, namedConst);
                    } else if (identifier.equalsIgnoreCase("sum") && peekNextNonWhitespace() == '(') {
                        nodes.push(parseSumArgs());
                        prevToken = new Token(TokenType.RPAREN, ')');
                    } else {
                        MathFunction func = MathFunction.fromName(identifier);
                        if (func != null) {
                            nodes.push(parseFunctionArgs(func));
                            prevToken = new Token(TokenType.RPAREN, ')');
                        } else {
                            MathFunction.RegisteredFunction custom = MathFunction.lookupCustom(identifier);
                            if (custom != null) {
                                nodes.push(parseCustomFunctionArgs(identifier.toLowerCase(Locale.ROOT), custom));
                                prevToken = new Token(TokenType.RPAREN, ')');
                            } else {
                                nodes.push(new MathNode.VariableNode(identifier));
                                prevToken = new Token(TokenType.VARIABLE, identifier);
                            }
                        }
                    }
                }
            } else {
                throw parseError("Unexpected character in math expression: " + c);
            }
        }

        while (!operators.isEmpty()) {
            popOperatorToNode(operators, nodes);
        }

        if (nodes.isEmpty()) throw parseError("Empty expression", 0);
        if (nodes.size() > 1) throw parseError("Invalid expression format", 0);
        return nodes.pop();
    }

    private MathNode parseFunctionArgs(MathFunction func) {
        skipWhitespace();
        int funcPos = pos;
        if (pos >= input.length() || input.charAt(pos) != '(') {
            throw parseError("Expected '(' after function " + func);
        }
        pos++;
        List<MathNode> args = new ArrayList<>(func.getArgCount());
        skipWhitespace();
        if (pos < input.length() && input.charAt(pos) == ')') {
            pos++;
        } else {
            args.add(parseExpression());
            while (pos < input.length() && input.charAt(pos) == ',') {
                pos++;
                args.add(parseExpression());
            }
            if (pos >= input.length() || input.charAt(pos) != ')') {
                throw parseError("Expected ')' in function call " + func);
            }
            pos++;
        }
        boolean validArgCount = args.size() == func.getArgCount()
                || (func == MathFunction.SMOOTHSTEP && args.size() == 1);
        if (!validArgCount) {
            throw parseError("Function " + func + " expects " + func.getArgCount() + " args, got " + args.size(), funcPos);
        }
        return new MathNode.FunctionNode(func, args);
    }

    private MathNode parseCustomFunctionArgs(String name, MathFunction.RegisteredFunction reg) {
        skipWhitespace();
        int funcPos = pos;
        if (pos >= input.length() || input.charAt(pos) != '(') {
            throw parseError("Expected '(' after function " + name);
        }
        pos++;
        List<MathNode> args = new ArrayList<>(reg.argCount());
        skipWhitespace();
        if (pos < input.length() && input.charAt(pos) == ')') {
            pos++;
        } else {
            args.add(parseExpression());
            while (pos < input.length() && input.charAt(pos) == ',') {
                pos++;
                args.add(parseExpression());
            }
            if (pos >= input.length() || input.charAt(pos) != ')') {
                throw parseError("Expected ')' in function call " + name);
            }
            pos++;
        }
        if (args.size() != reg.argCount()) {
            throw parseError("Function " + name + " expects " + reg.argCount() + " args, got " + args.size(), funcPos);
        }
        return new MathNode.CustomFunctionNode(name, args, reg.foldable());
    }

    private char peekNextNonWhitespace() {
        int i = pos;
        while (i < input.length() && Character.isWhitespace(input.charAt(i))) i++;
        return i < input.length() ? input.charAt(i) : '\0';
    }

    private MathNode parseSumArgs() {
        skipWhitespace();
        if (pos >= input.length() || input.charAt(pos) != '(') {
            throw parseError("Expected '(' after sum");
        }
        pos++;
        skipWhitespace();
        int varStart = pos;
        while (pos < input.length() && (Character.isLetterOrDigit(input.charAt(pos)) || input.charAt(pos) == '_')) {
            pos++;
        }
        if (pos == varStart || (!Character.isLetter(input.charAt(varStart)) && input.charAt(varStart) != '_')) {
            throw parseError("Expected loop variable identifier as first argument of sum()", varStart);
        }
        String loopVar = input.substring(varStart, pos);
        skipWhitespace();
        if (pos >= input.length() || input.charAt(pos) != ',') {
            throw parseError("Expected ',' after sum loop variable");
        }
        pos++;
        MathNode startExpr = parseExpression();
        if (pos >= input.length() || input.charAt(pos) != ',') {
            throw parseError("Expected ',' after sum start expression");
        }
        pos++;
        MathNode endExpr = parseExpression();
        if (pos >= input.length() || input.charAt(pos) != ',') {
            throw parseError("Expected ',' after sum end expression");
        }
        pos++;
        MathNode bodyExpr = parseExpression();
        if (pos >= input.length() || input.charAt(pos) != ')') {
            throw parseError("Expected ')' closing sum()");
        }
        pos++;
        return new MathNode.SumNode(loopVar, 0, startExpr, endExpr, bodyExpr);
    }

    private void skipWhitespace() {
        while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) pos++;
    }

    private void popOperatorToNode(Deque<Object> operators, Deque<MathNode> nodes) {
        Object opObj = operators.pop();
        if (opObj.equals("UNARY_MINUS")) {
            if (nodes.isEmpty()) throw parseError("Missing operand for unary minus");
            nodes.push(new MathNode.UnaryNode(nodes.pop(), true));
        } else if (opObj.equals("UNARY_PLUS")) {
            if (nodes.isEmpty()) throw parseError("Missing operand for unary plus");
        } else if (opObj.equals("UNARY_NOT")) {
            if (nodes.isEmpty()) throw parseError("Missing operand for logical not");
            nodes.push(new MathNode.BinaryNode(nodes.pop(), new MathNode.LiteralNode(0.0), Operator.EQ));
        } else if (opObj instanceof Operator op) {
            if (nodes.size() < 2) throw parseError("Missing operands for operator " + opObj);
            MathNode right = nodes.pop();
            MathNode left = nodes.pop();
            nodes.push(new MathNode.BinaryNode(left, right, op));
        }
    }

    private boolean isOperatorStartChar(char c) {
        if (Operator.isArithmeticSymbolChar(c)) return true;
        if (mode == ParseMode.ARITHMETIC_ONLY) return false;
        return c == '=' || c == '!' || c == '>' || c == '<' || c == '|' || c == '&';
    }

    private void pushBinaryOp(Operator op, Deque<Object> operators, Deque<MathNode> nodes) {
        while (!operators.isEmpty()) {
            Object topOpObj = operators.peek();
            int topPrecedence;
            if (topOpObj instanceof Operator topOp) {
                topPrecedence = topOp.getPrecedence();
            } else if (topOpObj instanceof String s
                    && (s.equals("UNARY_MINUS") || s.equals("UNARY_PLUS") || s.equals("UNARY_NOT"))) {
                topPrecedence = 4;
            } else {
                break;
            }
            if ((op.isLeftAssociative() && op.getPrecedence() <= topPrecedence)
                    || (!op.isLeftAssociative() && op.getPrecedence() < topPrecedence)) {
                popOperatorToNode(operators, nodes);
            } else {
                break;
            }
        }
        operators.push(op);
    }

    private enum TokenType {
        NUMBER, VARIABLE, OPERATOR, LPAREN, RPAREN, COMMA
    }

    private record Token(TokenType type, Object value) {
    }
}
