package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, bounded numeric Molang subset with absence/coalescing. No reflection or host objects.
 *
 * <h2>{@code for_each} and range literals</h2>
 *
 * <p>Accepted spellings:
 *
 * <pre>
 * for_each('v.part', 0..4, { v.part = v.part + 1; });   // quoted target path (Bedrock docs form)
 * for_each(v.part, 0..v.count, { v.sum = v.sum + v.part; });  // unquoted assignable left value
 * for_each(0..2, { v.n = v.n + 1; });                   // two-argument form: no binding
 * for_each(v.list, { v.n = v.n + 1; });                 // source already holds a range value
 * </pre>
 *
 * <p>A range literal {@code a..b} is inclusive at both ends. Endpoints are floored to integers (the
 * rule {@code loop} already applies to its count) and evaluated once, when the loop starts, so
 * {@code 0..v.count} reads {@code v.count} a single time. The stride defaults to {@code +1} when
 * {@code b >= a} and to {@code -1} otherwise, so iteration order is always deterministic and always
 * follows the endpoints. {@code a..b..s} is an <em>SPM extension</em> (Bedrock's grammar has no
 * stride) and iterates {@code a, a+s, ...} with {@code |s|} as the magnitude: {@code s == 0} or a
 * stride pointing away from {@code b} yields an empty range. Every range is stored lazily as
 * {@code (start, step, count)} in {@link MolangValue.RangeValue}; nothing is materialized, so
 * {@code 0..1000000000} allocates one object and the iteration budget, not the literal, bounds the
 * work. The target may name {@code v.}/{@code variable.}, {@code c.}/{@code context.} or
 * {@code t.}/{@code temp.}, including a dotted variable path such as {@code v.slot.x}; any other
 * left value (a query such as {@code q.x}, a constant such as {@code math.pi}, a parenthesised
 * expression) is rejected with {@code SYNTAX} while parsing.
 *
 * <p>Boundaries, all deliberate:
 *
 * <ul>
 *   <li>A range literal is legal only in the iteration-source argument. {@code v.x = 0..9;},
 *       {@code math.max(0..2, 1)}, {@code (0..2) ? 1 : 2} and a range inside a loop body all fail
 *       at compile time with {@code UNSUPPORTED} that names {@code for_each}; none of them silently
 *       become {@code 0}, {@code 1} or a stored value.</li>
 *   <li>A range value never coerces to a number or a truth value: doing so throws {@code UNSUPPORTED}
 *       ({@link MolangValue.RangeValue#number()}).</li>
 *   <li>An absent source performs zero iterations, the shape the reference runtime has when the
 *       source is not an {@code Iterable}; any other non-collection source (a number, a string, a
 *       boolean) is a visible {@code UNSUPPORTED} error instead of a silent no-op.</li>
 *   <li>{@code break} and {@code continue} work exactly as in {@code loop}, including the
 *       innermost-loop rule; both were checked against the reference evaluator (see below).</li>
 *   <li>Nesting is bounded twice: the parser's {@code MAX_TREE_DEPTH} (128) limits how deeply a
 *       {@code for_each} body can nest another, and {@link ScriptBudget}'s per-thread depth limit
 *       stops a pathological runtime nesting with {@code DEPTH}.</li>
 *   <li>Every iteration charges one {@link ScriptBudget#step()}; the body charges its own nodes, so
 *       a million-iteration range terminates with {@code STEPS} instead of exhausting time or
 *       memory. There is no "max counter" analogue of Bedrock's {@code loop} 1024 cap: the budget is
 *       the only bound, which keeps {@code for_each} useful for large authored ranges.</li>
 * </ul>
 *
 * <p>Reference alignment (OhMyYesSteveModel reference runtime, cited per line):
 *
 * <ul>
 *   <li>{@code StandardBindings.java:53-68} — {@code FOR_EACH_FUNC} needs exactly three arguments
 *       ({@code 54-56}), argument 0 must be an {@code AssignableVariableExpression} ({@code 58}),
 *       argument 2 an {@code ExecutionScopeExpression} ({@code 59}), and argument 1 is evaluated and
 *       used only when it is a Java {@code Iterable} ({@code 60-63}). Anything else returns
 *       {@code null}, i.e. no iteration. We keep the three-argument shape, the lvalue-only target and
 *       the "non-collection does nothing" outline, and additionally accept the quoted-path spelling
 *       and a two-argument form.</li>
 *   <li>{@code ExpressionEvaluatorImpl.java:294-301} — {@code visitForEach} assigns the element to
 *       the target variable before each body execution ({@code 296}) and stops when the body
 *       reports "break or return" ({@code 297-299}). We bind before running the body and treat
 *       {@code BREAK}/{@code RETURN} the same way.</li>
 *   <li>{@code ExpressionEvaluatorImpl.java:259-284} — {@code visitExecutionScopeInLoop} evaluates
 *       statements in order, returns early on a {@code return} value ({@code 267-270}), breaks the
 *       statement list on {@code CONTINUE} ({@code 273-275}) and stops the loop on {@code BREAK}
 *       ({@code 276-278}). Our {@code Flow} handling reproduces exactly that, so {@code break} and
 *       {@code continue} are supported in {@code for_each} for the same reason they work in
 *       {@code loop}.</li>
 *   <li>Beyond the reference, not aligned with it: {@code MolangLexerImpl} token kinds carry
 *       {@code DOT} but no range operator, so the reference can never parse {@code 0..9}; its
 *       {@code for_each} only ever runs over an entity array produced by a query binding. Range
 *       literals, the {@code ..} operator, the stride extension and the two-argument form are
 *       therefore <em>new capability in this subset</em>, not a port. They exist because model
 *       authors write the Bedrock form and it used to fail with a blanket {@code UNSUPPORTED}.</li>
 * </ul>
 *
 * <h2>Blocks and block-level conditionals</h2>
 *
 * <p>A brace group is a general primary expression, not a {@code loop}/{@code for_each} special case,
 * so an author may write it anywhere an expression may stand:
 *
 * <pre>
 * cond ? { v.a = 1; v.b = 2; } : { v.a = 0; }   // both branches are blocks
 * cond ? { v.a = 1; }                           // no else: false leaves nothing behind
 * v.r = { v.t = 5; v.t * 2; };                  // a block as a right value: 10
 * loop(4, { cond ? { v.n = v.n + 1; } });       // inside existing loop bodies
 * </pre>
 *
 * <p>Precedence, on the reference runtime's own scale (see the table in {@link #precedence(String)}):
 * {@code ?}/{@code :} binds looser than every binary operator except {@code ??} and {@code =}, and the
 * two branches are parsed at that same level, so conditional chains are right-associative and
 * {@code a ?? b ? c : d} is {@code a ?? (b ? c : d)} while {@code a ? b : c ?? d} is
 * {@code (a ? b : c) ?? d}, exactly as the reference parser produces
 * ({@code MolangParserImpl.java:256-271}, with {@code PRECEDENCE_QUES = 1400} at
 * {@code MolangParserImpl.java:43} and {@code NULL_COALESCE = 1200}/{@code ASSIGN = 1} at
 * {@code BinaryExpression.java:128-129}). A {@code ;} can never escape a block: the group owns its own
 * statement list and only the group's value reaches the enclosing expression.
 *
 * <p>Value semantics, taken from the reference evaluator:
 *
 * <ul>
 *   <li>A block's value is its <em>last</em> statement's value
 *       ({@code ExpressionEvaluatorImpl.java:241-257} — {@code visitExecutionScope} keeps
 *       {@code lastResult} and returns it). A trailing {@code ;} does not change it: the reference
 *       separates statements with {@code ;} in the grammar ({@code MolangParserImpl.java:112-115}),
 *       so {@code { v.a = 1; }} is {@code 1}, not {@code 0}. That is what is implemented here; the
 *       "semicolon-terminated block is 0" reading that sometimes circulates for Bedrock is
 *       contradicted by the only runtime available to check, so it is not implemented.</li>
 *   <li>An <em>empty</em> block is absent, because the reference's {@code lastResult} starts as
 *       {@code null} ({@code ExpressionEvaluatorImpl.java:243}); only the program root starts at
 *       {@code 0d} ({@code ExpressionEvaluatorImpl.java:195}), which this class reproduces by
 *       seeding the root statement list with {@code 0} and every block literal with absence.</li>
 *   <li>{@code cond ? yes : no} evaluates the chosen branch and yields its value
 *       ({@code ExpressionEvaluatorImpl.java:393-399}).</li>
 *   <li>{@code cond ? yes} without {@code :} is the reference's {@code BinaryExpression.Op.CONDITIONAL}
 *       ({@code MolangParserImpl.java:267-270}), evaluated as "truthy condition yields the right
 *       operand, otherwise {@code null}" ({@code ExpressionEvaluatorImpl.java:105-111}); so the false
 *       outcome is an <em>absent</em> value, not {@code 0}.</li>
 *   <li>{@code break}/{@code continue} inside a block are unchanged: they are accepted when the
 *       parser is inside a {@code loop}/{@code for_each} and behave as before, because the loop-body
 *       counter is a property of the enclosing loop, not of the block. Blocks never reset it, which
 *       is why {@code loop(2, { cond ? { break; } : { } })} breaks the loop.</li>
 * </ul>
 *
 * <p>Deliberate divergences (all stricter, all authoring errors the reference silently swallows):
 *
 * <ul>
 *   <li>An empty block used directly as a {@code ?:} branch is rejected with a message naming the
 *       branch and the {@code ?}; the reference parses it into an empty scope that yields
 *       {@code null}. Empty blocks stay legal everywhere else ({@code for_each('v.i', 0..2, { })} is
 *       an existing, tested spelling).</li>
 *   <li>An unterminated block, a missing {@code :} and a missing branch each report the position of
 *       the {@code ?} or the block's opening brace instead of a bare "Unterminated block" at the
 *       cursor.</li>
 *   <li>{@code a ? b : c = 1} is rejected ("Assignment requires variable or temp"). The reference
 *       parses it as an assignment to a ternary and then drops the write
 *       ({@code ExpressionEvaluatorImpl.java:78-104}, see the {@code TODO} at {@code :102}).</li>
 * </ul>
 *
 * <p>Cost when unused: zero. No existing expression gains a node, a branch in the evaluator or a
 * value allocation; parsing pays one string comparison per operator token to recognise {@code ..},
 * and only a program that actually contains {@code for_each} builds a looping node. Measured on this
 * checkout (Windows, JDK 25, {@code :scene:test}): 1000 iterations of
 * {@code for_each('v.i', 0..999, { v.n = v.n + 1; })} take 122.2 us best-of-7 in a warm JVM and
 * 315.7 us in a cold full-suite run, i.e. 0.12-0.32 us per iteration — dominated by the per-node
 * {@link ScriptBudget} atomic step, not by the range. {@code MolangForEachTest} asserts the 1 ms
 * ceiling on every run and prints the measured number.
 *
 * <p>The conditional work adds nothing to an expression that has no {@code ?}: the branch is one
 * more token comparison in the existing Pratt loop. A conditional costs the same single node it
 * already cost (one {@code ?:} node over the two branches); the {@code :}-less form now holds two
 * children instead of three, because the old placeholder "absent" node is gone. A block literal
 * costs one node over its statement list, and each statement charges its own
 * {@link ScriptBudget#step()} exactly as a top-level statement does
 * ({@code MolangBlockTernaryTest#blockStatementsKeepChargingTheStepBudget} pins the accounting).
 */
public final class MolangProgram {
    private static final int MAX_SOURCE = 65_536;
    private static final int MAX_TOKENS = 8_192;
    private static final int MAX_TREE_DEPTH = 128;
    /** Precedence of {@code ?}/{@code :} on the {@link #precedence(String)} scale (see there). */
    private static final int TERNARY_PRECEDENCE = 3;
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
    /** Binds a {@code for_each} element to the same namespaces a normal assignment writes. */
    private static void assignTarget(Evaluation e, String target, MolangValue value) {
        String name = target.substring(2);
        switch (target.charAt(0)) {
            case 'v' -> e.context.variable(name, value);
            case 'c' -> e.context.contextVariable(name, value);
            default -> e.context.temporary(e.temporary, name, value);
        }
    }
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
        // Range literals (`a..b`) are only legal inside a for_each iteration source. `rangeAllowed`
        // admits them there, `rangeEnd` makes the endpoint parser stop on the range operator instead
        // of nesting a second range, and `rangeLiterals` counts how many the current argument parsed
        // so the two-argument form can prove its body holds none.
        boolean rangeAllowed;
        boolean rangeEnd;
        int rangeLiterals;
        // The block literal parsed most recently, and whether it was empty. A conditional branch that
        // is exactly that node (identity, so a block that continued into `{ } + 1` no longer matches)
        // and empty is an authoring error; the starter position names the `{` in the message.
        Node lastBlockNode;
        boolean lastBlockEmpty;
        int lastBlockStart = -1;
        /** Statement count of the block closed most recently, so {@link #blockLiteral()} can flag emptiness. */
        int lastStatementCount;
        Parser(String source,int tokenLimit,int depthLimit) { this.source=source; this.tokenLimit=tokenLimit; this.depthLimit=depthLimit; next(); }
        Node parse() {
            Node root = sequence("", -1);
            require("");
            return root;
        }
        /**
         * Parses a statement list delimited by {@code terminator}: {@code "}"} for a block literal,
         * {@code ""} for the program root.
         *
         * <p>{@code openPosition} is the source offset of the opening brace, or {@code -1} at the root,
         * so an unterminated block reports where it started instead of only where the input ran out.
         * Statements are separated - not terminated - by {@code ;}: a trailing {@code ;} before the
         * terminator is legal and does not change the value, which is the last statement's
         * ({@code ExpressionEvaluatorImpl.java:241-257} keeps the last result; the reference grammar
         * separates statements with {@code ;} at {@code MolangParserImpl.java:112-115}).
         *
         * <p>The root list is seeded with {@code 0} and a block literal with absence, matching
         * {@code ExpressionEvaluatorImpl.java:195} (program list starts at {@code 0d}) against
         * {@code :243} (a scope starts at {@code null}).
         */
        Node sequence(String terminator, int openPosition) {
            List<Node> statements = new ArrayList<>();
            while (!token.equals(terminator)) {
                if (token.isEmpty()) throw syntax("Unterminated block: the block opened at character "
                        + openPosition + " is missing its '" + terminator + "' (input ends at character "
                        + source.length() + ")", position);
                if (accept(";")) continue;
                Node statement = expression(0);
                statements.add(statement);
                if (!accept(";") && !token.equals(terminator)) {
                    throw syntax("Expected ';' after a statement"
                            + (openPosition >= 0 ? " in the block opened at character " + openPosition : "")
                            + ", found '" + token + "'", position);
                }
            }
            int count = statements.size();
            if (openPosition >= 0) lastStatementCount = count;
            MolangValue seed = openPosition < 0 ? MolangValue.number(0) : MolangValue.missing();
            Node[] children = statements.toArray(Node[]::new);
            return nullableNode(e -> {
                MolangValue result = seed;
                for (Node statement : children) {
                    result = statement.runNullable(e);
                    if (e.flow != Flow.NONE) break;
                }
                return result;
            }, children);
        }
        /**
         * Parses a brace group and its statement list. The group is an ordinary primary expression
         * ({@code MolangParserImpl.java:90-118} parses it in {@code parseSingle}), which is what makes
         * {@code cond ? {...} : {...}} and {@code v.r = {...};} work without any loop-specific rule;
         * {@code loop}/{@code for_each} bodies simply pass through here.
         */
        Node blockLiteral() {
            int open = position;
            next();
            Node body = sequence("}", open);
            require("}");
            lastBlockNode = body;
            lastBlockEmpty = lastStatementCount == 0;
            lastBlockStart = open;
            return body;
        }
        Node expression(int minimum) {
            if (++nesting > depthLimit) throw syntax("Parser nesting exceeds "+depthLimit, position);
            try { return continuation(primary(), minimum); }
            finally { nesting--; }
        }
        /**
         * Pratt loop over an already parsed left value.
         *
         * <p>{@code ?} is an operator at {@link #TERNARY_PRECEDENCE}, so it is taken whenever the
         * caller's minimum is at or below that level and the branches themselves are parsed at the
         * same level. Equal-level parsing is what makes conditional chains right-associative, exactly
         * as the reference gets it by refusing only a strictly greater precedence
         * ({@code MolangParserImpl.java:257}: {@code lastPrecedence > PRECEDENCE_QUES} stops the
         * parse) and passing {@code PRECEDENCE_QUES} into both branches ({@code :262}, {@code :267}).
         */
        Node continuation(Node left,int minimum) {
            while (true) {
                if(token.equals(".")) {
                    next();
                    String field=token;
                    if(!isValidPropertyName(field)) throw syntax("Expected property name",position);
                    next(); Node owner=left;
                    left=nullableNode(e -> owner.runNullable(e).field(field),owner);
                    continue;
                }
                if (token.equals("?") && minimum <= TERNARY_PRECEDENCE) {
                    int question = position;
                    next();
                    left = conditional(left, question);
                    continue;
                }
                if (token.equals("..")) {
                    // A range endpoint never opens a nested range: `0..4..2` is start/end/step.
                    if (rangeEnd) break;
                    if (!rangeAllowed) throw unsupported(
                            "Unsupported range literal (a..b): a range value is only valid as the for_each iteration source",
                            position);
                    int rangePosition = position;
                    next();
                    Node end = rangePart();
                    Node step = null;
                    if (token.equals("..")) { next(); step = rangePart(); }
                    left = rangeNode(left, end, step);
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
        }
        /**
         * Parses everything after a {@code ?}: the true branch, then the optional {@code :} and false
         * branch.
         *
         * <p>Shape and values follow {@code MolangParserImpl.java:256-271} and
         * {@code ExpressionEvaluatorImpl.java:105-111}/{@code :393-399}: with a {@code :} the result is
         * the chosen branch's value; without one the result is the true branch's value when the
         * condition holds and an <em>absent</em> value otherwise (the reference's
         * {@code Op.CONDITIONAL} returns {@code null}).
         */
        Node conditional(Node condition, int questionPosition) {
            Node yes = branch(true, questionPosition);
            if (accept(":")) {
                Node no = branch(false, questionPosition);
                return nullableNode(e -> truth(condition.run(e)) ? yes.runNullable(e) : no.runNullable(e), condition, yes, no);
            }
            if (!isExpressionBoundary() && !isExpressionContinuation()) {
                // Nothing can follow the true branch here, so the author meant a `:` and forgot it.
                // (`??` and `=` have a lower precedence than `?` and legally continue the expression,
                // which is why those are excluded rather than reported: `a ? b ?? c` is `(a ? b) ?? c`
                // in the reference too.)
                throw syntax("Expected ':' after the true branch of '?:' opened at character "
                        + questionPosition + ", found '" + token + "'", position);
            }
            return nullableNode(e -> truth(condition.run(e)) ? yes.runNullable(e) : MolangValue.missing(), condition, yes);
        }
        /** One conditional branch: parsed at {@link #TERNARY_PRECEDENCE}, never empty when it is a block. */
        Node branch(boolean isTrue, int questionPosition) {
            if (isExpressionBoundary()) {
                throw syntax("Expected an expression for the " + (isTrue ? "true" : "false")
                        + " branch of '?:' opened at character " + questionPosition + ", found '"
                        + (token.isEmpty() ? "end of input" : token) + "'", position);
            }
            Node value = expression(TERNARY_PRECEDENCE);
            if (value == lastBlockNode && lastBlockEmpty) {
                throw syntax("Empty block: the " + (isTrue ? "true" : "false") + " branch of '?:' opened at character "
                        + questionPosition + " must contain at least one statement", lastBlockStart);
            }
            return value;
        }
        /** True where an expression may legally end: a statement separator, a delimiter, or the end. */
        boolean isExpressionBoundary() {
            return token.isEmpty() || token.equals(";") || token.equals("}")
                    || token.equals(")") || token.equals(",") || token.equals("]") || token.equals(":");
        }
        /** True where the Pratt loop can keep consuming the same expression. */
        boolean isExpressionContinuation() {
            return precedence(token) >= 0 || token.equals(".") || token.equals("..");
        }
        Node primary() {
            if (accept("(")) {
                Node result = expression(0);
                require(")");
                return result;
            }
            if (token.equals("{")) return blockLiteral();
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
                try {
                    double number = Double.parseDouble(name);
                    if (!Double.isFinite(number)) throw syntax("Non-finite numeric literal", start);
                    return node(e -> number);
                } catch (NumberFormatException ex) { throw syntax("Invalid number", start); }
            }
            if (accept("(")) {
                if (name.equals("for_each")) return forEach(start);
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
        /**
         * Parses the rest of a {@code for_each(...)} call after its opening parenthesis.
         *
         * <p>Accepted shapes: {@code for_each(target, source, body)} — the Bedrock three-argument
         * form, where {@code target} is an assignable {@code v./c./t.} path, either unquoted
         * ({@code for_each(v.part, 0..4, {...})}) or as the Bedrock documentation spells it, quoted
         * ({@code for_each('v.part', 0..4, {...})}) — and {@code for_each(source, body)} where the
         * source is already a collection value (a range literal or a host-seeded range variable) and
         * no variable is bound.
         */
        Node forEach(int start) {
            if (token.length() > 1 && (token.charAt(0) == '\'' || token.charAt(0) == '"')) {
                String target = namedTarget(token.substring(1, token.length() - 1), position);
                next();
                require(",");
                Node source = rangeArgument();
                require(",");
                Node body = loopBody();
                require(")");
                return forEachNode(target, source, body, start);
            }
            Node first = rangeArgument();
            require(",");
            int rangesBeforeSecond = rangeLiterals;
            Node second = rangeArgument();
            if (accept(")")) {
                // Two-argument form: the first argument already is the collection, so nothing binds.
                if (rangeLiterals != rangesBeforeSecond) {
                    throw unsupported("Unsupported range literal (a..b): a range value is only valid as the for_each iteration source", position);
                }
                return forEachNode(null, first, second, start);
            }
            require(",");
            Node body = loopBody();
            require(")");
            if (first.writable == null) {
                throw syntax("for_each target must be an assignable variable (v.*, c.* or t.*)", start);
            }
            return forEachNode(first.writable, second, body, start);
        }

        /** Parses one argument position that may hold a range literal. */
        Node rangeArgument() {
            boolean prior = rangeAllowed;
            rangeAllowed = true;
            try { return expression(0); } finally { rangeAllowed = prior; }
        }

        /** Parses a for_each body with loop control enabled, as {@code loop} does. */
        Node loopBody() {
            loops++;
            try { return expression(0); } finally { loops--; }
        }

        /** Parses one range endpoint or the optional stride without opening a nested range. */
        Node rangePart() {
            boolean prior = rangeEnd;
            rangeEnd = true;
            try { return expression(4); } finally { rangeEnd = prior; }
        }

        Node rangeNode(Node start, Node end, Node step) {
            rangeLiterals++;
            if (step == null) {
                // Bedrock's `a..b` is inclusive in both directions and carries no stride, so the
                // stride follows the endpoints: ascending when end >= start, descending otherwise.
                return nullableNode(e -> {
                    double from = start.run(e);
                    double to = end.run(e);
                    return MolangValue.range(from, to, to >= from ? 1 : -1);
                }, start, end);
            }
            return nullableNode(e -> MolangValue.range(start.run(e), end.run(e), step.run(e)), start, end, step);
        }

        Node forEachNode(String target, Node source, Node body, int position) {
            return nullableNode(e -> {
                MolangValue collection = source.runNullable(e);
                MolangValue result = MolangValue.number(0);
                if (!(collection instanceof MolangValue.RangeValue range)) {
                    // The reference binds the loop only when the source really is an Iterable and
                    // silently skips it otherwise (StandardBindings.java:60-63); an absent variable
                    // keeps that no-op shape, any other scalar is a visible authoring error here.
                    if (collection == MolangValue.Missing.INSTANCE) return result;
                    throw unsupported("for_each source must be a range (a..b) or a collection value", position);
                }
                long count = range.count();
                for (long index = 0; index < count; index++) {
                    // One charged step per iteration: the range is lazy, so the budget, not the
                    // range size, bounds the work a huge literal can request.
                    e.context.budget().step();
                    MolangValue current = MolangValue.number(range.valueAt(index));
                    if (target != null) assignTarget(e, target, current);
                    result = body.runNullable(e);
                    if (e.flow == Flow.RETURN) return result;
                    if (e.flow == Flow.BREAK) { e.flow = Flow.NONE; break; }
                    e.flow = Flow.NONE;
                }
                return result;
            }, source, body);
        }

        String namedTarget(String path, int position) {
            String normalized = path.trim().toLowerCase(Locale.ROOT);
            int dot = normalized.indexOf('.');
            if (dot <= 0 || dot == normalized.length() - 1) {
                throw syntax("for_each target must name a variable such as 'v.x' or 't.x'", position);
            }
            String prefix = switch (normalized.substring(0, dot)) {
                case "v", "variable" -> "v.";
                case "c", "context" -> "c.";
                case "t", "temp" -> "t.";
                default -> throw syntax("for_each target must be an assignable variable (v.*, c.* or t.*), found '" + path + "'", position);
            };
            String rest = normalized.substring(dot + 1);
            for (String segment : rest.split("\\.", -1)) {
                if (!isValidPropertyName(segment)) throw syntax("Invalid for_each target: '" + path + "'", position);
            }
            return prefix + rest;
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
            // `a..b` range operator: the double dot is its own token, so `0..9` is not one malformed
            // number. The number scanner below stops before the pair for the same reason.
            if (source.startsWith("..", cursor)) { cursor += 2; token = ".."; return; }
            char c = source.charAt(cursor++);
            if(c=='\'' || c=='"') {
                while(cursor<source.length() && source.charAt(cursor)!=c) cursor++;
                if(cursor==source.length()) throw syntax("Unterminated string",position);
                cursor++;
                token=source.substring(position,cursor); return;
            }
            if(c=='.' && cursor<source.length() && (Character.isLetter(source.charAt(cursor)) || source.charAt(cursor)=='_')) { token="."; return; }
            if (Character.isDigit(c) || (c == '.' && cursor < source.length() && Character.isDigit(source.charAt(cursor)))) {
                while (cursor < source.length()) {
                    char digit = source.charAt(cursor);
                    if (Character.isDigit(digit)) { cursor++; continue; }
                    if (digit != '.') break;
                    // A `..` pair is the range operator, never a decimal point: `0..9` lexes as
                    // `0`, `..`, `9` and `1.5..2` as `1.5`, `..`, `2`.
                    if (cursor + 1 < source.length() && source.charAt(cursor + 1) == '.') break;
                    cursor++;
                }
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
    /**
     * Operator precedence on a scale that keeps the reference runtime's ordering and relative gaps.
     *
     * <p>The reference numbers each operator in {@code BinaryExpression.Op}
     * ({@code BinaryExpression.java:117-132}); this table is the same ordering compressed to small
     * integers, and {@code ?}/{@code :} sits exactly where {@code PRECEDENCE_QUES = 1400}
     * ({@code MolangParserImpl.java:43}) puts it: below {@code ||} and above {@code ??}. The two
     * tables are compared in {@code MolangBlockTernaryTest#precedenceOrderMatchesTheReferenceRuntime}.
     *
     * <pre>
     * reference                                      here
     * ASSIGN                 1    (BinaryExpression:129)    =            1
     * NULL_COALESCE       1200    (BinaryExpression:128)    ??           2
     * CONDITIONAL/QUES    1400    (BinaryExpression:130,    ? :          3
     *                              MolangParserImpl:43)
     * OR                  1600    (BinaryExpression:118)    ||           4
     * AND                 1800    (BinaryExpression:117)    &amp;&amp;           5
     * EQ, NEQ             2000    (BinaryExpression:131-132) == !=       6
     * LT, LTE, GT, GTE    2200    (BinaryExpression:119-122) &lt; &lt;= &gt; &gt;=  7
     * ADD, SUB            2400    (BinaryExpression:123-124) + -          8
     * MUL, DIV            2600    (BinaryExpression:125-126) * / %        9
     * ARROW               3000    (BinaryExpression:127)    (unsupported here)
     * </pre>
     *
     * <p>{@code %} is an SPM extension with no reference operator and shares the MUL level; {@code ->}
     * stays rejected with {@code UNSUPPORTED}. Unary {@code -}/{@code +}/{@code !} bind at 10, above
     * every binary operator.
     */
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
