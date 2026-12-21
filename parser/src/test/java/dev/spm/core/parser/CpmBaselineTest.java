package dev.spm.core.parser;

import dev.spm.core.api.*;
import dev.spm.core.render.cpu.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CpmBaselineTest {
    private final ResourceBudget budget = new ResourceBudget(8L << 20);
    private final CancellationToken token = new CancellationToken();

    private byte[] fixture(String file) throws IOException {
        try (var in = Objects.requireNonNull(getClass().getResourceAsStream("/cpm/" + file))) {
            return in.readAllBytes();
        }
    }

    private byte[] archive(Map<String,byte[]> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(bytes)) {
            for (var item : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(item.getKey()));
                out.write(item.getValue());
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private ImportResult load(String path, Map<String,byte[]> entries) throws IOException {
        byte[] bytes = archive(entries);
        var source = new ModelSource("unit",new ResourceKey(path),key -> {
            if (!key.path().equals(path)) throw new AssertionError("Unexpected host read");
            return new ByteArrayInputStream(bytes);
        });
        return new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,token));
    }

    @Test void resolveOnlyUnambiguousImageAliasesInArchive() throws Exception {
        var files=new HashMap<String,byte[]>();
        files.put("root/model.json","""
                {"modelId":"alias","bones":[{"id":"head_c","texture":"tex.eyes",
                 "boxes":[{"coordinates":[0,0,0,2,2,2]}]}]}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        files.put("root/art/Blue.Eyes.JPG",new byte[]{1});
        try (var result=load("model.zip",files)) {
            var mat=result.models().get(0).asset().document().materials().get(0);
            assertEquals("root/art/Blue.Eyes.JPG",mat.resources().get(0).path());
            assertEquals(64,mat.textureWidth());
        }
        files.put("root/art/Red.Eyes.bmp",new byte[]{2});
        assertThrows(ModelImportException.class,()->load("model.zip",files));
        assertEquals(0,budget.used());
    }

    @Test void equivalentBoxes() throws Exception {
        for (String series : List.of("legacy","remake","modern")) {
            var entries = new LinkedHashMap<String,byte[]>();
            boolean modern = series.equals("modern");
            if (modern) entries.put("config.json",fixture("modern/config.json"));
            else entries.put("outer/model.json",fixture(series+"/model.json"));
            if (series.equals("remake")) {
                entries.put("outer/body.json",fixture("remake/body.json"));
                entries.put("outer/animation.js","throw new Error()".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            try (var result = load(modern?"box.cpmproject":"box.zip",entries)) {
                var doc = result.models().get(0).asset().document();
                assertEquals("cpm-"+series,doc.sourceFormat());
                assertTrue(result.summary().isPresent());
                var box = doc.meshes().get(0);
                assertEquals(new ModelDocument.Bounds(-.125f,0,0,0,.125f,.125f),box.bounds());
                assertEquals(24,box.vertices().vertexCount());
                assertEquals(36,box.indexCount());
                var compiled = MeshCompiler.compile(MeshSource.fromDocument(doc),
                        new CompileOptions(0,0,new PageLimits(4,1,128,16,512),16,4,false),budget,token);
                float[] root = {1,0,0,0,0,1,0,0,0,0,1,0,1,0,0,1};
                try (var work = new BoneWorkspace(doc.skeleton().boneCount(),budget);
                     var frame = BoneEvaluator.evaluateInto(doc.skeleton(),doc.bindPose(),root,work,token)) {
                    var plan = DrawPlanner.plan(compiled,frame::visible,DrawFilter.ALL,new DrawPlanner.Options(0,false,true));
                    assertEquals(1,plan.commands().size());
                    assertEquals(36,plan.indexCount());
                    var matrix = java.nio.FloatBuffer.allocate(16);
                    frame.copyTransformsTo(box.vertices().boneIndices()[0],1,matrix);
                    assertEquals(.875f,matrix.get(12)+box.bounds().minX());
                }
            }
            assertEquals(0,budget.used());
        }
    }

    @Test void ambiguousAndUnrelatedArchives() throws Exception {
        byte[] model = fixture("legacy/model.json");
        assertThrows(ModelImportException.class,() -> load("test.zip",Map.of("one/model.json",model,"two/model.json",model)));
        var failure = assertThrows(ModelImportException.class,() -> load("test.zip",Map.of("photo.png",model)));
        assertEquals(ImportErrorCode.UNSUPPORTED_FORMAT,failure.diagnostic().code());
        assertEquals(0,budget.used());
    }
}
