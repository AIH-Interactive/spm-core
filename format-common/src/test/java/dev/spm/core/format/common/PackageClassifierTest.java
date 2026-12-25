package dev.spm.core.format.common;

import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.ResourceKey;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The three archive behaviours that cost real models when they were missing: local-code-page entry
 * names, Windows separators, and a single wrapper directory.
 */
final class PackageClassifierTest {
    private static Set<ResourceKey> keys(String... names) {
        var keys = new LinkedHashSet<ResourceKey>();
        for (String name : names) keys.add(new ResourceKey(name));
        return keys;
    }
    private static byte[] zip(Charset charset, String... names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, charset)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(new byte[] {1, 2, 3});
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test void everyContainerShapeHasItsOwnKind() {
        assertEquals(ModelSourceKind.YSM_MANIFEST, PackageClassifier.classify(keys("ysm.json", "main.json")));
        assertEquals(ModelSourceKind.YSM_LEGACY_ARCHIVE, PackageClassifier.classify(keys("main.json", "arm.json", "skin.png")));
        assertEquals(ModelSourceKind.FIGURA_AVATAR, PackageClassifier.classify(keys("avatar.json", "model.bbmodel")));
        assertEquals(ModelSourceKind.FIGURA_NBT, PackageClassifier.classify(keys("avatar.nbt")));
        assertEquals(ModelSourceKind.BBMODEL_PROJECT, PackageClassifier.classify(keys("hero.bbmodel")));
        assertEquals(ModelSourceKind.BBMODEL_PACK, PackageClassifier.classify(keys("hero.bbmodel", "skin.png")));
        assertEquals(ModelSourceKind.BEDROCK_PACK, PackageClassifier.classify(keys("model.geo.json")));
        assertEquals(ModelSourceKind.GLTF_GLB, PackageClassifier.classify(keys("scene.glb")));
        assertEquals(ModelSourceKind.V3D_PACKAGE, PackageClassifier.classify(keys("v3d.json", "integrity.json")));
        assertEquals(ModelSourceKind.YSM_COMPILED_WIRE, PackageClassifier.classify(keys("v32.wire")));
        assertEquals(ModelSourceKind.UNKNOWN, PackageClassifier.classify(keys("readme.txt")));
        assertEquals(ModelSourceKind.UNKNOWN, PackageClassifier.classify(keys()));
    }

    @Test void priorityFollowsTheContainerNotTheIncidentalEntry() {
        // A V3D package carries a wire file, and a Figura avatar carries a project: the container wins.
        assertEquals(ModelSourceKind.V3D_PACKAGE,
                PackageClassifier.classify(keys("v3d.json", "source/wire.bin", "geometry/main.json")));
        assertEquals(ModelSourceKind.FIGURA_AVATAR,
                PackageClassifier.classify(keys("avatar.json", "a.bbmodel", "b.bbmodel", "skin.png")));
        assertEquals(ModelSourceKind.YSM_MANIFEST,
                PackageClassifier.classify(keys("ysm.json", "main.json", "arm.json")));
        // CPM archives containing auxiliary .geo.json or .bbmodel backups defer to FormatHint.AUTO.
        assertEquals(ModelSourceKind.UNKNOWN,
                PackageClassifier.classify(keys("model.json", "main_model.geo.json", "skin.png")));
        assertEquals(ModelSourceKind.UNKNOWN,
                PackageClassifier.classify(keys("pack/model.json", "pack/backup.bbmodel", "pack/skin.png")));
    }

    @Test void aSingleWrapperDirectoryIsStripped() throws IOException {
        assertEquals(Set.of(new ResourceKey("ysm.json"), new ResourceKey("main.json")),
                PackageClassifier.read(zip(StandardCharsets.UTF_8, "Pack/ysm.json", "Pack/main.json")).entries());
        assertEquals(ModelSourceKind.YSM_MANIFEST,
                PackageClassifier.read(zip(StandardCharsets.UTF_8, "Pack/ysm.json")).kind());
        // A root entry means the archive genuinely has a root; nothing is stripped.
        assertEquals(Set.of(new ResourceKey("a.png"), new ResourceKey("Pack/b.bbmodel")),
                PackageClassifier.read(zip(StandardCharsets.UTF_8, "a.png", "Pack/b.bbmodel")).entries());
    }

    @Test void backslashSeparatorsAreNormalized() throws IOException {
        var classified = PackageClassifier.read(zip(StandardCharsets.UTF_8, "model\\hero.bbmodel", "tex\\skin.png"));
        assertEquals(ModelSourceKind.BBMODEL_PACK, classified.kind());
        assertEquals(Set.of(new ResourceKey("model/hero.bbmodel"), new ResourceKey("tex/skin.png")),
                classified.entries());
    }

    @Test void localCodePageEntryNamesFallBackToGbk() throws IOException {
        var classified = PackageClassifier.read(zip(Charset.forName("GBK"), "模型/ysm.json", "模型/main.json"));
        assertEquals(ModelSourceKind.YSM_MANIFEST, classified.kind(),
                "an archive written in the system code page stays discoverable");
        assertEquals(Set.of(new ResourceKey("ysm.json"), new ResourceKey("main.json")), classified.entries(),
                "and the wrapper directory is still stripped after the fallback decode");
    }

    @Test void unreadableContainersAreRejectedRatherThanMisclassified() {
        assertThrows(IOException.class, () -> PackageClassifier.read(new byte[] {1, 2, 3}));
        assertThrows(IOException.class, () -> PackageClassifier.read(null));
    }
}
