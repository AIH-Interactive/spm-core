package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.format.cpm.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyAnimationTest {
    @Test void isolatedTicksInterpolationAndFailedFrame() throws Exception {
        byte[] bytes = """
            {"modelId":"animated","textureSize":[16,16],"variables":{"speed":"input.speed*2"},
             "tickVars":{"step":["float",0,"step+speed"]},
             "bones":[{"id":"body","position":["if(active,tv.step,1/0)",0,0],"rotation":[0,0,"step"],
               "scale":[1,2,1],"visible":"active","emissive":"step>1","alpha":0.5,
               "quads":[{"coordinates":[0,0,0,2,2],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget = new ResourceBudget(1<<20);
        var token = new CancellationToken();
        var input = new ModelSource("moving",new ResourceKey("model.json"),key -> new ByteArrayInputStream(bytes));
        var request = new ImportRequest(input,FormatHint.AUTO,DecodePolicy.conservative(),budget,token);
        try (var result = new SpmModelParser().importModel(request)) {
            var asset = result.models().get(0).asset();
            assertEquals(6,asset.document().meshes().get(0).indexCount());
            try (var one = new LegacySession(asset,budget); var two = new LegacySession(asset,budget)) {
                var inputs = Map.of("input.speed",1d,"active",1d);
                var a=one.sample(0,.5,inputs,token);
                assertEquals(-1f/16,a.translationAt(0,0));
                assertEquals(15,a.glowAt(0));
                assertEquals(128,a.colorAt(0)>>>24);
                assertEquals(Math.toRadians(2),a.rotationAt(0,2),1e-6);
                assertEquals(-2f/16,one.sample(0,1,inputs,token).translationAt(0,0));
                assertThrows(IllegalArgumentException.class,()->one.sample(1,1,Map.of("active",0d,"input.speed",1d),token));
                assertEquals(-4f/16,one.sample(1,1,inputs,token).translationAt(0,0));
                assertEquals(-2f/16,two.sample(0,1,inputs,token).translationAt(0,0));
            }
        }
        assertEquals(0,budget.used());
    }

    @Test void anchorAndSpringAreTickScoped() throws Exception {
        byte[] data="""
            {"modelId":"anchor","textureSize":[16,16],"fpRight":["glove"],
             "bones":[{"id":"glove","parent":"right_arm","physics":[0,0,1,0,1],
             "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var source=new ModelSource("arm",new ResourceKey("model.json"),k->new ByteArrayInputStream(data));
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        try (var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token))) {
            var asset=result.models().get(0).asset();
            assertEquals(Set.of(0),CpmDefinition.from(asset.document()).rightArm());
            assertEquals(-5f/16,asset.document().skeleton().pivot(1,0));
            try (var session=new LegacySession(asset,budget)) {
                var inputs=Map.of("anchor.right_arm.rotation.x",0.5);
                var pose=session.sample(1,0,inputs,token);
                assertEquals(.5f,pose.rotationAt(1,0));
                assertEquals(-.0025f,pose.translationAt(0,1),1e-6);
                assertEquals(pose.translationAt(0,1),session.sample(1,1,inputs,token).translationAt(0,1));
                assertEquals(-.0075f,session.sample(2,0,inputs,token).translationAt(0,1),1e-6);
            }
        }
        assertEquals(0,budget.used());
    }
}
