package dev.spm.core.scene;

import dev.spm.core.api.CancellationToken;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MolangBindingsDynamicCallTest {
    private static final String SECOND_ORDER="query.mod.ysm.second_order";

    private ScriptBudget budget() { return new ScriptBudget(100000,128,new CancellationToken()); }

    private static List<MolangValue> secondOrderArguments(double headYaw) {
        return List.of(MolangValue.text("v.x"),MolangValue.text("v.y"),MolangValue.text("v.z"),MolangValue.number(headYaw));
    }

    private static MolangContext context(MolangBindings bindings,double headYaw) {
        return new MolangContext(new SceneInputs(Map.of("head_yaw",headYaw),bindings),
                Map.of("yaw",MolangValue.number(headYaw)),Map.of(),new ScriptBudget(100000,128,new CancellationToken()));
    }

    @Test void dynamicProviderAnswersEveryFrameWhenTheArgumentTupleKeepsChanging() {
        var hits=new AtomicInteger();
        var bindings=new MolangBindings(Map.of(),Map.of(),Map.of(SECOND_ORDER,(name,arguments,occurrence,scope)-> {
            hits.incrementAndGet();
            assertEquals(SECOND_ORDER,name);
            assertEquals(-1,occurrence);
            assertEquals("",scope);
            return MolangValue.number(arguments.get(3).number()*2);
        }));
        var program=MolangProgram.compile("q.mod.ysm.second_order('v.x','v.y','v.z',v.yaw)");
        var first=assertDoesNotThrow(()->program.evaluateValue(context(bindings,1.5)));
        assertEquals(MolangValue.number(3),first);
        var second=assertDoesNotThrow(()->program.evaluateValue(context(bindings,4.5)));
        assertEquals(MolangValue.number(9),second);
        assertEquals(2,hits.get(),"same name with a different argument tuple must keep hitting the provider");
    }

    @Test void sameFrameEvaluationReachesTheProviderWithoutARequestException() {
        var scene=new SceneInstance(new SceneDefinition(new AnimationClip("test",1,true,Map.of(),List.of()),
                MolangProgram.compile("q.mod.ysm.second_order('v.x','v.y','v.z',q.head_yaw)"),
                Map.of("result",MolangProgram.compile("q.mod.ysm.second_order('v.x','v.y','v.z',q.head_yaw)")),
                Map.of()),60);
        var bindings=new MolangBindings(Map.of(),Map.of(),
                Map.of(SECOND_ORDER,(name,arguments,occurrence,scope)->MolangValue.number(arguments.get(3).number()*10)));
        var first=scene.evaluate(0,0,new SceneInputs(Map.of("head_yaw",3.0),bindings),budget());
        assertEquals(30.0,first.channels().get("result").doubleValue());
        var second=scene.evaluate(1,16_666_667,new SceneInputs(Map.of("head_yaw",7.0),bindings),budget());
        assertEquals(70.0,second.channels().get("result").doubleValue());
    }

    @Test void missingDynamicNameStillRaisesUnknownFunctionWithTheSameCall() {
        var bindings=new MolangBindings(Map.of(),Map.of(),
                Map.of("query.mod.ysm.first_order",(name,arguments,occurrence,scope)->MolangValue.number(0)));
        var arguments=secondOrderArguments(2);
        var failure=assertThrows(MolangException.class,()->bindings.call("q.mod.ysm.second_order",arguments));
        assertEquals(MolangException.Reason.UNKNOWN_FUNCTION,failure.reason());
        var request=failure.bindingRequest().orElseThrow();
        assertEquals(new MolangBindings.Call(SECOND_ORDER,arguments),request);
        assertEquals(List.of(MolangValue.text("v.x"),MolangValue.text("v.y"),MolangValue.text("v.z"),MolangValue.number(2)),
                request.arguments());
    }

    @Test void failingProviderBecomesUnknownFunctionCarryingTheSameCall() {
        var hostFailure=new IllegalStateException("host sampler crashed");
        var bindings=new MolangBindings(Map.of(),Map.of(),Map.of(SECOND_ORDER,(name,arguments,occurrence,scope)-> {
            throw hostFailure;
        }));
        var arguments=secondOrderArguments(1);
        var failure=assertThrows(MolangException.class,()->bindings.call(SECOND_ORDER,arguments,0,"ctrl.body"));
        assertEquals(MolangException.Reason.UNKNOWN_FUNCTION,failure.reason());
        assertEquals(new MolangBindings.Call(SECOND_ORDER,arguments,0,"ctrl.body"),failure.bindingRequest().orElseThrow());
        assertSame(hostFailure,failure.getCause());
    }

    @Test void providerReturningNoValueIsAnAbsentBinding() {
        var bindings=new MolangBindings(Map.of(),Map.of(),Map.of(SECOND_ORDER,(name,arguments,occurrence,scope)->null));
        var failure=assertThrows(MolangException.class,()->bindings.call(SECOND_ORDER,secondOrderArguments(1)));
        assertEquals(MolangException.Reason.UNKNOWN_FUNCTION,failure.reason());
        assertEquals(new MolangBindings.Call(SECOND_ORDER,secondOrderArguments(1)),failure.bindingRequest().orElseThrow());
    }

    @Test void kernelRejectionFromAProviderKeepsItsOwnReason() {
        var exhaustion=new MolangException(MolangException.Reason.STEPS,"step budget exhausted");
        var bindings=new MolangBindings(Map.of(),Map.of(),Map.of(SECOND_ORDER,(name,arguments,occurrence,scope)-> {
            throw exhaustion;
        }));
        var failure=assertThrows(MolangException.class,()->bindings.call(SECOND_ORDER,secondOrderArguments(1)));
        assertSame(exhaustion,failure);
        assertEquals(MolangException.Reason.STEPS,failure.reason());
    }

    @Test void exactCallKeyWinsOverADynamicProviderAndNoTableBehavesAsBefore() {
        var arguments=secondOrderArguments(1);
        var exact=new MolangBindings.Call(SECOND_ORDER,arguments);
        var providerHits=new AtomicInteger();
        var withProvider=new MolangBindings(Map.of(),Map.of(exact,MolangValue.number(11)),Map.of(SECOND_ORDER,
                (name,values,occurrence,scope)-> { providerHits.incrementAndGet(); return MolangValue.number(99); }));
        assertEquals(MolangValue.number(11),withProvider.call(SECOND_ORDER,arguments));
        assertEquals(0,providerHits.get(),"an exact sampled call must not consult the provider");
        var exactOnly=new MolangBindings(Map.of(),Map.of(exact,MolangValue.number(11)));
        assertEquals(MolangValue.number(11),exactOnly.call(SECOND_ORDER,arguments));
        assertTrue(exactOnly.dynamicCalls().isEmpty());
        assertEquals(exactOnly,new MolangBindings(Map.of(),Map.of(exact,MolangValue.number(11))));
        assertEquals(MolangBindings.empty(),new MolangBindings(Map.of(),Map.of()));
        var seen=new AtomicInteger();
        var probe=new MolangBindings(Map.of(),Map.of(),Map.of(SECOND_ORDER,(name,values,occurrence,scope)-> {
            seen.incrementAndGet();
            assertEquals(3,occurrence);
            assertEquals("ctrl.body",scope);
            return MolangValue.number(5);
        }));
        assertEquals(MolangValue.number(5),probe.call(SECOND_ORDER,arguments,3,"ctrl.body"));
        assertEquals(1,seen.get());
        var failure=assertThrows(MolangException.class,()->exactOnly.call(SECOND_ORDER,secondOrderArguments(2)));
        assertEquals(MolangException.Reason.UNKNOWN_FUNCTION,failure.reason());
        assertEquals(new MolangBindings.Call(SECOND_ORDER,secondOrderArguments(2)),failure.bindingRequest().orElseThrow());
        assertEquals(MolangValue.number(11),exactOnly.call(SECOND_ORDER,arguments));
    }

    @Test void dynamicTableRejectsInvalidNamesDuplicatesNullsAndOverflow() {
        MolangBindings.Provider provider=(name,arguments,occurrence,scope)->MolangValue.number(0);
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),Map.of("nodot",provider)));
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),Map.of("ysm.bad-key",provider)));
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),Map.of("ysm.",provider)));
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),Map.of("1bad.key",provider)));
        var duplicate=new HashMap<String,MolangBindings.Provider>();
        duplicate.put("Q.Mod.X",provider); duplicate.put("query.mod.x",provider);
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),duplicate));
        var missingProvider=new HashMap<String,MolangBindings.Provider>();
        missingProvider.put("ysm.null_provider",null);
        assertThrows(NullPointerException.class,()->new MolangBindings(Map.of(),Map.of(),missingProvider));
        var overflow=new HashMap<String,MolangBindings.Provider>();
        for(int index=0;index<4097;index++) overflow.put("ysm.provider"+index,provider);
        assertThrows(IllegalArgumentException.class,()->new MolangBindings(Map.of(),Map.of(),overflow));
        var full=new HashMap<String,MolangBindings.Provider>();
        for(int index=0;index<4096;index++) full.put("ysm.provider"+index,provider);
        assertEquals(4096,new MolangBindings(Map.of(),Map.of(),full).dynamicCalls().size());
        var table=new HashMap<String,MolangBindings.Provider>();
        table.put("Q.Mod.Ysm.Second_Order",provider);
        assertEquals(List.of(SECOND_ORDER),new ArrayList<>(new MolangBindings(Map.of(),Map.of(),table).dynamicCalls().keySet()));
    }
}
