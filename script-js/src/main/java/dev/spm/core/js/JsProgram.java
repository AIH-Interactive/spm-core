package dev.spm.core.js;

import dev.spm.core.api.CancellationToken;
import java.util.*;

/**
 * Interpreted, capability-only subset of JavaScript. No host object property inspection.
 * Each evaluation returns a new global snapshot. Host operations must target a staged frame.
 */
public final class JsProgram {
    public interface Handle {}
    @FunctionalInterface public interface Host {
        Object call(Handle receiver,String method,List<Object> arguments);
    }
    private interface Statement { void run(Frame frame); }
    private interface Expression { Object get(Frame frame); }
    private record Function(List<String> args, Statement body) {}
    private enum Special { UNDEFINED, MATH }
    private final Map<String,Function> functions=new HashMap<>();
    private final List<Statement> top=new ArrayList<>();
    private final List<String> tokens=new ArrayList<>();
    private int cursor,depth;
    private final BitSet newlines=new BitSet();

    public JsProgram(String source) {
        if (source.length()>262144) throw bad("Source limit");
        tokenize(source);
        while (cursor<tokens.size()) {
            if (!take("function")) { top.add(statement()); continue; }
            String name=identifier();
            require("(");
            var args=new ArrayList<String>();
            if (!take(")")) {
                do { args.add(identifier()); } while (take(","));
                require(")");
            }
            if (functions.put(name,new Function(List.copyOf(args),statement()))!=null) throw bad("Duplicate function");
        }
        tokens.clear();
    }

    public Map<String,Object> evaluate(Map<String,Object> state,Host host,List<Handle> args,
                                       List<String> callbacks,CancellationToken token) {
        var f=new Frame(state,host,token);
        if (state==null) for (var statement:top) statement.run(f);
        for (var name:callbacks) {
            var fn=functions.get(name);
            if (fn!=null) f.invoke(fn,new ArrayList<>(args));
        }
        token.check();
        // Count unique reachable values before publishing the next persistent snapshot.
        var seen=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
        var work=new ArrayDeque<Object>(f.globals.values());
        int remaining=1<<20;
        while (!work.isEmpty()) {
            token.check();
            Object value=work.removeLast();
            if (!seen.add(value)) continue;
            remaining-=48;
            if (value instanceof String text) remaining-=text.length()*2;
            if (value instanceof Sequence array) {
                remaining-=array.values.size()*8;
                work.addAll(array.values);
            }
            if (remaining<0) throw bad("Script state limit");
        }
        return Map.copyOf(f.globals);
    }

    private static final class Frame {
        final Map<String,Object> globals=new HashMap<>();
        Map<String,Object> locals=globals;
        int gas=50000,stack;
        final CancellationToken token;
        final Host host;

        Frame(Map<String,Object> state,Host host,CancellationToken token) {
            this.host=host;
            this.token=token;
            if (state!=null) globals.putAll(state);
        }
        void step() {
            if (--gas<0) throw bad("Script step limit");
            if ((gas&127)==0) token.check();
        }
        Object read(String name) {
            step();
            if (locals.containsKey(name)) return locals.get(name);
            if (globals.containsKey(name)) return globals.get(name);
            throw bad("Unknown variable "+name);
        }
        Object invoke(Function fn,List<Object> args) {
            step();
            if (++stack>24) throw bad("Call depth limit");
            var outer=locals;
            locals=new HashMap<>();
            try {
                for (int i=0;i<fn.args.size();i++)
                    locals.put(fn.args.get(i),i<args.size()?args.get(i):Special.UNDEFINED);
                fn.body.run(this);
                return Special.UNDEFINED;
            } catch (Returned result) {
                return result.value;
            } finally { locals=outer; stack--; }
        }
    }

    private static final class Returned extends RuntimeException {
        private static final long serialVersionUID=1L;
        final transient Object value;
        Returned(Object value) { super(null,null,false,false); this.value=value; }
    }
    private static IllegalArgumentException bad(String reason) { return new IllegalArgumentException(reason); }

