package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.runtime.RemakeSession;
import java.io.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemakeSessionTest {
    private ImportResult box(ResourceBudget budget) throws Exception {
        var source=new ModelSource("script",new ResourceKey("model.json"),key ->
                Objects.requireNonNull(getClass().getResourceAsStream("/cpm/remake/"+key.path())));
        return new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()));
    }

    @Test void isolatedScriptAndSameTick() throws Exception {
        String js="""
            let ticks=0;
            let bone;
            function init(e,m) { bone=m.getBone("base"); bone.setScale(2,2,2); }
            function tick(e,m) { ticks++; }
            function update(e,m) {
                if(e.isSneaking()) { ticks+=40; bone.setScale(0,0,0); throw "bad frame"; }
                bone.setRotationZ(90*ticks);
                bone.setPositionX(e.getAge()+ticks);
                bone.setVisible(!e.isInvisible());
                m.setTexture("test.png");
            }
            """;
        var budget=new ResourceBudget(8<<20);
        var token=new CancellationToken();
        try (var imported=box(budget);
             var session=new RemakeSession(imported.models().get(0).asset(),js,budget)) {
            var input=Map.of("getAge",2d,"isSneaking",0d,"isInvisible",0d);
            var a=session.sample(0,0,input,token);
            assertEquals(2,a.pose().scaleAt(0,0));
            assertEquals("test.png",a.texture());
            assertEquals(-3f/16,a.pose().translationAt(0,0));
            assertEquals(Math.PI/2,a.pose().rotationAt(0,2),1e-6);
            assertSame(a,session.sample(0,0,input,token));
            assertEquals(a.pose().translationAt(0,0),session.sample(0,1,input,token).pose().translationAt(0,0));
            assertThrows(IllegalArgumentException.class,()->session.sample(1,2,Map.of("isSneaking",1d),token));
            var b=session.sample(1,3,input,token).pose();
            assertEquals(-4f/16,b.translationAt(0,0));
            assertEquals(2,b.scaleAt(0,0));
        }
        assertEquals(0,budget.used());
    }

    @Test void noHostEscapeOrUnboundedLoop() throws Exception {
        var budget=new ResourceBudget(8<<20);
        try (var result=box(budget)) {
            for (String body:List.of("while(true) {}","Java.type('java.lang.System');","m.getClass();")) {
                try (var session=new RemakeSession(result.models().get(0).asset(),
                        "function update(e,m){"+body+"}",budget)) {
                    assertThrows(IllegalArgumentException.class,()->session.sample(0,0,Map.of(),new CancellationToken()));
                }
            }
        }
        assertEquals(0,budget.used());
    }
}
