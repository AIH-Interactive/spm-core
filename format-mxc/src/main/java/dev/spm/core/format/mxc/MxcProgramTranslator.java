package dev.spm.core.format.mxc;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Import-only bridge to the optional public portable-program API. Never executes vendor codegen. */
final class MxcProgramTranslator {
    private static final String API = "dev.semaweave.program.";
    private static final String USER_FUNCTION_PREFIX = "ysm.user-function:";
    private static final Pattern NAME = Pattern.compile("[a-z_][a-z_0-9]{0,255}");
    private static final Map<String,String> OPS = Map.ofEntries(
            Map.entry("AND","&&"), Map.entry("OR","||"), Map.entry("EQ","=="), Map.entry("NEQ","!="),
            Map.entry("LT","<"), Map.entry("LTE","<="), Map.entry("GT",">"), Map.entry("GTE",">="),
            Map.entry("ADD","+"), Map.entry("SUB","-"), Map.entry("MUL","*"), Map.entry("DIV","/"));

    private int remaining = 1024;
    private final StringBuilder out = new StringBuilder();

    static String translate(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw bad("empty bytecode");
        if (bytes.length > 65536) throw bad("bytecode limit");
        try {
            var codec = Class.forName(API+"PortableProgramCodecs").getMethod("v1").invoke(null);
            var program = Class.forName(API+"PortableProgramCodec").getMethod("decode",int.class,byte[].class)
                    .invoke(codec,1,bytes);
            var roots = (List<?>) Class.forName(API+"PortableProgram").getMethod("roots").invoke(program);
            return render(roots);
        } catch (ClassNotFoundException missing) {
            throw bad("Semaweave decoder unavailable");
        } catch (InvocationTargetException failed) {
            if (failed.getCause() instanceof VirtualMachineError fatal && !(fatal instanceof StackOverflowError)) throw fatal;
            throw bad("invalid portable program");
        } catch (ReflectiveOperationException | LinkageError | SecurityException | ClassCastException incompatible) {
            throw bad("incompatible Semaweave API");
        }
    }

    static String render(List<?> roots) throws ReflectiveOperationException {
        if (roots.isEmpty()) throw bad("empty program");
        var writer = new MxcProgramTranslator();
        writer.sequence(roots,0,";");
        return writer.out.toString();
    }

    private static IllegalArgumentException bad(String reason) { return new IllegalArgumentException(reason); }
    private static Object get(Object obj,String accessor) throws ReflectiveOperationException {
        return obj.getClass().getMethod(accessor).invoke(obj);
    }
    private static String name(String value) {
        if (!NAME.matcher(value).matches()) throw bad("unsupported identifier");
        return value;
    }

    private void sequence(List<?> values,int depth,String separator) throws ReflectiveOperationException {
        boolean first = true;
        for (var value : values) {
            if (!first) out.append(separator);
            node(value,depth);
            first = false;
        }
    }

    private void node(Object n,int depth) throws ReflectiveOperationException {
        if (depth > 64 || --remaining < 0) throw bad("node limit");
        String kind = n.getClass().getSimpleName();
        switch (kind) {
            case "F32" -> {
                float f = (float)get(n,"value");
                if (!Float.isFinite(f)) throw bad("nonfinite number");
                out.append(f);
            }
            case "Bool" -> out.append((boolean)get(n,"value") ? '1' : '0');
            case "StringLiteral" -> {
                String text = (String)get(n,"value");
                if (text.contains("'") || text.contains("\\") || text.chars().anyMatch(Character::isISOControl))
                    throw bad("unsupported string");
                out.append("'").append(text).append("'");
            }
            case "Symbol" -> symbol(n,depth);
            case "Member" -> {
                node(get(n,"target"),depth+1);
                out.append('.').append(name((String)get(n,"member")));
            }
            case "Unary" -> {
                out.append(switch (get(n,"operator").toString()) {
                    case "NEGATE" -> "(-";
                    case "LOGICAL_NOT" -> "(!";
                    case "POSITIVE" -> "(";
                    default -> throw bad("unsupported unary");
                });
                node(get(n,"operand"),depth+1);
                out.append(')');
            }
            case "Binary", "Coalesce", "Assignment" -> {
                boolean assign = kind.equals("Assignment");
                String operator = assign ? "=" : kind.equals("Coalesce") ? "??" : OPS.get(get(n,"operator").toString());
                if (operator == null) throw bad("unsupported binary");
                out.append('(');
                node(get(n,assign ? "target" : "left"),depth+1);
                out.append(operator);
                node(get(n,assign ? "value" : "right"),depth+1);
                out.append(')');
            }
            case "Conditional" -> {
                out.append('(');
                node(get(n,"condition"),depth+1);
                out.append('?');
                node(get(n,"ifTrue"),depth+1);
                Object other = get(n,"ifFalse");
                if (!other.getClass().getSimpleName().equals("Unset")) {
                    out.append(':');
                    node(other,depth+1);
                }
                out.append(')');
            }
            case "Block" -> {
                out.append('{');
                sequence((List<?>)get(n,"children"),depth+1,";");
                out.append('}');
            }
            default -> throw bad("unsupported node "+kind);
        }
        if (out.length()>65536) throw bad("source limit");
    }

    private void symbol(Object n,int depth) throws ReflectiveOperationException {
        Object ref = get(n,"ref");
        String key = get(ref,"name").toString();
        String domain = get(ref,"domain").toString();
        var args = (List<?>)get(n,"arguments");
        boolean invoke = get(n,"accessForm").toString().equals("INVOKE");
        switch (domain) {
            case "INSTANCE", "LOCAL" -> {
                if (invoke) throw bad("variable invocation");
                out.append(domain.equals("INSTANCE") ? "v." : "t.").append(name(key));
            }
            case "USER_FUNCTION" -> {
                if (!invoke) throw bad("function reference");
                // Portable symbols qualify the function, whereas StringData declares its local name.
                String local = key.startsWith(USER_FUNCTION_PREFIX) ? key.substring(USER_FUNCTION_PREFIX.length()) : key;
                out.append("function.").append(name(local));
            }
            case "EXTERNAL" -> {
                int colon = key.indexOf(':');
                if (colon<1) throw bad("missing namespace");
                String prefix = key.substring(0,colon);
                if (!List.of("query","ctrl","ysm","tlm","math").contains(prefix)) throw bad("unsupported namespace");
                out.append(prefix).append('.').append(name(key.substring(colon+1)));
            }
            default -> throw bad("unknown symbol domain");
        }
        if (invoke) {
            out.append('(');
            sequence(args,depth+1,",");
            out.append(')');
        } else if (!args.isEmpty()) throw bad("arguments on read");
    }
}
