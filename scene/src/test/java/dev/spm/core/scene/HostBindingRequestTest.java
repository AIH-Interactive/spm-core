package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostBindingRequestTest {
    private ScriptBudget budget() { return new ScriptBudget(100000,128,new CancellationToken()); }
    @Test void missingHostCallCarriesImmutableExactRequestForAnExternalSampler() {
        var failure=assertThrows(MolangException.class,()->MolangBindings.empty().call("q.position_delta",List.of(MolangValue.number(1))));
        var request=failure.bindingRequest().orElseThrow();
        assertEquals("query.position_delta",request.name());
        assertEquals(-1,request.occurrence());
        assertEquals(List.of(MolangValue.number(1)),request.arguments());
        assertThrows(UnsupportedOperationException.class,()->request.arguments().clear());
        assertTrue(new MolangException(MolangException.Reason.STEPS,"exhausted").bindingRequest().isEmpty());
    }
    @Test void failedRequestDoesNotPublishVariablesEffectsOrRefundTheFrameMeter() {
        var scene=new SceneInstance(new SceneDefinition(new AnimationClip("test",1,true,Map.of(),List.of()),
                MolangProgram.compile("v.n=(v.n ?? 0)+1; ysm.bone_glow('F',v.n)"),
                Map.of("result",MolangProgram.compile("q.external(v.n)")),Map.of()),60);
        var firstBinding=new MolangBindings.Call("query.external",List.of(MolangValue.missing()));
        var input=new SceneInputs(Map.of(),new MolangBindings(Map.of(),Map.of(firstBinding,MolangValue.number(0))));
        scene.evaluate(0,0,input,budget());
        var meter=budget(); long before=meter.remainingSteps();
        var failure=assertThrows(MolangException.class,()->scene.evaluate(1,16_666_667,input,meter));
        assertTrue(scene.typedVariables().isEmpty());
        long afterFailure=meter.remainingSteps(); assertTrue(afterFailure<before);
        var enriched=new SceneInputs(Map.of(),new MolangBindings(Map.of(),Map.of(firstBinding,MolangValue.number(0),
                failure.bindingRequest().orElseThrow(),MolangValue.number(6))));
        var committed=scene.evaluate(1,16_666_667,enriched,meter);
        assertEquals(6,committed.channels().get("result"));
        assertEquals(1,committed.effects().size());
        assertEquals(1,committed.variables().get("n"));
        assertTrue(meter.remainingSteps()<afterFailure);
    }
    @Test void repeatedEffectCallsShareOneRequestIndependentOfOccurrence() {
        var arguments=List.<MolangValue>of(MolangValue.number(0),MolangValue.text("sound"));
        var first=new MolangBindings.Call("ysm.play_sound",arguments,0);
        var second=new MolangBindings.Call("ysm.play_sound",arguments,1);
        assertEquals(first,second);
        assertEquals(first.hashCode(),second.hashCode());
        var context=new MolangContext(new SceneInputs(Map.of(),new MolangBindings(Map.of(),
                Map.of(first,MolangValue.bool(true)))),Map.of(),Map.of(),budget());
        assertEquals(MolangValue.bool(true),MolangProgram.compile("ysm.play_sound(0,'sound'); ysm.play_sound(0,'sound')").evaluateValue(context));
        assertThrows(IllegalArgumentException.class,()->new MolangBindings.Call("q.x",List.of(),-2));
    }

    @Test void effectRequestStillDependsOnEveryEvaluatedArgument() {
        var first=new MolangBindings.Call("ysm.play_sound",List.of(MolangValue.number(0),MolangValue.text("sound")),0);
        var changedVolume=new MolangBindings.Call("ysm.play_sound",List.of(MolangValue.number(0.5),MolangValue.text("sound")),0);
        assertNotEquals(first,changedVolume);
        var exactOnly=new MolangBindings(Map.of(),Map.of(first,MolangValue.bool(true)));
        var context=new MolangContext(new SceneInputs(Map.of(),exactOnly),Map.of(),Map.of(),budget());
        // The literal snapshot covers the first call; changing an evaluated argument must miss the
        // exact table rather than reusing the previous result by name or by occurrence.
        var failure=assertThrows(MolangException.class,()->MolangProgram.compile("ysm.play_sound(0.5,'sound')").evaluateValue(context));
        assertEquals(MolangException.Reason.UNKNOWN_FUNCTION,failure.reason());
        assertEquals(changedVolume,failure.bindingRequest().orElseThrow());
        assertEquals(MolangValue.bool(true),exactOnly.call("ysm.play_sound",List.of(MolangValue.number(0),MolangValue.text("sound")),37));
    }
}
