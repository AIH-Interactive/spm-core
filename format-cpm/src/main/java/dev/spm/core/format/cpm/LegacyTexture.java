package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument.*;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Resolve texture-valued leaves only on the branch chosen by the scalar evaluator. */
final class LegacyTexture {
    private LegacyTexture() {}
    static String select(JsonObject root,String expression,ToDoubleFunction<String> inputs) {
        return select(root,ScalarExpression.compile(expression),inputs);
    }
    static String select(JsonObject root,ScalarExpression.Node expression,ToDoubleFunction<String> inputs) {
        List<String> choices=new ArrayList<>();
        double id=expression.eval(key->{
            if (key.startsWith("var.") && root.get("variables") instanceof JsonObject vars
                    && vars.get(key.substring(4)) instanceof JsonString alias && alias.value().startsWith("tex."))
                key=alias.value();
            if (!key.startsWith("tex.")) return inputs.applyAsDouble(key);
            choices.add(key);
            return choices.size();
        });
        if (id<1 || id>choices.size() || id!=Math.rint(id)) throw new IllegalArgumentException("Expected texture expression");
        return choices.get((int)id-1);
    }
}
