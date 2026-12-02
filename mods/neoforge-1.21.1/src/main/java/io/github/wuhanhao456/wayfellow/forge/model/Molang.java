package io.github.wuhanhao456.wayfellow.forge.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A small Molang interpreter for Bedrock and YSM animation files.
 *
 * <p>Supported: numbers, string literals (compare by text), arithmetic, comparison, logical and
 * null-coalescing operators, the ternary and binary conditional, {@code math.*} functions (angles
 * in degrees like Bedrock), {@code query.*}/{@code q.*} and other namespaced queries through
 * {@link Scope}, {@code variable.*}/{@code v.*} and {@code temp.*}/{@code t.*} reads and writes,
 * statements separated by {@code ;}, {@code return}, and brace blocks. Loops and structs evaluate
 * to 0. Every expression is parsed once and evaluated many times; evaluation never throws.
 */
public final class Molang {
    private static final int MAX_SOURCE_LENGTH = 16_384;
    private static final int MAX_DEPTH = 96;

    private Molang() {
    }

    /** Values a running animation can read and write. Unknown names should return 0. */
    public interface Scope {
        double query(String name, double[] args);

        double variable(String name);

        void setVariable(String name, double value);
    }

    /** A parsed expression. */
    public interface Expr {
        double eval(Scope scope);

        default boolean isConstant() {
            return false;
        }
    }

    public static final Expr ZERO = constant(0);

    public static Expr constant(double value) {
        double safe = Double.isFinite(value) ? value : 0;
        return new Expr() {
            @Override
            public double eval(Scope scope) {
                return safe;
            }

            @Override
            public boolean isConstant() {
                return true;
            }

            @Override
            public String toString() {
                return Double.toString(safe);
            }
        };
    }

    /** Parses {@code source}; a source that cannot be parsed becomes the constant 0. */
    public static Expr parseOrZero(String source) {
        try {
            return parse(source);
        } catch (MolangException ignored) {
            return ZERO;
        }
    }

    public static Expr parse(String source) throws MolangException {
        if (source == null) return ZERO;
        if (source.length() > MAX_SOURCE_LENGTH) throw new MolangException("expression too long");
        String trimmed = source.trim();
        if (trimmed.isEmpty()) return ZERO;
        Parser parser = new Parser(tokenize(trimmed.toLowerCase(Locale.ROOT)));
        Expr expr = parser.program();
        if (!parser.atEnd()) throw new MolangException("unexpected '" + parser.peek().text + "'");
        return safe(expr);
    }

    private static Expr safe(Expr expr) {
        if (expr.isConstant()) return expr;
        return scope -> {
            try {
                double value = expr.eval(scope);
                return Double.isFinite(value) ? value : 0;
            } catch (RuntimeException | StackOverflowError ignored) {
                return 0;
            }
        };
    }

    public static final class MolangException extends Exception {
        public MolangException(String message) {
            super(message);
        }
    }

    // ---------------------------------------------------------------- tokenizer

    private enum Kind { NUMBER, STRING, NAME, OP, END }

    private record Token(Kind kind, String text, double number) {
    }

