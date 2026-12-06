package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Immutable, bounded numeric Molang subset with absence/coalescing. No reflection or host objects. */
public final class MolangProgram {
    private static final int MAX_SOURCE = 65_536;
    private static final int MAX_TOKENS = 8_192;
    private static final int MAX_TREE_DEPTH = 128;
    private static final Map<String, Integer> MATH = Map.ofEntries(
            Map.entry("abs", 1), Map.entry("sin", 1), Map.entry("cos", 1), Map.entry("tan", 1),
            Map.entry("asin", 1), Map.entry("acos", 1), Map.entry("atan", 1), Map.entry("atan2", 2),
            Map.entry("ceil", 1), Map.entry("floor", 1), Map.entry("round", 1), Map.entry("trunc", 1),
            Map.entry("sqrt", 1), Map.entry("pow", 2), Map.entry("exp", 1), Map.entry("ln", 1),
            Map.entry("min", 2), Map.entry("max", 2), Map.entry("clamp", 3), Map.entry("lerp", 3),
            Map.entry("mod", 2), Map.entry("sign", 1), Map.entry("hermite_blend", 1),
            Map.entry("hermite", 1), Map.entry("min_angle", 1), Map.entry("lerprotate", 3),
            Map.entry("random", 2), Map.entry("random_integer", 2), Map.entry("randomi", 2),
            Map.entry("die_roll", 3), Map.entry("die_roll_integer", 3), Map.entry("roll", 3), Map.entry("rolli", 3));
    private final Node root;

