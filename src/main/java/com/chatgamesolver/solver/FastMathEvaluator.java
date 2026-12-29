package com.chatgamesolver.solver;

/**
 * Fast recursive-descent arithmetic expression evaluator.
 * Executes in ~1-3 microseconds with zero ScriptEngine/regex overhead.
 *
 * Supports: +, -, *, ×, x (between operands), /, ÷, %, ^, parentheses, unary +/-,
 * decimals, and thousands-separator commas (e.g. "1,250 + 750").
 */
public final class FastMathEvaluator {
    private static final double EPSILON = 1e-9;

    private FastMathEvaluator() {}

    /**
     * Attempts to evaluate the given expression string.
     * Returns formatted result string, or null if invalid.
     */
    public static String evaluate(String expr) {
        if (expr == null || expr.isEmpty()) {
            return null;
        }
        Parser parser = new Parser(expr);
        try {
            double value = parser.parseExpression();
            parser.skipWhitespace();
            if (parser.hasMore() || !parser.sawOperator || !Double.isFinite(value)) {
                return null;
            }
            return formatNumber(value);
        } catch (ArithmeticException | IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Evaluates an expression allowing standalone numbers (used when already matched as math).
     */
    public static String formatNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < EPSILON && Math.abs(value) < 9.0e15) {
            return Long.toString(Math.round(value));
        }
        // Trim trailing zeros after decimal point
        double rounded = Math.round(value * 1_000_000.0) / 1_000_000.0;
        String s = Double.toString(rounded);
        if (s.endsWith(".0")) {
            return s.substring(0, s.length() - 2);
        }
        return s;
    }

    private static final class Parser {
        private final String input;
        private final int length;
        private int pos;
        private boolean sawOperator;

        Parser(String input) {
            this.input = input;
            this.length = input.length();
        }

        boolean hasMore() {
            return pos < length;
        }

        void skipWhitespace() {
            while (pos < length) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u00A0') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        double parseExpression() {
            double left = parseTerm();
            while (true) {
                skipWhitespace();
                if (pos >= length) break;
                char op = input.charAt(pos);
                if (op == '+' || op == '-' || op == '\u2212') {
                    pos++;
                    sawOperator = true;
                    double right = parseTerm();
                    left = (op == '+') ? (left + right) : (left - right);
                } else {
                    break;
                }
            }
            return left;
        }

        double parseTerm() {
            double left = parsePower();
            while (true) {
                skipWhitespace();
                if (pos >= length) break;
                char op = input.charAt(pos);
                if (op == '*' || op == '\u00D7' || op == 'x' || op == 'X' || op == '\u22C5') {
                    pos++;
                    sawOperator = true;
                    left *= parsePower();
                } else if (op == '/' || op == '\u00F7') {
                    pos++;
                    sawOperator = true;
                    double denom = parsePower();
                    if (denom == 0.0) throw new ArithmeticException("Division by zero");
                    left /= denom;
                } else if (op == '%') {
                    pos++;
                    sawOperator = true;
                    double denom = parsePower();
                    if (denom == 0.0) throw new ArithmeticException("Modulo by zero");
                    left %= denom;
                } else {
                    break;
                }
            }
            return left;
        }

        double parsePower() {
            double base = parseUnary();
            skipWhitespace();
            if (pos < length && input.charAt(pos) == '^') {
                pos++;
                sawOperator = true;
                double exp = parsePower(); // right-associative
                return Math.pow(base, exp);
            }
            return base;
        }

        double parseUnary() {
            skipWhitespace();
            if (pos >= length) {
                throw new IllegalArgumentException("Unexpected end of expression");
            }
            char c = input.charAt(pos);
            if (c == '+') {
                pos++;
                return parseUnary();
            }
            if (c == '-' || c == '\u2212') {
                pos++;
                return -parseUnary();
            }
            return parsePrimary();
        }

        double parsePrimary() {
            skipWhitespace();
            if (pos >= length) {
                throw new IllegalArgumentException("Unexpected end of expression");
            }
            char c = input.charAt(pos);
            if (c == '(' || c == '[') {
                char close = (c == '(') ? ')' : ']';
                pos++;
                double val = parseExpression();
                skipWhitespace();
                if (pos >= length || input.charAt(pos) != close) {
                    throw new IllegalArgumentException("Missing closing bracket");
                }
                pos++;
                return val;
            }
            return parseNumber();
        }

        double parseNumber() {
            int start = pos;
            boolean hasDigit = false;
            boolean hasDot = false;
            double intPart = 0.0;
            double fracPart = 0.0;
            double fracScale = 1.0;

            while (pos < length) {
                char c = input.charAt(pos);
                if (c >= '0' && c <= '9') {
                    hasDigit = true;
                    int d = c - '0';
                    if (!hasDot) {
                        intPart = intPart * 10.0 + d;
                    } else {
                        fracScale *= 0.1;
                        fracPart += d * fracScale;
                    }
                    pos++;
                } else if (c == '.' && !hasDot) {
                    hasDot = true;
                    pos++;
                } else if (c == ',' && hasDigit && !hasDot && pos + 3 < length
                        && isDigit(input.charAt(pos + 1))
                        && isDigit(input.charAt(pos + 2))
                        && isDigit(input.charAt(pos + 3))) {
                    // Thousands separator (e.g., 1,234)
                    pos++;
                } else {
                    break;
                }
            }
            if (!hasDigit || pos == start) {
                throw new IllegalArgumentException("Expected number");
            }
            return intPart + fracPart;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
