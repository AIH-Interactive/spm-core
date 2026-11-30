package dev.spm.core.scene;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Immutable Host-sampled values and call results. Contains data, never executable callbacks. */
public record MolangBindings(Map<String,MolangValue> values, Map<Call,MolangValue> calls) {
    public record Call(String name,List<MolangValue> arguments,long occurrence,String controllerScope) {
        public Call(String name,List<MolangValue> arguments,long occurrence) {this(name,arguments,occurrence,"");}
        public Call(String name,List<MolangValue> arguments) { this(name,arguments,-1); }
        public Call {
            Objects.requireNonNull(controllerScope);
            if(controllerScope.length()>256)throw new IllegalArgumentException("Controller scope too long");
            name=normalize(name);
            arguments=List.copyOf(arguments);
            if(arguments.size()>64) throw new IllegalArgumentException("At most 64 binding arguments");
            if(occurrence < -1 || occurrence>=4096) throw new IllegalArgumentException("Invalid binding occurrence");
        }
    }
    public MolangBindings {
        if(values.size()+calls.size()>4096) throw new IllegalArgumentException("At most 4096 Host bindings");
        Map<String,MolangValue> normalized=new HashMap<>();
        values.forEach((key,value)-> {
            if(normalized.putIfAbsent(normalize(key),Objects.requireNonNull(value))!=null)
                throw new IllegalArgumentException("Duplicate Host binding: "+key);
        });
        values=Map.copyOf(normalized); calls=Map.copyOf(calls);
    }
    public static MolangBindings empty() { return new MolangBindings(Map.of(),Map.of()); }
    public MolangValue value(String name) { return MolangContext.lookup(values,normalize(name)); }
    public MolangValue call(String name,List<MolangValue> arguments) {
        return call(name,arguments,-1);
    }
    public MolangValue call(String name,List<MolangValue> arguments,long occurrence) {
        return call(name,arguments,occurrence,"");
    }
    public MolangValue call(String name,List<MolangValue> arguments,long occurrence,String controllerScope) {
        Call request=new Call(name,arguments,occurrence,controllerScope);
        MolangValue result=calls.get(request);
        if(result==null) throw new MolangException(MolangException.Reason.UNKNOWN_FUNCTION,"Host snapshot has no call: "+name,request);
        return result;
    }
    private static String normalize(String name) {
        Objects.requireNonNull(name);
        int len = name.length();
        if (len == 0 || len > 256) throw new IllegalArgumentException("Invalid Host binding name");
        boolean needsLower = false;
        boolean segStart = true;
        int dots = 0;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                needsLower = true;
                c = (char) (c + ('a' - 'A'));
            }
            if (c == '.') {
                if (segStart) throw new IllegalArgumentException("Invalid Host binding name");
                segStart = true;
                dots++;
            } else if ((c >= 'a' && c <= 'z') || c == '_') {
                segStart = false;
            } else if (!segStart && c >= '0' && c <= '9') {
                // valid continuation
            } else {
                throw new IllegalArgumentException("Invalid Host binding name");
            }
        }
        if (segStart || dots == 0) throw new IllegalArgumentException("Invalid Host binding name");
        String result = needsLower ? name.toLowerCase(Locale.ROOT) : name;
        return result.startsWith("q.") ? "query." + result.substring(2) : result;
    }
}