    private void tokenize(String s) {
        int n=s.length();
        for (int i=0;i<n;) {
            if (tokens.size()>=32768) throw bad("Token limit");
            char c=s.charAt(i);
            if (Character.isWhitespace(c)) {
                if (c==10 || c==13) newlines.set(tokens.size());
                i++;continue;
            }
            if (s.startsWith("//",i)) {
                int end=s.indexOf('\n',i+2); newlines.set(tokens.size()); i=end<0?n:end+1; continue;
            }
            if (s.startsWith("/*",i)) {
                int end=s.indexOf("*/",i+2);
                if (end<0) throw bad("Unclosed comment");
                i=end+2; continue;
            }
            int start=i++;
            if (c=='\'' || c=='"') {
                var value=new StringBuilder("\"");
                while (i<n && s.charAt(i)!=c) {
                    char ch=s.charAt(i++);
                    if (ch=='\\') {
                        if (i==n) throw bad("Escape");
                        ch=s.charAt(i++);
                        if (ch=='n') ch='\n';
                        else if (ch=='t') ch='\t';
                        else if (ch!='\\' && ch!='\'' && ch!='"') throw bad("Unsupported escape");
                    }
                    value.append(ch);
                }
                if (i==n || value.length()>4097) throw bad("String limit");
                i++;
                tokens.add(value.toString());
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                while (i<n && Character.isJavaIdentifierPart(s.charAt(i))) i++;
                if (i-start>256) throw bad("Identifier limit");
            } else if (Character.isDigit(c) || c=='.' && i<n && Character.isDigit(s.charAt(i))) {
                while (i<n && (Character.isDigit(s.charAt(i)) || s.charAt(i)=='.')) i++;
                if (i<n && (s.charAt(i)=='e'||s.charAt(i)=='E')) {
                    i++;
                    if(i<n && (s.charAt(i)=='-'||s.charAt(i)=='+')) i++;
                    while (i<n && Character.isDigit(s.charAt(i))) i++;
                }
                if (i-start>64) throw bad("Number limit");
            } else {
                for (String op:List.of("===","!==","==","!=","<=",">=","&&","||","++","--","+=","-=","*=","/="))
                    if (s.startsWith(op,start)) {i=start+op.length();break;}
            }
            tokens.add(s.substring(start,i));
        }
    }
    private String peek() { return cursor<tokens.size()?tokens.get(cursor):""; }
    private boolean take(String value) {
        if (!peek().equals(value)) return false;
        cursor++;
        return true;
    }
    private void require(String value) { if (!take(value)) throw bad("Expected "+value+" at token "+cursor); }
    private String identifier() {
        String name=peek();
        if (name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) throw bad("Expected identifier at "+cursor);
        cursor++;
        return name;
    }
    private void enter() { if (++depth>48) throw bad("Syntax depth"); }
    private void terminator() {
        if (!take(";") && !newlines.get(cursor) && !peek().isEmpty() && !peek().equals("}")) throw bad("Expected semicolon at "+cursor);
    }
    private Statement statement() {
        enter();
        try { return parseStatement(); } finally { depth--; }
    }
    private Statement parseStatement() {
        if (take(";")) return f->f.step();
        if (take("{")) {
            var statements=new ArrayList<Statement>();
            while (!take("}")) statements.add(statement());
            return f->{f.step();for(var child:statements) child.run(f);};
        }
        if (take("if")) {
            require("("); var test=expr(0); require(")");
            var yes=statement();
            var no=take("else")?statement():null;
            return f->{f.step();if(truth(test.get(f)))yes.run(f);else if(no!=null)no.run(f);};
        }
        if (take("switch")) {
            require("(");var selector=expr(0);require(")");require("{");
            var labels=new ArrayList<Expression>();
            var branches=new ArrayList<List<Statement>>();
            var stops=new BitSet();
            int fallback=-1;
            while (!take("}")) {
                if (take("case")) labels.add(expr(0));
                else {
                    require("default");
                    if (fallback>=0) throw bad("Duplicate default");
                    fallback=labels.size();
                    labels.add(null);
                }
                require(":");
                var statements=new ArrayList<Statement>();
                while(!List.of("case","default","}").contains(peek())) {
                    if(take("break")) {terminator();stops.set(branches.size());break;}
                    statements.add(statement());
                }
                branches.add(statements);
            }
            int otherwise=fallback;
            return f->{
                Object key=selector.get(f);
                int index=otherwise;
                for(int i=0;i<labels.size();i++) {
                    f.step();
                    if(labels.get(i)!=null && (boolean)apply("===",key,labels.get(i).get(f))) {index=i;break;}
                }
                for(int i=index;i>=0 && i<branches.size();i++) {
                    f.step();
                    for(var child:branches.get(i)) child.run(f);
                    if(stops.get(i)) break;
                }
            };
        }
        if (take("for")) {
            require("(");
            boolean scoped=peek().equals("let") || peek().equals("const");
            String binding=scoped && cursor+1<tokens.size()?tokens.get(cursor+1):null;
            if (cursor+2<tokens.size() && (scoped || peek().equals("var"))
                    && tokens.get(cursor+2).equals("in")) {
                cursor++;
                String name=identifier();
                require("in");
                var array=expr(0);
                require(")");
                var body=statement();
                return f->{
                    if (!(array.get(f) instanceof Sequence seq)) throw bad("Expected array");
                    Object old=f.locals.get(name);
                    try {
                        for (int i=0;i<seq.values.size();i++) {
                            f.step();
                            f.locals.put(name,(double)i);
                            body.run(f);
                        }
                    } finally {
                        if(scoped) {if(old==null)f.locals.remove(name);else f.locals.put(name,old);}
                    }
                };
            }
            var init=statement();
            Expression test=peek().equals(";")?f->true:expr(0);
            require(";");
            Statement update=peek().equals(")")?f->f.step():simple(false);
            require(")");
            var body=statement();
            return f->{
                Object old=binding==null?null:f.locals.get(binding);
                try {
                    init.run(f);
                    while (truth(test.get(f))) { f.step();body.run(f);update.run(f); }
                } finally {
                    if (binding!=null) {
                        if (old==null) f.locals.remove(binding);
                        else f.locals.put(binding,old);
                    }
                }
            };
        }
        if (take("while")) {
            require("("); var test=expr(0); require(")");
            var body=statement();
            return f->{while(truth(test.get(f))) {f.step();body.run(f);}};
        }
        if (take("return")) {
            Expression result=peek().equals(";")||peek().equals("}")? f->Special.UNDEFINED:expr(0);
            terminator();
            return f->{throw new Returned(result.get(f));};
        }
        if (take("throw")) {
            var value=expr(0);
            terminator();
            return f->{value.get(f);throw bad("Script exception");};
        }
        if (take("var")||take("let")||take("const")) {
            var declarations=new ArrayList<Statement>();
            do {
                String name=identifier();
                Expression value=take("=")?expr(0):f->Special.UNDEFINED;
                declarations.add(f->{f.step();f.locals.put(name,value.get(f));});
            } while (take(","));
            terminator();
            return f->{for(var declaration:declarations)declaration.run(f);};
        }
        return simple(true);
    }

