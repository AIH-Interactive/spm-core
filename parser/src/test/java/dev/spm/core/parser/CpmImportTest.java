package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.render.cpu.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CpmImportTest {
    private static final String GEO = """
        {"format_version":"1.16.5","minecraft:geometry":[{"description":{"identifier":"geometry.body",
        "texture_width":32,"texture_height":32},"bones":[{"name":"root","cubes":[
        {"origin":[0,0,0],"size":[1,1,1],"uv":[0,0]}]},
        {"name":"tip","parent":"root","locators":{"held":[1,2,3]}}]}]}
        """;
    private final ResourceBudget budget = new ResourceBudget(8L << 20);
    private final List<String> opened = new ArrayList<>();

    private ImportResult parse(String json) throws IOException {
        var source = new ModelSource("fixture",new ResourceKey("pack/model.json"),key -> {
            opened.add(key.path());
            String data = switch (key.path()) {
                case "pack/model.json" -> json;
                case "pack/a.json","pack/b.geo.json" -> GEO;
                case "pack/arm.json" -> GEO.replace("root","right_arm_c");
                case "pack/extra.json" -> GEO.replace("root","tip_c").replace("\"tip\"","\"decoration\"")
                        .replace("\"parent\":\"tip_c\"","\"parent\":\"root\"");
                default -> throw new FileNotFoundException(key.path());
            };
            return new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
        });
        return new SpmModelParser().importModel(new ImportRequest(source, FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()));
    }

    @Test void impliedArmUsesHostParameterAndFirstPersonMask() throws Exception {
        try(var result=parse("""
                {"parts":[{"name":"arm.json"}],"skeleton":{"type":"biped","param":{"arm_interval":12}}}
                """)) {
            var doc=result.models().get(0).asset().document();
            int host=doc.skeleton().parent(0);
            assertEquals(2,host);
            assertEquals(6f/16,doc.skeleton().pivot(host,0));
            assertTrue(dev.spm.core.format.cpm.CpmDefinition.from(doc).rightArm().contains(1));
        }
    }

    @Test void impliedLimbAnchorsMatchBedrockChildPivotSide() throws Exception {
        String geo = """
            {"format_version":"1.16.5","minecraft:geometry":[{"description":{"identifier":"geometry.limbs",
            "texture_width":32,"texture_height":32},"bones":[
            {"name":"left_arm_c","pivot":[3,17.5,0],"cubes":[{"origin":[2,8.5,-1],"size":[2,9,2],"uv":[0,0]}]},
            {"name":"right_arm_c","pivot":[-3,17.5,0],"cubes":[{"origin":[-4,8.5,-1],"size":[2,9,2],"uv":[0,0]}]},
            {"name":"left_leg_c","pivot":[2,9,0],"cubes":[{"origin":[1,0,-1],"size":[2,9,2],"uv":[0,0]}]},
            {"name":"right_leg_c","pivot":[-2,9,0],"cubes":[{"origin":[-3,0,-1],"size":[2,9,2],"uv":[0,0]}]}
            ]}]}
            """;
        String manifest = """
            {"parts":[{"name":"limbs.json"}],"skeleton":{"type":"biped","param":{
            "arm_interval":6,"arm_pivot_height":17.5,"leg_interval":4,"leg_length":9}}}
            """;
        var source = new ModelSource("limbs",new ResourceKey("pack/model.json"),key -> switch (key.path()) {
            case "pack/model.json" -> new ByteArrayInputStream(manifest.getBytes(StandardCharsets.UTF_8));
            case "pack/limbs.json" -> new ByteArrayInputStream(geo.getBytes(StandardCharsets.UTF_8));
            default -> throw new FileNotFoundException(key.path());
        });
        try(var result=new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()))) {
            var rig=result.models().get(0).asset().document().skeleton();
            for (String limb : List.of("left_arm","right_arm","left_leg","right_leg")) {
                int child=rig.names().indexOf(limb+"_c");
                int anchor=rig.parent(child);
                assertTrue(anchor>=0,limb+" anchor missing");
                assertEquals(limb,rig.names().get(anchor));
                assertEquals(rig.pivot(child,0),rig.pivot(anchor,0),1e-6f,limb+" X pivot must match child");
                assertEquals(rig.pivot(child,1),rig.pivot(anchor,1),1e-6f,limb+" Y pivot must match child");
                assertEquals(rig.pivot(child,2),rig.pivot(anchor,2),1e-6f,limb+" Z pivot must match child");
            }
        }
        assertEquals(0,budget.used());
    }

    @Test void commentsAliasesAndLastMemberAreScopedToCpm() throws Exception {
        try (var result=parse("""
                {"name":"test","url":"https://example.org", // author note
                 "accessory":true,"addons":{"root":"helmet"},
                 "parts":[{"name":"a","texture":"first","texture":"second"}]}
                """)) {
            var doc=result.models().get(0).asset().document();
            assertEquals("pack/second.png",doc.materials().get(0).resources().get(0).path());
            assertEquals("helmet",dev.spm.core.format.cpm.CpmDefinition.attachments(doc).get(0).slot());
        }
        assertEquals(0,budget.used());
    }

    @Test void explicitDefaultHasNoCustomGeometry() throws Exception {
        try (var result=parse("""
                {"modelId":"default","modelName":"Default"}
                """)) {
            var doc=result.models().get(0).asset().document();
            assertEquals("cpm-legacy",doc.sourceFormat());
            assertTrue(doc.meshes().isEmpty());
        }
        assertEquals(0,budget.used());
    }

    @Test void remakeCanLinkToLaterPart() throws Exception {
        try(var result=parse("""
                {"parts":[{"name":"extra.json"},{"name":"a.json"}],"skeleton":{"type":"biped"}}
                """)) {
            var rig=result.models().get(0).asset().document().skeleton();
            assertEquals(3,rig.parent(0));
            assertEquals(2,rig.parent(1));
        }
        assertEquals(0,budget.used());
    }

    @Test void remakeCombinesPartsAndRemapsEveryIndex() throws Exception {
        try (var result = parse("""
                {"skeleton":{"type":"biped","left_arm":["root"],"right_arm":["1/tip"]},"parts":[{"name":"a.json","texture":"a.png"},
                {"name":"b.geo.json","texture":"b.png","double_face":true}]}
                """)) {
            assertEquals(1,result.models().size());
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-remake",doc.sourceFormat());
            var definition = dev.spm.core.format.cpm.CpmDefinition.from(doc);
            assertEquals(Set.of(0,1,2,3),definition.leftArm());
            assertEquals(Set.of(3),definition.rightArm());
            assertTrue(definition.parts().get(1).doubleSided());
            assertEquals(4,doc.skeleton().boneCount());
            assertEquals(2,doc.skeleton().parent(3));
            assertEquals(3,doc.locators().get(1).boneIndex());
            assertEquals(2,doc.meshes().get(1).vertices().boneIndices()[0]);
            assertEquals(2,doc.meshes().get(1).faces().get(0).boneIndex());
            assertEquals(1,doc.meshes().get(1).materialIndex());
            assertEquals("pack/b.png",doc.materials().get(1).resources().get(0).path());
            assertEquals(List.of("pack/model.json","pack/a.json","pack/b.geo.json"),opened);
            assertFalse(result.diagnostics().isEmpty());
            var mesh = MeshCompiler.compile(MeshSource.fromDocument(doc),
                    new CompileOptions(0,0,new PageLimits(1,2,128,16,256),16,4,false),
                    budget,new CancellationToken());
            var frame = BoneEvaluator.evaluate(doc.skeleton(),doc.bindPose());
            boolean[] visible = frame.visible();
            assertEquals(72, DrawPlanner.plan(mesh,i -> visible[i],DrawFilter.ALL,
                    new DrawPlanner.Options(0,false,true)).indexCount());
        }
        assertEquals(0,budget.used());
    }

    @Test void missingSecondPartRollsBack() {
        var failure = assertThrows(ModelImportException.class, () -> parse("""
                {"parts":[{"name":"a.json"},{"name":"missing.json"}],"skeleton":{}}
                """));
        assertEquals(ImportErrorCode.SOURCE_IO,failure.diagnostic().code());
        assertEquals("pack/missing.json",failure.diagnostic().resource().path());
        assertEquals(0,budget.used());
    }

    @Test void traversalAndAmbiguityFailBeforeOpeningParts() {
        for (String json : List.of("""
                {"skeleton":{},"parts":[{"name":"../escape.json"}]}
                ""","""
                {"skeleton":{},"parts":[{"name":"a.json"}],"bones":[]}
                """)) {
            opened.clear();
            var failure = assertThrows(ModelImportException.class,() -> parse(json));
            assertEquals(ImportErrorCode.MALFORMED_INPUT,failure.diagnostic().code());
            assertEquals(List.of("pack/model.json"),opened);
            assertEquals(0,budget.used());
        }
    }
    @Test void legacyKeepsFractionalTexelsAndOmitsDegenerateSides() throws Exception {
        try (var result=parse("""
                {"modelId":"plane","textureSize":[16,16],"bones":[{"id":"base",
                 "boxes":[{"coordinates":[0,0,0,2.5,3,0],"textureOffset":[2,3]}]}]}
                """)) {
            var mesh=result.models().get(0).asset().document().meshes().get(0);
            assertEquals(6,mesh.indexCount());
            assertEquals("north",mesh.faces().get(0).direction());
            assertArrayEquals(new float[]{2f/16,3f/16,4.5f/16,3f/16,4.5f/16,6f/16,2f/16,6f/16},mesh.uvs());
        }
    }

    @Test void legacyBoxesUseLocalCoordinatesAndExplicitGrid() throws Exception {
        try (var result = parse("""
                {"modelId":"box","bones":[{"id":"base","position":[1,2,3],"textureSize":[32,16],
                 "boxes":[{"coordinates":[0,0,0,2,3,4],"textureOffset":[0,0]}]},
                 {"id":"child","parent":"base","position":[2,0,0]}]}
                """)) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-legacy",doc.sourceFormat());
            assertEquals(36,doc.meshes().get(0).indexCount());
            assertEquals(3f/16,doc.skeleton().pivot(1,0));
            assertEquals(32,doc.materials().get(0).textureWidth());
            assertEquals(2f/16,doc.meshes().get(0).bounds().minY());
        }
        assertEquals(0,budget.used());
    }

    private ImportResult project(String config, String extra) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new java.util.zip.ZipOutputStream(bytes)) {
            zip.putNextEntry(new java.util.zip.ZipEntry("config.json"));
            zip.write(config.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry(extra));
            zip.write(42);
            zip.closeEntry();
        }
        var source = new ModelSource("test",new ResourceKey("sample.cpmproject"),
                key -> new ByteArrayInputStream(bytes.toByteArray()));
        return new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()));
    }

    @Test void projectReadsNestedElementsAndOwnedTexture() throws Exception {
        try (var result = project("""
                {"version":1,"elements":[{"id":"head","show":true,"children":[
                 {"name":"hat","size":{"x":2,"y":3,"z":4},"children":[{"name":"badge"}]}]}]}
                ""","skin.png")) {
            var doc = result.models().get(0).asset().document();
            assertEquals("cpm-modern",doc.sourceFormat());
            assertEquals(72,doc.meshes().get(0).indexCount());
            assertEquals(1,doc.skeleton().parent(2));
            try (var skin = result.resources().open(new ResourceKey("skin.png"))) {
                assertEquals(42,skin.read());
            }
        }
        assertEquals(0,budget.used());
    }

    @Test void unsafeOrAmbiguousArchiveRollsBack() {
        for (var name : List.of("../skin.png","CONFIG.JSON")) {
            var error = assertThrows(ModelImportException.class,() -> project("{}",name));
            assertEquals(ImportErrorCode.MALFORMED_INPUT,error.diagnostic().code());
            assertEquals(0,budget.used());
        }
    }

    @Test void bareBonesOrPartsDoNotClaimGenericJson() {
        for (var json : List.of("{\"bones\":[]}","{\"parts\":[]}")) {
            var error = assertThrows(ModelImportException.class,() -> parse(json));
            assertEquals(ImportErrorCode.UNSUPPORTED_FORMAT,error.diagnostic().code());
            assertEquals(0,budget.used());
        }
    }
    @Test void combinedPackageBytesAreBounded() {
        String root = """
                {"parts":[{"name":"a.json"},{"name":"b.geo.json"}],"skeleton":{}}
                """;
        var source = new ModelSource("test",new ResourceKey("model.json"),key ->
                new ByteArrayInputStream((key.path().equals("model.json") ? root : GEO).getBytes(StandardCharsets.UTF_8)));
        var policy = new DecodePolicy(root.length()+GEO.length(),1<<20,1000,4096,32);
        var error = assertThrows(ModelImportException.class,() -> new SpmModelParser().importModel(
                new ImportRequest(source,FormatHint.AUTO,policy,budget,new CancellationToken())));
        assertEquals(ImportErrorCode.INPUT_LIMIT,error.diagnostic().code());
        assertEquals("b.geo.json",error.diagnostic().resource().path());
        assertEquals(0,budget.used());
    }

    @Test void cancellationDuringPartReadRetiresPackage() {
        var token = new CancellationToken();
        var source = new ModelSource("test",new ResourceKey("model.json"),key -> {
            if (!key.path().equals("model.json")) token.cancel();
            return new ByteArrayInputStream("""
                    {"parts":[{"name":"a.json"}],"skeleton":{}}
                    """.getBytes(StandardCharsets.UTF_8));
        });
        var error = assertThrows(ModelImportException.class,() -> new SpmModelParser().importModel(
                new ImportRequest(source,FormatHint.AUTO,DecodePolicy.conservative(),budget,token)));
        assertEquals(ImportErrorCode.CANCELLED,error.diagnostic().code());
        assertEquals(0,budget.used());
    }

    @Test void projectStreamPinsBudgetBeyondResult() throws Exception {
        InputStream stream;
        try (var result = project("""
                {"version":1,"elements":[{"id":"head","show":true,"children":[{"name":"hat"}]}]}
                ""","skin.png")) {
            stream = result.resources().open(new ResourceKey("skin.png"));
        }
        try (stream) {
            assertTrue(budget.used()>0);
            assertEquals(42,stream.read());
        }
        assertEquals(0,budget.used());
    }
}
