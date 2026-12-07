package app.mobilemoe.chat.tools;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Safe arithmetic evaluator for the calculator tool: + - * / % ^ (and **), parentheses, unary
 * minus, constants (pi, e, tau) and common functions. No scripting engine, no reflection.
 * Pure Java.
 */
public final class Calculator {
    private Calculator() {}

    private static final int MAX_LENGTH = 500;
    private static final int MAX_DEPTH = 100;

    /** @throws IllegalArgumentException with a readable message when the expression cannot be evaluated */
    public static double eval(String expression) {
        if (expression == null || expression.trim().isEmpty()) throw new IllegalArgumentException("empty expression");
        if (expression.length() > MAX_LENGTH) throw new IllegalArgumentException("expression too long");
        Parser p = new Parser(normalize(expression));
        double v = p.expr(0);
        p.skipWs();
        if (p.pos < p.s.length()) {
            throw new IllegalArgumentException("unexpected '" + p.s.charAt(p.pos) + "' at position " + (p.pos + 1));
        }
        if (Double.isNaN(v)) throw new IllegalArgumentException("the result is not a real number");
        if (Double.isInfinite(v)) throw new IllegalArgumentException("the result is too large");
        return v;
    }

    /** Integers without decimals, other numbers with up to 12 significant digits. */
    public static String format(double v) {
        if (Double.isNaN(v)) return "NaN";
        if (Double.isInfinite(v)) return v > 0 ? "Infinity" : "-Infinity";
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        String s = new BigDecimal(v).round(new MathContext(12)).stripTrailingZeros().toPlainString();
        if (s.length() > 40) s = String.format(Locale.US, "%.10e", v);
        return s;
    }

    private static String normalize(String e) {
        String s = e.trim();
        while (s.endsWith("=")) s = s.substring(0, s.length() - 1).trim();
        return s.replace('\u00d7', '*').replace('\u00f7', '/').replace('\u2212', '-')
                .replace('\uff08', '(').replace('\uff09', ')').replace('\uff0c', ',')
                .replace("\u03c0", "pi");
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }

    private static final class Parser {
        final String s;
        int pos = 0;

        Parser(String s) { this.s = s; }

        void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        boolean eat(char c) {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == c) { pos++; return true; }
            return false;
        }

        static void check(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("expression is nested too deeply");
        }

        double expr(int depth) {
            check(depth);
            double v = term(depth);
            while (true) {
                if (eat('+')) v += term(depth);
                else if (eat('-')) v -= term(depth);
                else return v;
            }
        }

        double term(int depth) {
            double v = unary(depth);
            while (true) {
                if (eat('*')) {
                    v *= unary(depth);
                } else if (eat('/')) {
                    double d = unary(depth);
                    if (d == 0) throw new IllegalArgumentException("division by zero");
                    v /= d;
                } else if (eat('%')) {
                    double d = unary(depth);
                    if (d == 0) throw new IllegalArgumentException("division by zero");
                    v %= d;
                } else {
                    return v;
                }
            }
        }

        double unary(int depth) {
            check(depth);
            if (eat('-')) return -unary(depth + 1);
            if (eat('+')) return unary(depth + 1);
            return power(depth);
        }