    private Statement simple(boolean terminated) {
        if (cursor+1<tokens.size() && List.of("=","+=","-=","*=","/=","++","--").contains(tokens.get(cursor+1))) {
            String name=identifier(), op=tokens.get(cursor++);
            Expression rhs=op.equals("++")||op.equals("--")?f->1d:expr(0);
            if (terminated) terminator();
            return f->{
                f.step();
                var target=f.locals.containsKey(name)?f.locals:f.globals;
                if (!target.containsKey(name) && (!op.equals("=") || target.size()>=4096)) throw bad("Undeclared assignment");
                Object v=op.equals("=")?rhs.get(f):apply(op.substring(0,1),f.read(name),rhs.get(f));
                target.put(name,v);
            };
        }
        var e=expr(0);
        if (terminated) terminator();
        return f->{f.step();e.get(f);};
    }

    private static final List<List<String>> OPS=List.of(List.of("||"),List.of("&&"),
            List.of("|"),List.of("&"),List.of("==","!=","===","!=="),List.of("<","<=",">",">="),List.of("+","-"),List.of("*","/","%"));
    private Expression expr(int min) {
        enter();
        try {
            Expression left=primary();
            int count=0;
            while (true) {
                int rank=min;
                while(rank<OPS.size() && !OPS.get(rank).contains(peek()))rank++;
                if (rank==OPS.size()) break;
                if (++count>48) throw bad("Expression chain limit");
                String op=tokens.get(cursor++);
                var a=left;
                var b=expr(rank+1);
                left=f->{
                    f.step();
                    Object x=a.get(f);
                    if (op.equals("&&")) return truth(x)?b.get(f):x;
                    if (op.equals("||")) return truth(x)?x:b.get(f);
                    return apply(op,x,b.get(f));
                };
            }
            if (min==0 && take("?")) {
                var cond=left;
                var yes=expr(0);require(":");var no=expr(0);
                return f->truth(cond.get(f))?yes.get(f):no.get(f);
            }
            return left;
        } finally {depth--;}
    }

