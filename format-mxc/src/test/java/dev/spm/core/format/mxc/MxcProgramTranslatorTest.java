package dev.spm.core.format.mxc;

import dev.spm.core.scene.MolangProgram;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MxcProgramTranslatorTest {
    record Ref(String domain,String name) {}
    record Symbol(Ref ref,String accessForm,List<Object> arguments) {}
    record Assignment(Object target,Object value) {}
    record F32(float value) {}
    record Binary(String operator,Object left,Object right) {}
    record StringLiteral(String value) {}
    record Loop(Object count, Object body) {}
    record Index(Object target, Object index) {}
    record Control(String operator, java.util.Optional<Object> value) {}
    record Math(String operator, List<Object> arguments) {}
    record Unset() {}

    @Test void queryAndAssignmentCompileInCore() throws Exception {
        var query = new Symbol(new Ref("EXTERNAL","query:all_animations_finished"),"READ",List.of());
        var variable = new Symbol(new Ref("INSTANCE","done"),"READ",List.of());
        String source = MxcProgramTranslator.render(List.of(
                new Assignment(variable,new Binary("GT",query,new F32(0)))));
        assertEquals("(v.done=(query.all_animations_finished>0.0))",source);
        MolangProgram.compile(source);
    }

    @Test void onlyRecognizedUserFunctionNamespaceCanQualifyASafeName() throws Exception {
        for (String key : List.of("ribb_coll_cube", "ysm.user-function:ribb_coll_cube")) {
            String source = MxcProgramTranslator.render(List.of(new Symbol(
                    new Ref("USER_FUNCTION", key), "INVOKE", List.of(new F32(1)))));
            assertEquals("function.ribb_coll_cube(1.0)", source);
            MolangProgram.compile(source);
        }
        for (String key : List.of("other:ribb_coll_cube", "ysm.user-function:", "ysm.user-function:x;v.bad=1",
                "ysm.user-function:query.bad", "ysm.user-function:ysm.user-function:x")) {
            assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(List.of(
                    new Symbol(new Ref("USER_FUNCTION", key), "INVOKE", List.of()))));
        }
    }

    @Test void lowersControlMathIndexUnsetAndGlobalReads() throws Exception {
        assertEquals("0", MxcProgramTranslator.render(List.of(new Unset())));
        assertEquals("args[0.0]", MxcProgramTranslator.render(List.of(
                new Index(new Symbol(new Ref("LOCAL", "args"), "READ", List.of()), new F32(0)))));
        assertEquals("math.sin(90.0)", MxcProgramTranslator.render(List.of(
                new Math("SIN_DEGREES", List.of(new F32(90))))));
        assertEquals("return args[1.0]", MxcProgramTranslator.render(List.of(
                new Control("RETURN", java.util.Optional.of(
                        new Index(new Symbol(new Ref("LOCAL", "args"), "READ", List.of()), new F32(1)))))));
        assertEquals("0.0", MxcProgramTranslator.render(List.of(
                new Symbol(new Ref("EXTERNAL", "global:nan"), "READ", List.of()))));
        assertEquals("loop(2.0,{(t.i=(t.i+1.0))})", MxcProgramTranslator.render(List.of(
                new Loop(new F32(2), new dev.spm.core.format.mxc.MxcProgramTranslatorTest.Block(List.of(
                        new Assignment(new Symbol(new Ref("LOCAL", "i"), "READ", List.of()),
                                new Binary("ADD", new Symbol(new Ref("LOCAL", "i"), "READ", List.of()), new F32(1)))))))));
    }
    record Block(List<Object> children) {}

    @Test void rejectsUnknownAndOversizedInputs() {
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.translate(new byte[1_048_577]));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.translate(new byte[]{-1}));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(List.of(
                new Index(new F32(1), new F32(0)))));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                java.util.Collections.nCopies(131_073,new F32(1))));
    }

    @Test void dataCannotInjectMolang() {
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                List.of(new StringLiteral("x';v.bad=1;'"))));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                List.of(new Symbol(new Ref("INSTANCE","x;v.bad=1"),"READ",List.of()))));
    }
}
