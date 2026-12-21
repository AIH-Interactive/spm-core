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
            assertEquals(-2f/16,a.pose().translationAt(0,0));
            assertEquals(0,a.pose().rotationAt(0,2),1e-6);
            assertSame(a,session.sample(0,0,input,token));
            assertEquals(-3f/16,session.sample(0,1,input,token).pose().translationAt(0,0));
            assertThrows(IllegalArgumentException.class,()->session.sample(1,2,Map.of("isSneaking",1d),token));
            var b=session.sample(1,3,input,token).pose();
            assertEquals(-3f/16,b.translationAt(0,0));
            assertEquals(2,b.scaleAt(0,0));
        }
        assertEquals(0,budget.used());
    }

    @Test void itemPoseInputsScaleAndPhysics() throws Exception {
        String js="""
            let b;
            function init(e,m){ b=m.getBone("base"); b.physicalize(16,0,1,0,0); }
            function update(e,m){
                if(e.getPose()!=="swimming" || !m.isFirstPerson()) throw "pose";
                if(e.getMainHandItem().isEmpty() || e.getInventoryItem(2).getId()!==7) throw "item";
                b.setScale(e.getHeadPitch()+e.getInput("extra"));
                b.setRotationZ(e.getAge()*20);
            }
            """;
        var budget=new ResourceBudget(8<<20);
        var input=Map.of("pose_swimming",1d,"is_first_person",1d,"main_hand_empty",0d,
                         "inventory_2_id",7d,"head_pitch",2d,"extra",1d);
        var token=new CancellationToken();
        try(var result=box(budget);var session=new RemakeSession(result.models().get(0).asset(),js,budget)) {
            session.sample(0,0,input,token);
            var frame=session.sample(1,1,input,token);
            assertEquals(3,frame.pose().scaleAt(0,2));
            assertEquals(Math.toRadians(1),frame.pose().rotationAt(0,2),1e-6);
            assertEquals(frame.pose().rotationAt(0,2),session.sample(1,2,input,token).pose().rotationAt(0,2));
        }
        assertEquals(0,budget.used());
    }

    @Test void boneArrayIterationAndRegistry() throws Exception {
        String js="""
            let bones;
            function init(e,m){ bones=[m.getBone("base")]; }
            function update(e,m){
                if(e.getLeftHandItem().getItem()!=="minecraft:apple") throw "item";
                for(let i=0;i<bones.length;i++){ bones[i].setScale(3); }
            }
            """;
        var budget=new ResourceBudget(8<<20);
        try(var result=box(budget);var session=new RemakeSession(result.models().get(0).asset(),js,budget,
                Map.of(5L,"minecraft:apple"))) {
            var frame=session.sample(0,0,Map.of("left_hand_item_id",5d),new CancellationToken());
            assertEquals(3,frame.pose().scaleAt(0,0));
        }
        assertEquals(0,budget.used());
    }

    @Test void equipmentAndNestedKeyframes() throws Exception {
        String js="""
            var slots,frames;
            function init(e,m){
                slots=[m.getBone("builtin_cape_body")]
                frames=[[0,1],[1,2]]
                for(var i in slots) { slots[i].setScale(frames[1][1]); }
            }
            function update(e,m){
                switch(e.getPose()){
                    case "swimming": m.getBone("base").setVisible(false);break;
                    default: m.getBone("base").setVisible(true);
                }
            }
            """;
        var budget=new ResourceBudget(8<<20);
        try(var result=box(budget);var session=new RemakeSession(result.models().get(0).asset(),js,budget)) {
            var token=new CancellationToken();
            assertTrue(session.sample(0,0,Map.of("pose_swimming",1d),token).pose().ownHidden()[0]);
            assertEquals(2,session.equipmentPose().scaleAt(RemakeSession.equipmentNames().indexOf("builtin_cape_body"),0));
            assertFalse(session.sample(1,0,Map.of(),token).pose().ownHidden()[0]);
        }
        assertEquals(0,budget.used());
    }

    @Test void signedZeroDoesNotDisableArmAnimation() throws Exception {
        String js="""
            function update(e,m) {
                let arm=m.getBone("left_arm");
                if (arm.getRotationY() == 0 && -0 === 0 && 0 == false) m.getBone("base").setScale(2);
            }
            """;
        var budget=new ResourceBudget(8<<20);
        try(var result=box(budget);var session=new RemakeSession(result.models().get(0).asset(),js,budget)) {
            assertEquals(2,session.sample(0,0,Map.of(),new CancellationToken()).pose().scaleAt(0,0));
        }
    }

    @Test void noHostEscapeOrUnboundedLoop() throws Exception {
        var budget=new ResourceBudget(8<<20);
        try (var result=box(budget)) {
            for (String body:List.of("for(;;) {}","while(true) {}","Java.type('java.lang.System');","m.getClass();")) {
                try (var session=new RemakeSession(result.models().get(0).asset(),
                        "function update(e,m){"+body+"}",budget)) {
                    assertThrows(IllegalArgumentException.class,()->session.sample(0,0,Map.of(),new CancellationToken()));
                }
            }
        }
        assertEquals(0,budget.used());
    }
}
