package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.format.cpm.*;
import dev.spm.core.render.cpu.*;
import dev.spm.core.runtime.RemakeSession;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Opt in only with a directory of locally authorised CPM packages. Never submits model data. */
class CpmLocalCorpusTest {
    @Test void importedModelsAndScriptedPoses() throws Exception {
        String location=System.getenv("SPM_CPM_LOCAL_CORPUS");
        assumeTrue(location!=null && !location.isBlank());
        Path root=Path.of(location).toRealPath();
        try (var paths=Files.walk(root)) {
            var files=paths.filter(p->p.getFileName().toString().equals("model.json")).sorted().toList();
            assertFalse(files.isEmpty());
            for(Path file:files) {
                Path dir=file.toRealPath().getParent();
                assertTrue(dir.startsWith(root));
                check(dir);
            }
        }
    }

    private static void check(Path dir) throws Exception {
        var keys=new HashSet<ResourceKey>();
        try(var paths=Files.walk(dir)) {
            for (var file:paths.filter(Files::isRegularFile).toList()) {
                if(!file.toRealPath().startsWith(dir)) throw new IOException("Outside package");
                keys.add(new ResourceKey(dir.relativize(file).toString().replace((char)92,'/')));
            }
        }
        var catalog=ResourceCatalog.of(keys,key->{
            var path=dir.resolve(key.path()).toRealPath();
            if (!path.startsWith(dir)) throw new IOException("Outside package");
            return Files.newInputStream(path);
        });
        var source=new ModelSource("local",new ResourceKey("model.json"),catalog);
        var token=new CancellationToken();
        var budget=new ResourceBudget(1L<<30);
        var request=new ImportRequest(source,FormatHint.AUTO,DecodePolicy.localModel(),budget,token);
        try (var result=new SpmModelParser().importModel(request)) {
            var asset=result.models().get(0).asset();
            var doc=asset.document();
            var definition=CpmDefinition.from(doc);
            CpmDefinition.attachments(doc);
            Set<ResourceKey> seen=new HashSet<>();
            for (var mat:doc.materials()) for (var key:mat.resources()) verify(result,key,seen);
            boolean legacy=definition.series()==CpmDefinition.Series.LEGACY;
            assertTrue(legacy || definition.series()==CpmDefinition.Series.REMAKE);
            Path script=dir.resolve("animation.js");
            String js="";
            if (!legacy && Files.isRegularFile(script)) {
                assertTrue(script.toRealPath().startsWith(dir));
                assertTrue(Files.size(script)<=1<<20);
                js=Files.readString(script);
            }
            var mesh=doc.meshes().isEmpty()?null:MeshCompiler.compile(MeshSource.fromDocument(doc),
                    new CompileOptions(0,0,new PageLimits(128,1024,128,16,16777216),16,4,false),budget,token);
            try (var old=legacy?new LegacySession(asset,budget):null;
                 var remake=legacy?null:new RemakeSession(asset,js,budget);
                 var effects=new CpmParticles(asset,budget)) {
                for (int tick=0;tick<120;tick++) {
                    var input=inputs(tick);
                    var frame=legacy?null:remake.sample(tick,tick,input,token);
                    var pose=legacy?old.sample(tick,.5,input,token):frame.pose();
                    if (legacy) {
                        for (var selected:old.textureOverrides().values())
                            if (selected.isPresent()) verify(result,selected.get(),seen);
                    } else {
                        assertSame(frame,remake.sample(tick,tick,input,token));
                        for (var key:remake.partTextures().values()) verify(result,key,seen);
                        if (!frame.texture().isEmpty()) verify(result,new ResourceKey(frame.texture()),seen);
                    }
                    effects.tick(tick,input,legacy?Map.of():frame.densities(),token);
                    var matrices=BoneEvaluator.evaluate(doc.skeleton(),pose);
                    if (mesh==null) {assertEquals(0,doc.skeleton().boneCount());continue;}
                    if (tick%10!=0) continue;
                    boolean[] visible=matrices.visible();
                    var plan=DrawPlanner.plan(mesh,i->visible[i],DrawFilter.ALL,new DrawPlanner.Options(0,false,true));
                    int expected=0;
                    for (var part:doc.meshes()) {
                        var transformed=JavaCpuRenderer.transform(part.vertices(),matrices);
                        assertTrue(transformed.vertexCount()<=part.vertices().vertexCount());
                        var joints=part.vertices().boneIndices();
                        for(int index:part.indices()) if(visible[joints[index]]) expected++;
                    }
                    assertEquals(expected,plan.indexCount());
                }
            }
        }
        assertEquals(0,budget.used());
    }

    private static void verify(ImportResult result,ResourceKey key,Set<ResourceKey> seen) throws IOException {
        if (seen.add(key)) try (var stream=result.resources().open(key)) {assertTrue(stream.read()>=0);}
    }

    private static Map<String,Double> inputs(int i) {
        var q=new HashMap<String,Double>();
        q.put("health",i<50?20d:7d);
        q.put("max_health",20d);
        q.put("limb_swing",i*.7);
        q.put("anim_speed",.7);
        q.put("anim_position",i*.7);
        q.put("head_yaw",23d);
        q.put("head_pitch",-12d);
        q.put("partial",.3);
        q.put("is_on_ground",i%20<15?1d:0d);
        q.put("is_sprinting",i%20<10?1d:0d);
        q.put("is_first_person",i%5==0?1d:0d);
        q.put("is_crouching",i%10<4?1d:0d);
        q.put("is_sneaking",q.get("is_crouching"));
        q.put("pose_swimming",i%30<3?1d:0d);
        q.put("main_hand_empty",0d);
        q.put("right_hand_empty",0d);
        q.put("is_hurt",i==5?1d:0d);
        q.put("custom_key_down_1",i==7?1d:0d);
        q.put("is_climbing",i%17<2?1d:0d);
        q.put("pos_y",65.2+i*.1);
        q.put("pos_x",.32);
        q.put("pos_z",.21);
        return q;
    }
}