        double power(int depth) {
            double base = primary(depth);
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '^') {
                pos++;
                return Math.pow(base, unary(depth + 1));
            }
            if (pos + 1 < s.length() && s.charAt(pos) == '*' && s.charAt(pos + 1) == '*') {
                pos += 2;
                return Math.pow(base, unary(depth + 1));
            }
            return base;
        }

        double primary(int depth) {
            check(depth);
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("unexpected end of expression");
            char c = s.charAt(pos);
            if (c == '(') {
                pos++;
                double v = expr(depth + 1);
                if (!eat(')')) throw new IllegalArgumentException("missing closing parenthesis");
                return v;
            }
            if (isDigit(c) || c == '.') return number();
            if (Character.isLetter(c)) return identifier(depth);
            throw new IllegalArgumentException("unexpected '" + c + "' at position " + (pos + 1));
        }

        double number() {
            int start = pos;
            while (pos < s.length() && (isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) pos++;
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                int save = pos;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                int digitsStart = pos;
                while (pos < s.length() && isDigit(s.charAt(pos))) pos++;
                if (digitsStart == pos) pos = save;
            }
            String t = s.substring(start, pos);
            try {
                return Double.parseDouble(t);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad number '" + t + "'");
            }
        }

        double identifier(int depth) {
            int start = pos;
            while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)) || s.charAt(pos) == '_')) pos++;
            String name = s.substring(start, pos).toLowerCase(Locale.ROOT);
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '(') {
                pos++;
                List<Double> args = new ArrayList<>();
                if (!eat(')')) {
                    while (true) {
                        args.add(expr(depth + 1));
                        if (eat(',')) continue;
                        if (eat(')')) break;
                        throw new IllegalArgumentException("missing closing parenthesis after the arguments of " + name);
                    }
                }
                return call(name, args);
            }
            switch (name) {
                case "pi": return Math.PI;
                case "e": return Math.E;
                case "tau": return 2 * Math.PI;
                default: throw new IllegalArgumentException("unknown name '" + name + "' (write multiplication explicitly, like 2*pi)");
            }
        }

        static void need(String n, List<Double> a, int k) {
            if (a.size() != k) throw new IllegalArgumentException(n + " needs " + k + " argument(s)");
        }

        static double positive(String n, double x) {
            if (x <= 0) throw new IllegalArgumentException(n + " needs a positive number");
            return x;
        }

        double call(String n, List<Double> a) {
            switch (n) {
                case "sqrt":
                    need(n, a, 1);
                    if (a.get(0) < 0) throw new IllegalArgumentException("sqrt of a negative number");
                    return Math.sqrt(a.get(0));
                case "cbrt": need(n, a, 1); return Math.cbrt(a.get(0));
                case "abs": need(n, a, 1); return Math.abs(a.get(0));
                case "sin": need(n, a, 1); return Math.sin(a.get(0));
                case "cos": need(n, a, 1); return Math.cos(a.get(0));
                case "tan": need(n, a, 1); return Math.tan(a.get(0));
                case "asin": need(n, a, 1); return Math.asin(a.get(0));
                case "acos": need(n, a, 1); return Math.acos(a.get(0));
                case "atan": need(n, a, 1); return Math.atan(a.get(0));
                case "atan2": need(n, a, 2); return Math.atan2(a.get(0), a.get(1));
                case "sinh": need(n, a, 1); return Math.sinh(a.get(0));
                case "cosh": need(n, a, 1); return Math.cosh(a.get(0));
                case "tanh": need(n, a, 1); return Math.tanh(a.get(0));
                case "log":
                case "log10": need(n, a, 1); return Math.log10(positive(n, a.get(0)));
                case "log2": need(n, a, 1); return Math.log(positive(n, a.get(0))) / Math.log(2);
                case "ln": need(n, a, 1); return Math.log(positive(n, a.get(0)));
                case "exp": need(n, a, 1); return Math.exp(a.get(0));
                case "floor": need(n, a, 1); return Math.floor(a.get(0));
                case "ceil": need(n, a, 1); return Math.ceil(a.get(0));
                case "trunc": need(n, a, 1); return a.get(0) < 0 ? Math.ceil(a.get(0)) : Math.floor(a.get(0));
                case "sign": need(n, a, 1); return Math.signum(a.get(0));
                case "round":
                    if (a.size() == 1) return Math.floor(a.get(0) + 0.5);
                    need(n, a, 2);
                    return new BigDecimal(a.get(0)).setScale((int) Math.max(-15, Math.min(15, a.get(1))),
                            java.math.RoundingMode.HALF_UP).doubleValue();
                case "min":
                case "max": {
                    if (a.size() < 2) throw new IllegalArgumentException(n + " needs at least 2 arguments");
                    double r = a.get(0);
                    for (double x : a) r = n.equals("min") ? Math.min(r, x) : Math.max(r, x);
                    return r;
                }
                case "pow": need(n, a, 2); return Math.pow(a.get(0), a.get(1));
                case "hypot": need(n, a, 2); return Math.hypot(a.get(0), a.get(1));
                case "mod":
                    need(n, a, 2);
                    if (a.get(1) == 0) throw new IllegalArgumentException("division by zero");
                    return a.get(0) % a.get(1);
                case "deg": need(n, a, 1); return Math.toDegrees(a.get(0));
                case "rad": need(n, a, 1); return Math.toRadians(a.get(0));
                case "fact":
                case "factorial": {
                    need(n, a, 1);
                    double x = a.get(0);
                    if (x < 0 || x != Math.rint(x) || x > 170) throw new IllegalArgumentException("factorial needs an integer from 0 to 170");
                    double r = 1;
                    for (int i = 2; i <= (int) x; i++) r *= i;
                    return r;
                }
                default:
                    throw new IllegalArgumentException("unknown function '" + n + "'");
            }
        }
    }
}