    private List<Expression> arguments() {
        var args=new ArrayList<Expression>();
        if (!take(")")) {
            do {
                if (args.size()>=32) throw bad("Argument limit");
                args.add(expr(0));
            } while(take(","));
            require(")");
        }
        return args;
    }
    private static List<Object> values(List<Expression> args,Frame f) {
        var out=new ArrayList<Object>(args.size());
        for(var e:args) out.add(e.get(f));
        return out;
    }
    // Immutable array snapshots have identity semantics and cannot mutate a prior frame.
    private static final class Sequence {
        private final List<Object> values;
        private final int depth;
        Sequence(List<Object> values) {
            int max=0;
            for (Object value:values) if (value instanceof Sequence seq) max=Math.max(max,seq.depth);
            depth=max+1;
            if(depth>8) throw bad("Array nesting limit");
            this.values=List.copyOf(values);
        }
    }

    private Expression primary() {
        Expression result;
        String word=peek();
        if (word.isEmpty()) throw bad("Missing expression");
        if (take("!")) { var x=expr(OPS.size()); return f->!truth(x.get(f)); }
        if (take("-")) { var x=expr(OPS.size()); return f->-number(x.get(f)); }
        if (take("(")) {result=expr(0);require(")");}
        else if (take("{")) {require("}");result=f->new Sequence(List.of());}
        else if (take("[")) {
            var elements=new ArrayList<Expression>();
            while (!take("]")) {
                if (elements.size()>=256) throw bad("Array length limit");
                elements.add(expr(0));
                if (!take(",")) {require("]");break;}
            }
            result=f->{
                var items=new ArrayList<Object>(elements.size());
                for (var element:elements) { f.step();items.add(element.get(f)); }
                return new Sequence(items);
            };
        }
        else if (take("true")) result=f->true;
        else if (take("false")) result=f->false;
        else if (take("null")||take("undefined")) result=f->Special.UNDEFINED;
        else if (word.startsWith("\"")) { cursor++; String text=word.substring(1);result=f->text; }
        else if (Character.isDigit(word.charAt(0))||word.startsWith(".")) {
            cursor++;
            double n=finite(Double.parseDouble(word));
            result=f->n;
        } else {
            String name=identifier();
            if (take("(")) {
                var args=arguments();
                result=f->{
                    if(name.equals("isNaN") && args.size()==1) return Double.isNaN(number(args.get(0).get(f)));
                    var fn=functions.get(name);
                    if (fn==null) throw bad("Unknown function "+name);
                    return f.invoke(fn,values(args,f));
                };
            } else result=name.equals("Math")?f->Special.MATH:f->f.read(name);
        }
        int chain=0;
        while (peek().equals("[") || take(".")) {
            if (++chain>16) throw bad("Receiver chain limit");
            var object=result;
            if (take("[")) {
                var indices=new ArrayList<Expression>();
                do {indices.add(expr(0));} while (take(","));
                require("]");
                result=f->{
                    f.step();
                    Object value=object.get(f);
                    Object subscript=Special.UNDEFINED;
                    for(var index:indices) {f.step();subscript=index.get(f);}
                    if (value instanceof Double) return Special.UNDEFINED;
                    if (!(value instanceof Sequence seq)) throw bad("Expected array");
                    double i=number(subscript);
                    if (i<0 || i>=seq.values.size() || i!=Math.floor(i)) return Special.UNDEFINED;
                    return seq.values.get((int)i);
                };
                continue;
            }
            String method=identifier();
            if (method.equals("length")) {
                result=f->{
                    Object value=object.get(f);
                    if (value instanceof Sequence seq) return (double)seq.values.size();
                    if (value instanceof String text) return (double)text.length();
                    throw bad("Expected array or string");
                };
                continue;
            }
            if (!peek().equals("(") && method.equals("PI")) {
                result=f->{if(object.get(f)!=Special.MATH) throw bad("Not Math");return Math.PI;};
                continue;
            }
            require("(");
            var args=arguments();
            result=f->{
                f.step();
                Object receiver=object.get(f);
                var vs=values(args,f);
                if (receiver==Special.MATH) return math(method,vs);
                if (!(receiver instanceof Handle handle)) throw bad("Invalid receiver for "+method);
                Object value=f.host.call(handle,method,vs);
                return value==null?Special.UNDEFINED:value;
            };
        }
        return result;
    }
    private static boolean truth(Object x) {
        return x!=Special.UNDEFINED && !Boolean.FALSE.equals(x) && !"".equals(x) &&
                (!(x instanceof Double d) || d!=0 && !d.isNaN());
    }
    private static double number(Object x) {
        if (x instanceof Number n) return n.doubleValue();
        if (x==Special.UNDEFINED) return Double.NaN;
        if (x instanceof Sequence seq) {
            if (seq.values.isEmpty()) return 0;
            return seq.values.size()==1?number(seq.values.get(0)):Double.NaN;
        }
        if (x instanceof String text) {
            if(text.isBlank())return 0;
            try {return Double.parseDouble(text);} catch (NumberFormatException ignored) {return Double.NaN;}
        }
        if (x instanceof Boolean b) return b?1:0;
        throw bad("Expected number");
    }
    private static double finite(double n) {
        if (!Double.isFinite(n)) throw bad("Non-finite number");
        return n;
    }
    private static String string(Object value) {
        if (value instanceof Double d && d==d.longValue()) return Long.toString(d.longValue());
        if (value instanceof String || value instanceof Double || value instanceof Boolean) return value.toString();
        throw bad("Expected primitive");
    }
    private static Object apply(String op,Object a,Object b) {
        if (op.equals("==") || op.equals("===") || op.equals("!=") || op.equals("!==")) {
            boolean equal;
            if (a instanceof Number x && b instanceof Number y) equal=x.doubleValue()==y.doubleValue();
            else if (op.length()==2 && a!=Special.UNDEFINED && b!=Special.UNDEFINED
                    && (a instanceof Number || b instanceof Number || a instanceof Boolean || b instanceof Boolean))
                equal=number(a)==number(b);
            else equal=a.equals(b);
            return op.startsWith("!")?!equal:equal;
        }
        if (op.equals("+") && (a instanceof String || b instanceof String)) {
            String result=string(a)+string(b);
            if (result.length()>4096) throw bad("String limit");
            return result;
        }
        double x=number(a),y=number(b);
        return switch(op) {
            case "<" -> x<y; case ">" -> x>y; case "<=" -> x<=y; case ">=" -> x>=y;
            case "&" -> (double)((int)x & (int)y);
            case "|" -> (double)((int)x | (int)y);
            case "+" -> x+y; case "-" -> x-y; case "*" -> x*y;
            case "/" -> x/y; case "%" -> x%y;
            default -> throw bad(op);
        };
    }
    private static double math(String name,List<Object> args) {
        if (args.isEmpty()) throw bad("Math argument");
        double x=number(args.get(0));
        if (args.size()==2) {
            double y=number(args.get(1));
            return finite(switch(name) {
                case "min" -> Math.min(x,y); case "max" -> Math.max(x,y);
                case "atan2" -> Math.atan2(x,y); case "pow" -> Math.pow(x,y);
                default -> throw bad(name);
            });
        }
        if (args.size()!=1) throw bad(name);
        return finite(switch(name) {
            case "abs" -> Math.abs(x); case "sin" -> Math.sin(x); case "cos" -> Math.cos(x);
            case "tan" -> Math.tan(x); case "asin" -> Math.asin(x); case "acos" -> Math.acos(x);
            case "atan" -> Math.atan(x); case "sqrt" -> Math.sqrt(x); case "floor" -> Math.floor(x);
            case "ceil" -> Math.ceil(x); case "round" -> Math.round(x); case "log" -> Math.log(x);
            case "exp" -> Math.exp(x); case "sign" -> Math.signum(x);
            default -> throw bad("Unsupported Math function "+name);
        });
    }
}
