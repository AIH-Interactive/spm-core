package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.format.cpm.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyAnimationTest {
    @Test void emitterKeepsFractionAndDoesNotRepeat() throws Exception {
        byte[] bytes="""
            {"modelId":"effects","textureSize":[16,16],"bones":[{"id":"hat",
             "particles":{"trail":{"effect":"spark","density":"speed","position":[0,1,2]}},
             "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var source=new ModelSource("effects",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        var token=new CancellationToken();
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var effects=new CpmParticles(result.models().get(0).asset(),budget)) {
            assertTrue(effects.tick(0,Map.of("speed",.5),Map.of(),token).isEmpty());
            var event=effects.tick(1,Map.of("speed",.5),Map.of(),token).get(0);
            assertEquals("hat",event.parent());
            assertEquals(2,event.position().z());
            assertTrue(effects.tick(1,Map.of(),Map.of("trail",5d),token).isEmpty());
            assertEquals(2,effects.tick(2,Map.of(),Map.of("trail",2d),token).size());
        }
        assertEquals(0,budget.used());
    }

    @Test void conditionalLayerChangesWithHealthAndKeepsDirectory() throws Exception {
        byte[] bytes="""
            {"modelId":"layers","textureSize":[16,16],"bones":[
             {"id":"base","texture":"if(health<10,tex.red,tex.green)","attached":["cape"]},
             {"id":"child","parent":"base","boxes":[{"coordinates":[0,0,0,1,1,1]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("layers",new ResourceKey("dir/model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget)) {
            var doc=result.models().get(0).asset().document();
            assertEquals("cape",CpmDefinition.attachments(doc).get(0).slot());
            session.sample(0,0,Map.of("health",15d),token);
            assertEquals("dir/green.png",session.textureOverrides().get(0).orElseThrow().path());
            session.sample(1,0,Map.of("health",5d),token);
            assertEquals("dir/red.png",session.textureOverrides().get(0).orElseThrow().path());
        }
        assertEquals(0,budget.used());
    }

    @Test void separateGridsShareRig() throws Exception {
        byte[] bytes="""
            {"modelId":"layers","texture":"a.png","textureSize":[16,16],"bones":[
             {"id":"base","boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]},
             {"id":"top","parent":"base","texture":"b.png","textureSize":[32,32],
              "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var source=new ModelSource("layers",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()))) {
            var doc=result.models().get(0).asset().document();
            assertEquals(2,doc.skeleton().boneCount());
            assertEquals(0,doc.skeleton().parent(1));
            assertEquals(2,doc.meshes().size());
            assertEquals(1,doc.meshes().get(1).vertices().boneIndices()[0]);
            assertEquals("b.png",doc.materials().get(1).resources().get(0).path());
            var first=doc.meshes().get(0).uvs();
            var second=doc.meshes().get(1).uvs();
            for(int i=0;i<first.length;i++) assertEquals(first[i]/2,second[i]);
        }
        assertEquals(0,budget.used());
    }

    @Test void offsetRotatesBeforeParentAxisScale() throws Exception {
        byte[] bytes="""
            {"modelId":"srt","textureSize":[32,32],"bones":[
             {"id":"base","position":[2,1,0],"rotation":[0,0,90],"scale":[2,3,1],
              "boxes":[{"coordinates":[1,2,1,1,1,1]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("srt",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget)) {
            var doc=result.models().get(0).asset().document();
            for(var pose:List.of(doc.bindPose(),session.sample(0,0,Map.of(),token))) {
                var world=dev.spm.core.render.cpu.BoneEvaluator.evaluate(doc.skeleton(),pose);
                var xyz=dev.spm.core.render.cpu.JavaCpuRenderer.transform(doc.meshes().get(0).vertices(),world).positions();
                // [1..2,2..3]+[2,1] rotates to [-4..-3,3..4], then scales in parent axes.
                for(int i=0;i<xyz.length;i+=3) {
                    assertTrue(Math.abs(xyz[i]+8f/16)<1e-6 || Math.abs(xyz[i]+6f/16)<1e-6);
                    assertTrue(Math.abs(xyz[i+1]-9f/16)<1e-6 || Math.abs(xyz[i+1]-12f/16)<1e-6);
                }
            }
        }
    }

    @Test void physicsFiltersRotationOnly() throws Exception {
        byte[] bytes="""
            {"modelId":"spring","textureSize":[16,16],"bones":[{"id":"body",
             "position":["x",0,0],"rotation":[0,0,"x"],"physics":[16,0,1,0,0],
             "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("spring",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget)) {
            session.sample(0,0,Map.of(),token);
            var pose=session.sample(1,0,Map.of("x",20d),token);
            assertEquals(1.25*Math.cos(Math.toRadians(1)),pose.translationAt(0,0),1e-6);
            assertEquals(Math.toRadians(1),pose.rotationAt(0,2),1e-6);
        }
        assertEquals(0,budget.used());
    }

    @Test void namespaceAliasesPreferQualifiedHostValues() throws Exception {
        byte[] bytes="""
            {"modelId":"aliases","tickVars":{"counter":["float",0,"counter+2"]},
             "bones":[{"id":"root","position":["tvp.counter","var.amount","var.offset"],
             "boxes":[{"coordinates":[0,0,0,1,1,1]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("aliases",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget)) {
            var frame=session.sample(0,.25,Map.of("amount",3d,"var.amount",4d,"offset",8d),token);
            assertEquals(2f/16,frame.translationAt(0,0));
            assertEquals(4f/16,frame.translationAt(0,1));
            assertEquals(8f/16,frame.translationAt(0,2));
        }
    }

    @Test void equipmentAndPreviousTickDuringOrderedUpdates() throws Exception {
        byte[] bytes="""
            {"modelId":"slots","tickVars":{"count":["float",0,"count+1"],"prior":["float",0,"tvl.count"]},
             "bones":[{"id":"cap","visible":"inv.helmet!=item.demo:cap","position":["prior",0,0],
             "boxes":[{"coordinates":[0,0,0,1,1,1]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("slots",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget)) {
            assertFalse(session.sample(0,0,Map.of(),token).ownHidden()[0]);
            var next=session.sample(1,0,Map.of("inv.helmet",3d,"item.demo:cap",3d),token);
            assertTrue(next.ownHidden()[0]);
            assertEquals(1f/16,next.translationAt(0,0));
        }
    }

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
                assertEquals(1f/16*Math.cos(Math.toRadians(2)),a.translationAt(0,0),1e-6);
                assertEquals(15,a.glowAt(0));
                assertEquals(128,a.colorAt(0)>>>24);
                assertEquals(Math.toRadians(2),a.rotationAt(0,2),1e-6);
                assertEquals(2f/16*Math.cos(Math.toRadians(2)),one.sample(0,1,inputs,token).translationAt(0,0),1e-6);
                assertThrows(IllegalArgumentException.class,()->one.sample(1,1,Map.of("active",0d,"input.speed",1d),token));
                assertEquals(4f/16*Math.cos(Math.toRadians(4)),one.sample(1,1,inputs,token).translationAt(0,0),1e-6);
                assertEquals(2f/16*Math.cos(Math.toRadians(2)),two.sample(0,1,inputs,token).translationAt(0,0),1e-6);
            }
        }
        assertEquals(0,budget.used());
    }

    @Test void suppliedRandomIsDrawOncePerAdvancingTickAndReusedOnResample() throws Exception {
        byte[] bytes="""
            {"modelId":"rng","variables":{"roll":"random()"},
             "tickVars":{"count":["float",0,"count+1"],"last":["float",0,"random()"]},
             "bones":[{"id":"body","position":["roll",0,0],"visible":"last>0.5",
              "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("rng",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        var draws=new java.util.concurrent.atomic.AtomicInteger();
        double[] values={0.25d,0.75d,0.5d,0.1d};
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var session=new LegacySession(result.models().get(0).asset(),budget,
                    ()->values[draws.getAndIncrement()%values.length])) {
            var first=session.sample(0,.25,Map.of(),token);
            assertEquals(2,draws.get(),"one draw for variable roll, one for tickVar last");
            assertEquals(0.25d/16,first.translationAt(0,0),1e-6);
            assertFalse(first.ownHidden()[0]);
            var again=session.sample(0,.75,Map.of(),token);
            assertEquals(2,draws.get(),"resampling the same tick must not draw again");
            assertEquals(0.25d/16,again.translationAt(0,0),1e-6);
            assertFalse(again.ownHidden()[0]);
            var second=session.sample(1,.25,Map.of(),token);
            assertEquals(4,draws.get());
            assertEquals(0.5d/16,second.translationAt(0,0),1e-6);
            assertTrue(second.ownHidden()[0]);
        }
        assertEquals(0,budget.used());
    }

    @Test void defaultRandomIsDeterministicPerTickAndStableOnResample() throws Exception {
        byte[] bytes="""
            {"modelId":"rng","variables":{"roll":"random()"},
             "tickVars":{"last":["float",0,"random()"]},
             "bones":[{"id":"body","position":["roll",0,0],"visible":"last>0.5",
              "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}]}
            """.getBytes(StandardCharsets.UTF_8);
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        var source=new ModelSource("rng",new ResourceKey("model.json"),k->new ByteArrayInputStream(bytes));
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
            var one=new LegacySession(result.models().get(0).asset(),budget);
            var two=new LegacySession(result.models().get(0).asset(),budget)) {
            var a=one.sample(0,.25,Map.of(),token);
            var b=one.sample(0,.75,Map.of(),token);
            var c=two.sample(0,.25,Map.of(),token);
            assertEquals(a.translationAt(0,0),b.translationAt(0,0));
            assertEquals(a.ownHidden()[0],b.ownHidden()[0]);
            assertEquals(a.translationAt(0,0),c.translationAt(0,0));
            assertEquals(a.ownHidden()[0],c.ownHidden()[0]);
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
            assertEquals(5f/16,asset.document().skeleton().pivot(1,0));
            try (var session=new LegacySession(asset,budget)) {
                var inputs=Map.of("anchor.right_arm.rotation.x",0.5);
                var pose=session.sample(1,0,inputs,token);
                assertEquals(.5f,pose.rotationAt(1,0));
                assertEquals(0,pose.translationAt(0,1),1e-6);
                assertEquals(Math.toRadians(.0025),pose.rotationAt(0,0),1e-8);
                assertEquals(pose.rotationAt(0,0),session.sample(1,1,inputs,token).rotationAt(0,0));
                assertEquals(Math.toRadians(.0075),session.sample(2,0,inputs,token).rotationAt(0,0),1e-8);
            }
        }
        assertEquals(0,budget.used());
    }

    @Test void boneAndAnchorChannelReferencesEvaluateInOrder() throws Exception {
        byte[] data="""
            {"modelId":"refs","textureSize":[16,16],
             "bones":[
              {"id":"armLeft","parent":"left_arm","position":[2,0,0],"rotation":[15,0,0],"scale":[1.5,1,1],
               "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]},
              {"id":"glove","parent":"left_arm","position":["armLeft.tx",0,0],"rotation":["left_arm.ry",0,0],
               "boxes":[{"coordinates":[0,0,0,1,1,1],"textureOffset":[0,0]}]}
             ]}
            """.getBytes(StandardCharsets.UTF_8);
        var source=new ModelSource("refs",new ResourceKey("model.json"),k->new ByteArrayInputStream(data));
        var budget=new ResourceBudget(1<<20);
        var token=new CancellationToken();
        try (var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
             var session=new LegacySession(result.models().get(0).asset(),budget)) {
            var inputs=Map.of("anchor.left_arm.rotation.y",-Math.toRadians(30));
            var pose=session.sample(0,0,inputs,token);
            int glove=result.models().get(0).asset().document().skeleton().names().indexOf("glove");
            assertEquals(Math.toRadians(-30),pose.rotationAt(glove,1),1e-5);
            assertEquals(2f/16*Math.cos(Math.toRadians(-30)),pose.translationAt(glove,0),1e-5);
        }
        assertEquals(0,budget.used());
    }
}
