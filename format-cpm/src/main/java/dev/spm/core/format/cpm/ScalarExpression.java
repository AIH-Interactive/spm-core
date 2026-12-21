package dev.spm.core.format.cpm;

import java.util.*;
import java.util.function.ToDoubleFunction;

/** Bounded parser for numeric CPM expressions. Only the selected control-flow path runs. */
final class ScalarExpression {
    interface Node { double eval(ToDoubleFunction<String> vars); }
    private final String text;
    private int at, nodes;
    private ScalarExpression(String text) { this.text=text; }

    static Node compile(String text) {
        if (text.length()>4096) throw new IllegalArgumentException("Expression too long");
        var p=new ScalarExpression(text);
        var result=p.expr(0,0);
        p.skip();
        if (p.at!=text.length()) throw p.invalid();
        return result;
    }

    private IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid expression at "+at); }
    private void skip() { while(at<text.length() && Character.isWhitespace(text.charAt(at))) at++; }
    private boolean eat(String s) {
        skip();
        if (!text.startsWith(s,at)) return false;
        at+=s.length();
        return true;
    }
    private void require(String token) { if (!eat(token)) throw invalid(); }

    private static final String[][] OPS={{"||"},{"&&"},{"==","!="},{"<=",">=","<",">"},{"+","-"},{"*","/","%"}};
    private Node expr(int min,int depth) {
        if (++nodes>1024 || depth>48) throw invalid();
        Node left=primary(depth+1);
        loop: while(true) {
            for (int rank=min;rank<OPS.length;rank++) {
                for (String op:OPS[rank]) if (eat(op)) {
                    Node a=left,b=expr(rank+1,depth+1);
                    left=v->binary(op,a.eval(v),b,v);
                    continue loop;
                }
            }
            break;
        }
        if (min==0 && eat("?")) {
            Node test=left, yes=expr(0,depth+1);
            require(":");
            Node no=expr(0,depth+1);
            return v->test.eval(v)!=0?yes.eval(v):no.eval(v);
        }
        return left;
    }

    private Node primary(int depth) {
        if (eat("(")) { var n=expr(0,depth); require(")"); return n; }
        for (String op:List.of("!","-","+")) if (eat(op)) {
            Node n=expr(OPS.length,depth);
            return v->switch(op) {
                case "!" -> n.eval(v)==0?1:0;
                case "-" -> -n.eval(v);
                default -> n.eval(v);
            };
        }
        skip();
        if (at==text.length()) throw invalid();
        int start=at;
        char first=text.charAt(at);
        if (Character.isDigit(first)||first=='.') {
            while (at<text.length() && (Character.isDigit(text.charAt(at))||text.charAt(at)=='.')) at++;
            if (at<text.length() && "eE".indexOf(text.charAt(at))>=0) {
                at++;
                if (at<text.length() && "+-".indexOf(text.charAt(at))>=0) at++;
                while (at<text.length() && Character.isDigit(text.charAt(at))) at++;
            }
            double n=finite(Double.parseDouble(text.substring(start,at)));
            return v->n;
        }
        while (at<text.length() && (Character.isLetterOrDigit(text.charAt(at))||"_.$".indexOf(text.charAt(at))>=0 || (text.charAt(at)==':' && text.startsWith("item.",start)))) at++;
        if (at==start) throw invalid();
        String name=text.substring(start,at);
        if (!eat("(")) return switch(name) {
            case "true" -> v->1;
            case "false" -> v->0;
            case "pi","Math.PI" -> v->Math.PI;
            default -> v->finite(v.applyAsDouble(name));
        };
        var args=new ArrayList<Node>();
        if (!eat(")")) {
            do { args.add(expr(0,depth)); } while (eat(","));
            require(")");
        }
        String function=name.toLowerCase(Locale.ROOT);
        String key=function.startsWith("math.")?function.substring(5):function;
        return v->finite(call(key,args,v));
    }

    static double finite(double x) {
        if (!Double.isFinite(x)) throw new IllegalArgumentException("Non-finite expression");
        return x;
    }

    private static double binary(String op,double a,Node right,ToDoubleFunction<String> v) {
        if (op.equals("&&")) return a!=0 && right.eval(v)!=0 ? 1:0;
        if (op.equals("||")) return a!=0 || right.eval(v)!=0 ? 1:0;
        double b=right.eval(v);
        return finite(switch(op) {
            case "+" -> a+b; case "-" -> a-b; case "*" -> a*b; case "/" -> a/b; case "%" -> a%b;
            case "<" -> a<b?1:0; case ">" -> a>b?1:0; case "<=" -> a<=b?1:0; case ">=" -> a>=b?1:0;
            case "==" -> a==b?1:0; case "!=" -> a!=b?1:0;
            default -> throw new IllegalArgumentException(op);
        });
    }

    private static double call(String name,List<Node> args,ToDoubleFunction<String> v) {
        int n=args.size();
        if (name.equals("if") && n>=3 && n%2==1) {
            for(int i=0;i<n-1;i+=2) if(args.get(i).eval(v)!=0) return args.get(i+1).eval(v);
            return args.get(n-1).eval(v);
        }
        if (name.equals("time") && n==0) return v.applyAsDouble("time");
        if (name.equals("random") && n==0) return v.applyAsDouble("$random");
        if (name.equals("pi") && n==0) return Math.PI;
        if (n==0) throw new IllegalArgumentException("Missing argument");
        double x=args.get(0).eval(v);
        if (name.equals("in")) {
            for (int i=1;i<n;i++) if (Math.abs(x-args.get(i).eval(v))<1e-6) return 1;
            return 0;
        }
        if (name.equals("min") || name.equals("max")) {
            for (int i=1;i<n;i++) {
                double next=args.get(i).eval(v);
                x=name.equals("min")?Math.min(x,next):Math.max(x,next);
            }
            return x;
        }
        double y=n>1?args.get(1).eval(v):0, z=n>2?args.get(2).eval(v):0;
        if (n==3) return switch(name) {
            case "clamp" -> Math.max(y,Math.min(z,x));
            case "lerp" -> x+(y-x)*z;
            case "between" -> x>=y-1e-6 && x<=z+1e-6?1:0;
            case "equals" -> Math.abs(x-y)<=z?1:0;
            default -> throw new IllegalArgumentException(name);
        };
        if (n==2) return switch(name) {
            case "atan2" -> Math.atan2(x,y); case "pow" -> Math.pow(x,y);
            case "mod" -> x%y; case "fmod" -> x-y*Math.floor(x/y);
            default -> throw new IllegalArgumentException(name);
        };
        if (n!=1) throw new IllegalArgumentException(name);
        return switch(name) {
            case "sin" -> Math.sin(x); case "cos" -> Math.cos(x); case "tan" -> Math.tan(x);
            case "asin" -> Math.asin(x); case "acos" -> Math.acos(x); case "atan" -> Math.atan(x);
            case "abs" -> Math.abs(x); case "sqrt" -> Math.sqrt(x); case "exp" -> Math.exp(x);
            case "log" -> Math.log(x); case "floor" -> Math.floor(x); case "ceil" -> Math.ceil(x);
            case "round" -> Math.round(x); case "signum","sign" -> Math.signum(x);
            case "torad" -> Math.toRadians(x); case "todeg" -> Math.toDegrees(x);
            case "frac" -> x-Math.floor(x);
            default -> throw new IllegalArgumentException("Unsupported function "+name);
        };
    }
}
