package dev.spm.core.format.mxc;

import dev.spm.core.api.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "spm.mxc.corpus", matches = ".+")
class ProbeTest {
    @Test void probe() throws Exception {
        Path dir=Path.of(System.getProperty("spm.mxc.corpus"));
        try(var stream=Files.list(dir)) {
            for(Path file:stream.filter(p->p.getFileName().toString().endsWith(".mxc")).sorted().toList()) {
                byte[] bytes=Files.readAllBytes(file);
                var budget=new ResourceBudget(1L<<31); var token=new CancellationToken(); var policy=DecodePolicy.localModel();
                try(AssetContainer c=AssetContainerReader.read(bytes,policy,budget,token)) {
                    String mtype=c.firstOrdinaryChunkType();
                    byte[] man;
                    try(var m=c.readLogical(mtype,policy,budget,token)){ man=m.bytes(); }
                    var manifest=MxcSchema.decodeManifest(man,policy,token);
                    System.out.println("PROBE FILE "+file.getFileName()+" chunks="+c.chunksInOrder().size()+" props="+c.schemaProperties());
                    System.out.println("PROBE MAN targets="+manifest.renderTargets().stream().map(t->t.targetId()+":"+t.kind()+":blob="+t.blobId()+":tex="+t.textures().keySet()+":roam="+t.roamingFields().size()).toList());
                    System.out.println("PROBE MAN sound="+manifest.commonAssets().sounds().size()+" strings="+manifest.commonAssets().stringsBlobId()+" props="+manifest.info().properties()+" thumb="+manifest.info().thumbnailSource()+" icon="+manifest.info().iconSource()+" forms="+manifest.info().settings().extraAnimationButtons().stream().mapToInt(b->b.configForms().size()).sum());
                    for(var t:manifest.renderTargets()){
                        if(t.kind()!=1)continue;
                        String blob="blob-"+t.blobId();
                        byte[] mdBytes;
                        try(var x=c.readLogical(blob,policy,budget,token)){mdBytes=x.bytes();}
                        var md=MxcSchema.decodeModelData(mdBytes,policy,token);
                        System.out.println("PROBE TARGET "+t.targetId()+" geo="+md.geoModels().keySet().stream().map(k->k+":"+md.geoModels().get(k).bones().size()+"bones/"+md.geoModels().get(k).cubes().cubesLegacy().size()+"cubes").toList());
                        System.out.println("PROBE ANIMS "+md.animationFiles().entrySet().stream().map(e->e.getKey()+":"+e.getValue().animations().size()).toList()+" ctrls="+md.animationControllers().entrySet().stream().map(e->e.getKey()+":"+e.getValue().controllers().size()).toList());
                        for(var e:md.geoModels().entrySet()){
                            if(e.getValue().cubes().cubesLegacy().isEmpty())continue;
                            var bone=e.getValue().bones().get(0); var cube=e.getValue().cubes().cubesLegacy().get(0);
                            System.out.println("PROBE GEO "+e.getKey()+" b0="+bone.name()+"/"+bone.parent()+" cube0 faceCount="+cube.faceCount()+" pos="+cube.pos().length+" posIdx="+cube.posIndices().length+" uv="+cube.uv().length+" uvIdx="+cube.uvIndices().length+" normal="+cube.normal().length+" firstPosIdx="+java.util.Arrays.toString(java.util.Arrays.copyOf(cube.posIndices(),Math.min(24,cube.posIndices().length))));
                            break;
                        }
                        for(var e:md.animationFiles().entrySet()){
                            if(e.getValue().animations().isEmpty())continue; var a=e.getValue().animations().get(0);
                            System.out.println("PROBE ANIM "+e.getKey()+" a0="+a.name()+" len="+a.length()+" bones="+a.boneAnimations().size()+" instr="+a.instructionKeyframes().size()+" sounds="+a.soundKeyframes().size()+" blend="+(a.blendWeight()==null?null:(a.blendWeight().num()!=null?"num":"prog")));
                            if(!a.boneAnimations().isEmpty()){var ba=a.boneAnimations().get(0);System.out.println("PROBE BA "+ba.boneName()+" rot="+ba.rotation().size()+" pos="+ba.position().size()+" scale="+ba.scale().size()+(ba.rotation().isEmpty()?"":" k0 pre="+ba.rotation().get(0).pre().size()+" post="+ba.rotation().get(0).post().size()+" start="+ba.rotation().get(0).startTick()+" ease="+ba.rotation().get(0).easingType()));}
                            break;
                        }
                        for(var e:md.animationControllers().entrySet()){
                            if(e.getValue().controllers().isEmpty())continue; var ac=e.getValue().controllers().get(0);
                            System.out.println("PROBE CTRL "+e.getKey()+" c0="+ac.name()+" def="+ac.defaultState()+" states="+ac.states().size());
                            if(!ac.states().isEmpty()){var s=ac.states().get(0);System.out.println("PROBE STATE "+s.name()+" anims="+s.animations().size()+" trans="+s.transitions().size()+" entry="+s.onEntry().size()+" exit="+s.onExit().size()+" sound="+s.soundEffects().size()+" shortest="+s.blendViaShortestPath());}
                            break;
                        }
                        break;
                    }
                }
            }
        }
    }
}