    private static List<Token> tokenize(String s) throws MolangException {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                int start = i;
                while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                if (i < s.length() && (s.charAt(i) == 'e') && i + 1 < s.length()
                    && (Character.isDigit(s.charAt(i + 1)) || ((s.charAt(i + 1) == '-' || s.charAt(i + 1) == '+')
                        && i + 2 < s.length() && Character.isDigit(s.charAt(i + 2))))) {
                    i += 2;
                    while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                }
                String text = s.substring(start, i);
                if (i < s.length() && s.charAt(i) == 'f') i++;
                try {
                    tokens.add(new Token(Kind.NUMBER, text, Double.parseDouble(text)));
                } catch (NumberFormatException error) {
                    throw new MolangException("bad number " + text);
                }
            } else if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < s.length()) {
                    char d = s.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '_' || d == '.') i++;
                    else break;
                }
                tokens.add(new Token(Kind.NAME, s.substring(start, i), 0));
            } else if (c == '\'' || c == '"') {
                int end = s.indexOf(c, i + 1);
                if (end < 0) throw new MolangException("unterminated string");
                tokens.add(new Token(Kind.STRING, s.substring(i + 1, end), 0));
                i = end + 1;
            } else {
                String two = i + 1 < s.length() ? s.substring(i, i + 2) : "";
                if (List.of("==", "!=", "<=", ">=", "&&", "||", "??", "->").contains(two)) {
                    tokens.add(new Token(Kind.OP, two, 0));
                    i += 2;
                } else if ("+-*/()<>!?:;=,{}[]".indexOf(c) >= 0) {
                    tokens.add(new Token(Kind.OP, String.valueOf(c), 0));
                    i++;
                } else {
                    throw new MolangException("unexpected character '" + c + "'");
                }
            }
        }
        tokens.add(new Token(Kind.END, "", 0));
        return tokens;
    }

    // ---------------------------------------------------------------- parser

    /** Marker for statements whose value is the program's result. */
    private record Return(Expr value) implements Expr {
        @Override
        public double eval(Scope scope) {
            return value.eval(scope);
        }
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int pos;
        private int depth;

        Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        Token peek() {
            return tokens.get(pos);
        }

        boolean atEnd() {
            return peek().kind == Kind.END;
        }

        boolean accept(String op) {
            Token token = peek();
            if (token.kind == Kind.OP && token.text.equals(op)) {
                pos++;
                return true;
            }
            return false;
        }

        void expect(String op) throws MolangException {
            if (!accept(op)) throw new MolangException("expected '" + op + "'");
        }

        Expr program() throws MolangException {
            List<Expr> statements = new ArrayList<>();
            boolean sawSemicolon = false;
            while (!atEnd() && !(peek().kind == Kind.OP && peek().text.equals("}"))) {
                statements.add(statement());
                if (accept(";")) {
                    sawSemicolon = true;
                    while (accept(";")) {
                        // tolerate empty statements
                    }
                } else {
                    break;
                }
            }
            if (statements.isEmpty()) return ZERO;
            if (statements.size() == 1 && !sawSemicolon) {
                Expr only = statements.get(0);
                return only instanceof Return r ? r.value : only;
            }
            Expr[] body = statements.toArray(Expr[]::new);
            return scope -> {
                for (Expr statement : body) {
                    if (statement instanceof Return r) return r.value.eval(scope);
                    statement.eval(scope);
                }
                return 0;
            };
        }

        Expr statement() throws MolangException {
            Token token = peek();
            if (token.kind == Kind.NAME && token.text.equals("return")) {
                pos++;
                return new Return(expression());
            }
            return expression();
        }

        Expr expression() throws MolangException {
            if (++depth > MAX_DEPTH) throw new MolangException("expression nested too deeply");
            try {
                return assignment();
            } finally {
                depth--;
            }
        }

        Expr assignment() throws MolangException {
            int start = pos;
            Token token = peek();
            if (token.kind == Kind.NAME && tokens.get(pos + 1).kind == Kind.OP && tokens.get(pos + 1).text.equals("=")) {
                String name = canonical(token.text);
                if (isWritable(name)) {
                    pos += 2;
                    Expr value = expression();
                    String key = variableKey(name);
                    return scope -> {
                        double v = value.eval(scope);
                        scope.setVariable(key, v);
                        return v;
                    };
                }
            }
            pos = start;
            return conditional();
        }

        Expr conditional() throws MolangException {
            Expr condition = coalesce();
            if (accept("?")) {
                Expr whenTrue = expression();
                Expr whenFalse = accept(":") ? expression() : ZERO;
                return scope -> condition.eval(scope) != 0 ? whenTrue.eval(scope) : whenFalse.eval(scope);
            }
            return condition;
        }

        Expr coalesce() throws MolangException {
            Expr left = or();
            while (accept("??")) {
                Expr first = left;
                Expr fallback = or();
                // Missing values read as 0 here, so ?? keeps the left side unless it is 0.
                left = scope -> {
                    double v = first.eval(scope);
                    return v != 0 ? v : fallback.eval(scope);
                };
            }
            return left;
        }

        Expr or() throws MolangException {
            Expr left = and();
            while (accept("||")) {
                Expr a = left;
                Expr b = and();
                left = scope -> (a.eval(scope) != 0 || b.eval(scope) != 0) ? 1 : 0;
            }
            return left;
        }

        Expr and() throws MolangException {
            Expr left = equality();
            while (accept("&&")) {
                Expr a = left;
                Expr b = equality();
                left = scope -> (a.eval(scope) != 0 && b.eval(scope) != 0) ? 1 : 0;
            }
            return left;
        }

        Expr equality() throws MolangException {
            Expr left = relational();
            while (true) {
                if (accept("==")) {
                    Expr a = left;
                    Expr b = relational();
                    left = scope -> Math.abs(a.eval(scope) - b.eval(scope)) < 1e-6 ? 1 : 0;
                } else if (accept("!=")) {
                    Expr a = left;
                    Expr b = relational();
                    left = scope -> Math.abs(a.eval(scope) - b.eval(scope)) >= 1e-6 ? 1 : 0;
                } else {
                    return left;
                }
            }
        }

        Expr relational() throws MolangException {
            Expr left = additive();
            while (true) {
                Expr a = left;
                if (accept("<")) {
                    Expr b = additive();
                    left = scope -> a.eval(scope) < b.eval(scope) ? 1 : 0;
                } else if (accept("<=")) {
                    Expr b = additive();
                    left = scope -> a.eval(scope) <= b.eval(scope) ? 1 : 0;
                } else if (accept(">")) {
                    Expr b = additive();
                    left = scope -> a.eval(scope) > b.eval(scope) ? 1 : 0;
                } else if (accept(">=")) {
                    Expr b = additive();
                    left = scope -> a.eval(scope) >= b.eval(scope) ? 1 : 0;
                } else {
                    return left;
                }
            }
        }

        Expr additive() throws MolangException {
            Expr left = multiplicative();
            while (true) {
                Expr a = left;
                if (accept("+")) {
                    Expr b = multiplicative();
                    left = fold(scope -> a.eval(scope) + b.eval(scope), a, b);
                } else if (accept("-")) {
                    Expr b = multiplicative();
                    left = fold(scope -> a.eval(scope) - b.eval(scope), a, b);
                } else {
                    return left;
                }
            }
        }

        Expr multiplicative() throws MolangException {
            Expr left = unary();
            while (true) {
                Expr a = left;
                if (accept("*")) {
                    Expr b = unary();
                    left = fold(scope -> a.eval(scope) * b.eval(scope), a, b);
                } else if (accept("/")) {
                    Expr b = unary();
                    left = fold(scope -> {
                        double d = b.eval(scope);
                        return d == 0 ? 0 : a.eval(scope) / d;
                    }, a, b);
                } else {
                    return left;
                }
            }
        }

        Expr unary() throws MolangException {
            if (accept("-")) {
                Expr inner = unary();
                return fold(scope -> -inner.eval(scope), inner);
            }
            if (accept("+")) return unary();
            if (accept("!")) {
                Expr inner = unary();
                return scope -> inner.eval(scope) == 0 ? 1 : 0;
            }
            return primary();
        }

        Expr primary() throws MolangException {
            Token token = peek();
            switch (token.kind) {
                case NUMBER -> {
                    pos++;
                    return constant(token.number);
                }
                case STRING -> {
                    pos++;
                    return constant(stringValue(token.text));
                }
                case NAME -> {
                    pos++;
                    return name(token.text);
                }
                case OP -> {
                    if (accept("(")) {
                        Expr inner = expression();
                        expect(")");
                        return inner;
                    }
                    if (accept("{")) {
                        if (++depth > MAX_DEPTH) throw new MolangException("block nested too deeply");
                        Expr block = program();
                        depth--;
                        expect("}");
                        return block;
                    }
                    throw new MolangException("unexpected '" + token.text + "'");
                }
                default -> throw new MolangException("unexpected end of expression");
            }
        }

        Expr name(String raw) throws MolangException {
            String name = canonical(raw);
            List<Expr> args = new ArrayList<>();
            boolean call = false;
            if (accept("(")) {
                call = true;
                if (!accept(")")) {
                    do {
                        args.add(expression());
                    } while (accept(","));
                    expect(")");
                }
            }
            // Array access and arrows (struct/entity references) are not supported; skip them.
            while (accept("[")) {
                expression();
                expect("]");
            }
            if (accept("->")) {
                Token next = peek();
                if (next.kind == Kind.NAME) {
                    pos++;
                    if (accept("(")) {
                        if (!accept(")")) {
                            do {
                                expression();
                            } while (accept(","));
                            expect(")");
                        }
                    }
                }
                return ZERO;
            }
            switch (name) {
                case "true":
                    return constant(1);
                case "false":
                    return constant(0);
                case "this":
                case "loop":
                case "for_each":
                case "break":
                case "continue":
                    return ZERO;
                default:
                    break;
            }
            Expr[] argv = args.toArray(Expr[]::new);
            if (name.startsWith("math.")) return MathFunctions.create(name.substring(5), argv);
            if (isWritable(name) && !call) {
                String key = variableKey(name);
                return scope -> scope.variable(key);
            }
            String query = name;
            return scope -> {
                double[] values = new double[argv.length];
                for (int i = 0; i < argv.length; i++) values[i] = argv[i].eval(scope);
                return scope.query(query, values);
            };
        }
    }

    private static Expr fold(Expr expr, Expr... parts) {
        for (Expr part : parts) {
            if (!part.isConstant()) return expr;
        }
        return constant(expr.eval(null));
    }

    /** Strings only ever compare with strings, so a stable hash keeps {@code 'a' == 'a'} working. */
    static double stringValue(String text) {
        return text.isEmpty() ? 0 : (text.hashCode() & 0x7fffffff) + 1.0;
    }

    static String canonical(String name) {
        int dot = name.indexOf('.');
        if (dot < 0) return name;
        String head = name.substring(0, dot);
        String tail = name.substring(dot);
        return switch (head) {
            case "q" -> "query" + tail;
            case "v" -> "variable" + tail;
            case "t" -> "temp" + tail;
            case "c" -> "context" + tail;
            default -> name;
        };
    }

    private static boolean isWritable(String canonicalName) {
        return canonicalName.startsWith("variable.") || canonicalName.startsWith("temp.");
    }

    private static String variableKey(String canonicalName) {
        return canonicalName;
    }

    // ---------------------------------------------------------------- math

    private static final class MathFunctions {
        private static final java.util.Random RANDOM = new java.util.Random();
        private static final java.util.Set<String> KNOWN = java.util.Set.of(
            "abs", "sin", "cos", "asin", "acos", "atan", "atan2", "ceil", "floor", "round", "trunc", "sqrt",
            "exp", "ln", "sign", "max", "min", "mod", "pow", "clamp", "lerp", "lerprotate", "min_angle",
            "hermite_blend", "random", "random_integer", "die_roll", "die_roll_integer"
        );

        static Expr create(String fn, Expr[] a) throws MolangException {
            switch (fn) {
                case "pi":
                    return constant(Math.PI);
                case "e":
                    return constant(Math.E);
                default:
                    break;
            }
            if (!KNOWN.contains(fn)) return ZERO;
            Expr x = arg(a, 0);
            Expr y = arg(a, 1);
            Expr z = arg(a, 2);
            Expr result = switch (fn) {
                case "abs" -> s -> Math.abs(x.eval(s));
                case "sin" -> s -> Math.sin(Math.toRadians(x.eval(s)));
                case "cos" -> s -> Math.cos(Math.toRadians(x.eval(s)));
                case "asin" -> s -> Math.toDegrees(Math.asin(x.eval(s)));
                case "acos" -> s -> Math.toDegrees(Math.acos(x.eval(s)));
                case "atan" -> s -> Math.toDegrees(Math.atan(x.eval(s)));
                case "atan2" -> s -> Math.toDegrees(Math.atan2(x.eval(s), y.eval(s)));
                case "ceil" -> s -> Math.ceil(x.eval(s));
                case "floor" -> s -> Math.floor(x.eval(s));
                case "round" -> s -> Math.round(x.eval(s));
                case "trunc" -> s -> (double) (long) x.eval(s);
                case "sqrt" -> s -> Math.sqrt(x.eval(s));
                case "exp" -> s -> Math.exp(x.eval(s));
                case "ln" -> s -> Math.log(x.eval(s));
                case "sign" -> s -> Math.signum(x.eval(s));
                case "max" -> s -> Math.max(x.eval(s), y.eval(s));
                case "min" -> s -> Math.min(x.eval(s), y.eval(s));
                case "mod" -> s -> {
                    double d = y.eval(s);
                    return d == 0 ? 0 : x.eval(s) % d;
                };
                case "pow" -> s -> Math.pow(x.eval(s), y.eval(s));
                case "clamp" -> s -> Math.max(y.eval(s), Math.min(z.eval(s), x.eval(s)));
                case "lerp" -> s -> {
                    double from = x.eval(s);
                    return from + (y.eval(s) - from) * z.eval(s);
                };
                case "lerprotate" -> s -> {
                    double from = wrapDegrees(x.eval(s));
                    double to = wrapDegrees(y.eval(s));
                    double delta = wrapDegrees(to - from);
                    return from + delta * z.eval(s);
                };
                case "min_angle" -> s -> wrapDegrees(x.eval(s));
                case "hermite_blend" -> s -> {
                    double t = x.eval(s);
                    return 3 * t * t - 2 * t * t * t;
                };
                case "random" -> s -> {
                    double low = x.eval(s);
                    return low + RANDOM.nextDouble() * (y.eval(s) - low);
                };
                case "random_integer" -> s -> {
                    long low = Math.round(x.eval(s));
                    long high = Math.round(y.eval(s));
                    return high <= low ? low : low + RANDOM.nextLong(high - low + 1);
                };
                case "die_roll" -> s -> {
                    int n = (int) Math.min(1024, Math.max(0, x.eval(s)));
                    double low = y.eval(s);
                    double high = z.eval(s);
                    double total = 0;
                    for (int i = 0; i < n; i++) total += low + RANDOM.nextDouble() * (high - low);
                    return total;
                };
                case "die_roll_integer" -> s -> {
                    int n = (int) Math.min(1024, Math.max(0, x.eval(s)));
                    long low = Math.round(y.eval(s));
                    long high = Math.round(z.eval(s));
                    double total = 0;
                    for (int i = 0; i < n; i++) total += high <= low ? low : low + RANDOM.nextLong(high - low + 1);
                    return total;
                };
                default -> s -> 0;
            };
            boolean deterministic = !fn.startsWith("random") && !fn.startsWith("die_roll");
            return deterministic ? fold(result, a) : result;
        }

        private static Expr arg(Expr[] args, int index) {
            return index < args.length ? args[index] : ZERO;
        }

        private static double wrapDegrees(double value) {
            double wrapped = value % 360.0;
            if (wrapped >= 180.0) wrapped -= 360.0;
            if (wrapped < -180.0) wrapped += 360.0;
            return wrapped;
        }
    }
}