    private MolangProgram(Node root) { this.root = root; }
    public static MolangProgram compile(String source) {
        return compile(source,MAX_SOURCE,MAX_TOKENS);
    }
    static MolangProgram compile(String source,int sourceLimit,int tokenLimit) {
        return compile(source,sourceLimit,tokenLimit,MAX_TREE_DEPTH);
    }
    static MolangProgram compile(String source,int sourceLimit,int tokenLimit,int depthLimit) {
        Objects.requireNonNull(source);
        if (sourceLimit<1 || tokenLimit<1) throw new IllegalArgumentException("Molang limits must be positive");
        if (source.length()>sourceLimit) throw syntax("Source exceeds "+sourceLimit+" characters",0);
        if(depthLimit<1 || depthLimit>MAX_TREE_DEPTH) throw new IllegalArgumentException("Invalid parser depth limit");
        Node root=new Parser(source,tokenLimit,depthLimit).parse();
        if(root.height>depthLimit) throw syntax("Expression tree exceeds depth "+depthLimit,0);
        return new MolangProgram(root);
    }
    public double evaluate(MolangContext context) {
        Objects.requireNonNull(context);
        return root.run(new Evaluation(context));
    }
    public MolangValue evaluateValue(MolangContext context) {
        Objects.requireNonNull(context);
        return root.runNullable(new Evaluation(context));
    }
    private enum Flow { NONE, RETURN, BREAK, CONTINUE }
    private static final class Evaluation {
        final MolangContext context;
        final Map<String, MolangValue> temporary = new HashMap<>();
        Flow flow = Flow.NONE;
        Evaluation(MolangContext context) { this.context = context; }
    }
    @FunctionalInterface private interface Operation { double run(Evaluation evaluation); }
    @FunctionalInterface private interface NullableOperation { MolangValue run(Evaluation evaluation); }
    private record Node(int height, Operation operation, NullableOperation nullable, String writable) {
        double run(Evaluation evaluation) {
            if (nullable != null) {
                MolangValue value = runNullable(evaluation);
                return value.number();
            }
            ScriptBudget budget = evaluation.context.budget();
            budget.enter();
            try { return MolangContext.finite(operation.run(evaluation)); }
            finally { budget.leave(); }
        }
        MolangValue runNullable(Evaluation evaluation) {
            if (nullable == null) return MolangValue.number(run(evaluation));
            ScriptBudget budget = evaluation.context.budget();
            budget.enter();
            try {
                return Objects.requireNonNull(nullable.run(evaluation));
            } finally { budget.leave(); }
        }
    }
    private static Node node(Operation operation, Node... children) {
        return new Node(height(children), operation, null, null);
    }
    private static Node nullableNode(NullableOperation operation, Node... children) {
        return new Node(height(children), null, operation, null);
    }
    private static int height(Node... children) {
        int depth = 1;
        for (Node child : children) depth = Math.max(depth, child.height + 1);
        if (depth > MAX_TREE_DEPTH) throw syntax("Expression tree exceeds depth 128", 0);
        return depth;
    }
    private static MolangException syntax(String message, int position) {
        return new MolangException(MolangException.Reason.SYNTAX, message + " at character " + position);
    }
    private static MolangException unsupported(String message, int position) {
        return new MolangException(MolangException.Reason.UNSUPPORTED, message + " at character " + position);
    }
    private static boolean truth(double value) { return value != 0; }
    private static double bool(boolean value) { return value ? 1 : 0; }
    private static double math(String name, double[] a, Evaluation evaluation) {
        return switch (name) {
            case "abs" -> Math.abs(a[0]);
            case "sin" -> Math.sin(Math.toRadians(a[0]));
            case "cos" -> Math.cos(Math.toRadians(a[0]));
            case "tan" -> Math.tan(Math.toRadians(a[0]));
            // Inverse trigonometry returns RADIANS, matching the reference runtime:
            // `AdditionalMathBuiltins.acos/asin/atan/atan2` return `Math.acos(...)` etc. unmodified,
            // while only `sin`/`cos` are declared `*_DEGREES` (`MathDeclarations`). Converting here as
            // well scaled every result by 180/pi (57.2958x): an authored
            // `80*math.acos(cos)/math.pi` then produced ~1.2e3 instead of ~21, which drove
            // hand-written spring integrators far outside their designed range.
            case "asin" -> Math.asin(a[0]);
            case "acos" -> Math.acos(a[0]);
            case "atan" -> Math.atan(a[0]);
            case "atan2" -> Math.atan2(a[0], a[1]);
            case "ceil" -> Math.ceil(a[0]);
            case "floor" -> Math.floor(a[0]);
            case "round" -> Math.floor(a[0] + 0.5);
            case "trunc" -> a[0] < 0 ? Math.ceil(a[0]) : Math.floor(a[0]);
            case "sqrt" -> Math.sqrt(a[0]);
            case "pow" -> Math.pow(a[0], a[1]);
            case "exp" -> Math.exp(a[0]);
            case "ln" -> Math.log(a[0]);
            case "min" -> Math.min(a[0], a[1]);
            case "max" -> Math.max(a[0], a[1]);
            case "clamp" -> Math.max(a[1], Math.min(a[2], a[0]));
            case "lerp" -> a[0] + (a[1] - a[0]) * a[2];
            case "mod" -> a[1] == 0 ? 0 : a[0] % a[1];
            case "sign" -> Math.signum(a[0]);
            case "hermite_blend", "hermite" -> a[0] * a[0] * (3 - 2 * a[0]);
            case "min_angle" -> angle(a[0]);
            case "lerprotate" -> a[0] + angle(a[1] - a[0]) * a[2];
            case "random" -> evaluation.context.random(a[0], a[1]);
            case "random_integer", "randomi" -> evaluation.context.randomInteger(a[0], a[1]);
            case "die_roll", "roll" -> evaluation.context.roll(a[0], a[1], a[2], false);
            case "die_roll_integer", "rolli" -> evaluation.context.roll(a[0], a[1], a[2], true);
            default -> throw new AssertionError(name);
        };
    }
    private static double angle(double input) {
        double result = input % 360;
        return result >= 180 ? result - 360 : result < -180 ? result + 360 : result;
    }

