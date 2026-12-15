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
    record Loop() {}

    @Test void queryAndAssignmentCompileInCore() throws Exception {
        var query = new Symbol(new Ref("EXTERNAL","query:all_animations_finished"),"READ",List.of());
        var variable = new Symbol(new Ref("INSTANCE","done"),"READ",List.of());
        String source = MxcProgramTranslator.render(List.of(
                new Assignment(variable,new Binary("GT",query,new F32(0)))));
        assertEquals("(v.done=(query.all_animations_finished>0.0))",source);
        MolangProgram.compile(source);
    }

    @Test void rejectsUnknownAndOversizedInputs() {
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.translate(new byte[65537]));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.translate(new byte[]{-1}));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(List.of(new Loop())));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                java.util.Collections.nCopies(1025,new F32(1))));
    }

    @Test void dataCannotInjectMolang() {
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                List.of(new StringLiteral("x';v.bad=1;'"))));
        assertThrows(IllegalArgumentException.class, () -> MxcProgramTranslator.render(
                List.of(new Symbol(new Ref("INSTANCE","x;v.bad=1"),"READ",List.of()))));
    }
}