    private static final class Parser {
        final String source;
        int cursor;
        int position;
        int tokens;
        int nesting;
        int loops;
        final int tokenLimit;
        final int depthLimit;
        String token;
        Parser(String source,int tokenLimit,int depthLimit) { this.source=source; this.tokenLimit=tokenLimit; this.depthLimit=depthLimit; next(); }
        Node parse() {
            Node root = sequence("");
            require("");
            return root;
        }
        Node sequence(String end) {
            List<Node> statements = new ArrayList<>();
            while (!token.equals(end)) {
                if (token.isEmpty()) throw syntax("Unterminated block", position);
                if (accept(";")) continue;
                Node statement = expression(0);
                statements.add(statement);
                if (!accept(";") && !token.equals(end)) throw syntax("Expected semicolon", position);
            }
            Node[] children = statements.toArray(Node[]::new);
            return nullableNode(e -> {
                MolangValue result = MolangValue.number(0);
                for (Node statement : children) {
                    result = statement.runNullable(e);
                    if (e.flow != Flow.NONE) break;
                }
                return result;
            }, children);
        }
        Node expression(int minimum) {
            if (++nesting > depthLimit) throw syntax("Parser nesting exceeds "+depthLimit, position);
            try {
                Node left = primary();
                while (true) {
                    if(token.equals(".")) {
                        next();
                        String field=token;
                        if(!isValidPropertyName(field)) throw syntax("Expected property name",position);
                        next(); Node owner=left;
                        left=nullableNode(e -> owner.runNullable(e).field(field),owner);
                        continue;
                    }
                    if (token.equals("?") && minimum <= 3) {
                        next();
                        Node condition = left;
                        Node yes = expression(0);
                        Node no = accept(":") ? expression(3) : nullableNode(e -> MolangValue.missing());
                        left = nullableNode(e -> truth(condition.run(e)) ? yes.runNullable(e) : no.runNullable(e), condition, yes, no);
                        continue;
                    }
                    int precedence = precedence(token);
                    if (precedence < minimum || precedence < 0) break;
                    String op = token;
                    next();
                    Node right = expression(op.equals("=") ? precedence : precedence + 1);
                    Node first = left;
                    if (op.equals("=")) {
                        String target = first.writable;
                        if (target == null) throw syntax("Assignment requires variable or temp", position);
                        left = nullableNode(e -> {
                            MolangValue value = right.runNullable(e);
                            if (target.startsWith("v.")) e.context.variable(target.substring(2), value);
                            else if(target.startsWith("c.")) e.context.contextVariable(target.substring(2),value);
                            else e.context.temporary(e.temporary,target.substring(2),value);
                            return value;
                        }, right);
                    } else if (op.equals("??")) {
                        left = nullableNode(e -> {
                            MolangValue value = first.runNullable(e);
                            return value == MolangValue.missing() ? right.runNullable(e) : value;
                        }, first, right);
                    } else if(List.of("==","!=","<","<=",">",">=","&&","||").contains(op)) {
                        left=nullableNode(e -> MolangValue.bool(compare(op,first,right,e)),first,right);
                    } else {
                        left = node(e -> binary(op, first, right, e), first, right);
                    }
                }
                return left;
            } finally { nesting--; }
        }
        Node primary() {
            if (accept("(")) {
                Node result = expression(0);
                require(")");
                return result;
            }
            if (accept("{")) {
                Node result = sequence("}");
                require("}");
                return result;
            }
            if (token.equals("-") || token.equals("+") || token.equals("!")) {
                String op = token;
                next();
                Node value = expression(10);
                if(op.equals("!")) return nullableNode(e -> MolangValue.bool(!value.runNullable(e).truth()),value);
                return node(e -> {
                    double number = value.run(e);
                    return op.equals("-") ? -number : op.equals("!") ? bool(!truth(number)) : number;
                }, value);
            }
            if (accept("return")) {
                Node value = token.equals(";") || token.equals("}") || token.isEmpty() ? node(e -> 0) : expression(0);
                return nullableNode(e -> { MolangValue result = value.runNullable(e); e.flow = Flow.RETURN; return result; }, value);
            }
            if (token.equals("break") || token.equals("continue")) {
                if (loops == 0) throw syntax("Loop control outside loop", position);
                Flow flow = token.equals("break") ? Flow.BREAK : Flow.CONTINUE;
                next();
                return node(e -> { e.flow = flow; return 0; });
            }
            if (token.isEmpty()) throw syntax("Expected expression", position);
            String name = token;
            if(name.charAt(0)=='\'' || name.charAt(0)=='"') {
                String text=name.substring(1,name.length()-1);
                next();
                return nullableNode(e -> MolangValue.text(text));
            }
            int start = position;
            next();
            if(name.equals("args")) {
                require("["); Node index=expression(0); require("]");
                return nullableNode(e -> e.context.parameter("arg"+Math.max(0,(int)index.run(e))),index);
            }
            if (Character.isDigit(name.charAt(0)) || name.charAt(0) == '.') {
                // Bedrock's inclusive range literal (`0..9`) only ever appears as the second argument
                // of `for_each`. It is reported as unsupported rather than as a malformed number so a
                // model author can tell the two apart; the reference runtime has no range token at
                // all (MolangLexerImpl token kinds carry DOT but no range operator).
                if (name.contains("..")) throw unsupported("Unsupported range literal: " + name + " (0..9 ranges are outside this subset)", start);
                try {
                    double number = Double.parseDouble(name);
                    if (!Double.isFinite(number)) throw syntax("Non-finite numeric literal", start);
                    return node(e -> number);
                } catch (NumberFormatException ex) { throw syntax("Invalid number", start); }
            }
            if (accept("(")) {
                if (name.equals("for_each")) {
                    // The reference runtime does register a `for_each` function
                    // (StandardBindings.FOR_EACH_FUNC, StandardBindings.java:53-68) but its iteration
                    // source is a Java `Iterable` reached through `args.getValue(ctx, 1)`, and its
                    // target is an `AssignableVariableExpression` (an lvalue, not a value). Nothing in
                    // that Molang dialect can produce an Iterable: the lexer has no range token and no
                    // array literal (MolangLexerImpl token kinds: DOT only), and no binding returns a
                    // collection, so the Bedrock form `for_each('v.x', 0..9, {...})` cannot even parse
                    // there — it degrades to the constant 0 of the parse-failure path
                    // (docs/architecture/animation/molang-runtime.md:106). Inventing range semantics
                    // would therefore add a loop the reference never executes, so this subset fails
                    // loud and points at `loop`.
                    throw unsupported("Unsupported statement: for_each (no iterable value exists in this subset; use loop(count, {...}))", start);
                }
                if (name.equals("loop")) {
                    Node count = expression(0);
                    require(",");
                    loops++;
                    Node body;
                    try { body = expression(0); } finally { loops--; }
                    require(")");
                    return nullableNode(e -> {
                        long times = (long) Math.max(0, Math.floor(count.run(e)));
                        MolangValue result = MolangValue.number(0);
                        for (long iteration = 0; iteration < times; iteration++) {
                            e.context.budget().step();
                            result = body.runNullable(e);
                            if (e.flow == Flow.RETURN) return result;
                            if (e.flow == Flow.BREAK) { e.flow = Flow.NONE; break; }
                            e.flow = Flow.NONE;
                        }
                        return result;
                    }, count, body);
                }
                List<Node> arguments = new ArrayList<>();
                if (!token.equals(")")) {
                    do {
                        if (arguments.size() == 64) throw unsupported("At most 64 function arguments", position);
                        arguments.add(expression(0));
                    } while (accept(","));
                }
                require(")");
                Node[] args = arguments.toArray(Node[]::new);
                if (name.startsWith("math.")) {
                    String function = name.substring(5);
                    Integer arity = MATH.get(function);
                    if (arity == null) throw unsupported("Unsupported math function: " + name, start);
                    if (arity != args.length) throw new MolangException(MolangException.Reason.ARITY, "Wrong arity: " + name);
                    return node(e -> math(function, arguments(args, e), e), args);
                }
                if (name.startsWith("query.") || name.startsWith("q.") || name.startsWith("ysm.") || name.startsWith("ctrl.") || name.startsWith("tlm.")) {
                    String binding=name.startsWith("q.")?"query."+name.substring(2):name;
                    MolangContext.checkArity(binding,args.length);
                    return nullableNode(e -> {
                        MolangValue suppressed=e.context.suppressedEffect(binding);
                        if(suppressed!=null) return suppressed;
                        List<MolangValue> values=new ArrayList<>();
                        if(binding.equals("ctrl.set_animation")) {
                            MolangValue first=args[0].runNullable(e);
                            if(!(first instanceof MolangValue.TextValue text)||text.value().isEmpty())return MolangValue.missing();
                            values.add(first);
                        }
                        int used=args.length;
                        if(binding.equals("ysm.first_order") || binding.equals("ysm.second_order")) {
                            if(args.length<2) throw new MolangException(MolangException.Reason.ARITY,"Expected key and input");
                            MolangValue key=args[0].runNullable(e);
                            if(!(key instanceof MolangValue.TextValue text) || text.value().isEmpty()) return MolangValue.number(0);
                            values.add(key); used=Math.min(used,binding.equals("ysm.first_order")?3:5);
                        }
                        for(int index=values.size();index<used;index++) values.add(args[index].runNullable(e));
                        return e.context.call(binding,values);
                    },args);
                }
                if (!name.startsWith("function.") && !name.startsWith("f.") && !name.startsWith("fn.")) {
                    throw unsupported("Unsupported function: " + name, start);
                }
                String function = name.substring(name.indexOf('.') + 1);
                return nullableNode(e -> {
                    MolangProgram program=name.startsWith("fn.")?e.context.findFunction(function):null;
                    // Optional fn.* calls with no registered implementation are absent values. Resolve
                    // that absence before evaluating arguments so their side effects cannot leak.
                    if(name.startsWith("fn.")&&program==null)return MolangValue.missing();
                    Map<String, MolangValue> parameters = new HashMap<>();
                    for (int i = 0; i < args.length; i++) parameters.put("arg" + i, args[i].runNullable(e));
                    if(program==null)program=e.context.function(function);
                    e.context.budget().enterFunction();
                    try { return program.evaluateValue(e.context.invocation(parameters)); }
                    finally { e.context.budget().leaveFunction(); }
                }, args);
            }
            if (name.equals("true")) return node(e -> 1);
            if (name.equals("false")) return node(e -> 0);
            // `this` is a reserved context value in Bedrock Molang, but the reference runtime only
            // reserves the *name*: `this` is in MolangNames.RESERVED_ROOTS (MolangNames.java:11, so it
            // cannot be used as a mod namespace) while PrimaryBinding registers no binding for it
            // (PrimaryBinding.java:31-44). An unresolved root identifier makes the reference parser
            // throw "Failed to get property: this" (MolangParserImpl.java:126-129), and the model-content
            // entry point turns any parse failure into the constant 0
            // (docs/architecture/animation/molang-runtime.md:106). So the authored value of `this` is
            // 0 in the reference too; this is a placeholder, not a context read, and `-this` is 0.
            if (name.equals("this")) return node(e -> 0);
            if (name.equals("math.pi")) return node(e -> Math.PI);
            if (name.equals("math.e")) return node(e -> Math.E);
            int dot = name.indexOf('.');
            if (dot <= 0 || dot == name.length() - 1) {
                throw unsupported("Unsupported name: " + name, start);
            }
            String namespace = name.substring(0, dot);
            String field = name.substring(dot + 1);
            return switch (namespace) {
                case "query", "q" -> nullableNode(e -> e.context.query(field));
                case "ysm", "ctrl", "tlm" -> nullableNode(e -> e.context.boundValue(namespace+"."+field));
                case "context", "c" -> new Node(1,null,e -> e.context.contextVariable(field),"c."+field);
                case "variable", "v" -> new Node(1, null, e -> e.context.variable(field), "v." + field);
                case "temp", "t" -> new Node(1, null, e -> MolangContext.lookup(e.temporary,field), "t." + field);
                default -> throw unsupported("Unsupported namespace: " + namespace, start);
            };
        }
        boolean accept(String expected) {
            if (!token.equals(expected)) return false;
            next();
            return true;
        }
        void require(String expected) {
            if (!accept(expected)) throw syntax("Expected '" + expected + "', found '" + token + "'", position);
        }
        void next() {
            while (true) {
                while (cursor < source.length() && Character.isWhitespace(source.charAt(cursor))) cursor++;
                if (source.startsWith("//", cursor)) {
                    while (cursor < source.length() && source.charAt(cursor) != '\n') cursor++;
                } else if (source.startsWith("/*", cursor)) {
                    int end = source.indexOf("*/", cursor + 2);
                    if (end < 0) throw syntax("Unterminated comment", cursor);
                    cursor = end + 2;
                } else break;
            }
            position = cursor;
            if (++tokens>tokenLimit) throw syntax("Token count exceeds "+tokenLimit,cursor);
            if (cursor == source.length()) { token = ""; return; }
            char c = source.charAt(cursor++);
            if(c=='\'' || c=='"') {
                while(cursor<source.length() && source.charAt(cursor)!=c) cursor++;
                if(cursor==source.length()) throw syntax("Unterminated string",position);
                cursor++;
                token=source.substring(position,cursor); return;
            }
            if(c=='.' && cursor<source.length() && (Character.isLetter(source.charAt(cursor)) || source.charAt(cursor)=='_')) { token="."; return; }
            if (Character.isDigit(c) || (c == '.' && cursor < source.length() && Character.isDigit(source.charAt(cursor)))) {
                while (cursor < source.length() && (Character.isDigit(source.charAt(cursor)) || source.charAt(cursor) == '.')) cursor++;
                if (cursor < source.length() && (source.charAt(cursor) == 'e' || source.charAt(cursor) == 'E')) {
                    cursor++;
                    if (cursor < source.length() && (source.charAt(cursor) == '+' || source.charAt(cursor) == '-')) cursor++;
                    while (cursor < source.length() && Character.isDigit(source.charAt(cursor))) cursor++;
                }
            } else if (Character.isLetter(c) || c == '_') {
                while (cursor < source.length()) {
                    char n = source.charAt(cursor);
                    if (!Character.isLetterOrDigit(n) && n != '_' && n != '.') break;
                    cursor++;
                }
            } else if ("+-*/%<>=!&|?:;,(){}[]".indexOf(c) >= 0) {
                if (cursor < source.length()) {
                    String pair = source.substring(position, cursor + 1);
                    if (List.of("==", "!=", "<=", ">=", "&&", "||", "??").contains(pair)) cursor++;
                    if (pair.equals("->")) throw unsupported("Unsupported operator: " + pair, position);
                }
            } else throw unsupported("Unsupported character: " + c, position);
            token = source.substring(position, cursor).toLowerCase(Locale.ROOT);
        }
    }
    private static boolean isValidPropertyName(String s) {
        if (s == null || s.isEmpty()) return false;
        char first = s.charAt(0);
        if (!((first >= 'a' && first <= 'z') || first == '_')) return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) return false;
        }
        return true;
    }
    private static double[] arguments(Node[] args, Evaluation e) {
        double[] values = new double[args.length];
        for (int i = 0; i < args.length; i++) values[i] = args[i].run(e);
        return values;
    }
    private static int precedence(String operator) {
        return switch (operator) {
            case "=" -> 1;
            case "??" -> 2;
            case "||" -> 4;
            case "&&" -> 5;
            case "==", "!=" -> 6;
            case "<", "<=", ">", ">=" -> 7;
            case "+", "-" -> 8;
            case "*", "/", "%" -> 9;
            default -> -1;
        };
    }
    private static boolean compare(String op,Node left,Node right,Evaluation e) {
        MolangValue a=left.runNullable(e);
        if(op.equals("&&")) return a.truth() && right.runNullable(e).truth();
        if(op.equals("||")) return a.truth() || right.runNullable(e).truth();
        MolangValue b=right.runNullable(e);
        boolean equal=a instanceof MolangValue.NumberValue || b instanceof MolangValue.NumberValue?a.number()==b.number():a.equals(b);
        return switch(op) {
            case "==" -> equal; case "!=" -> !equal;
            case "<" -> a.number()<b.number(); case "<=" -> a.number()<=b.number();
            case ">" -> a.number()>b.number(); case ">=" -> a.number()>=b.number();
            default -> throw new AssertionError(op);
        };
    }
    private static double binary(String op, Node left, Node right, Evaluation e) {
        double a = left.run(e);
        if (op.equals("&&")) return bool(truth(a) && truth(right.run(e)));
        if (op.equals("||")) return bool(truth(a) || truth(right.run(e)));
        double b = right.run(e);
        return switch (op) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> b == 0 ? 0 : a / b;
            case "%" -> b == 0 ? 0 : a % b;
            case "==" -> bool(a == b);
            case "!=" -> bool(a != b);
            case "<" -> bool(a < b);
            case "<=" -> bool(a <= b);
            case ">" -> bool(a > b);
            case ">=" -> bool(a >= b);
            default -> throw new AssertionError(op);
        };
    }
}
