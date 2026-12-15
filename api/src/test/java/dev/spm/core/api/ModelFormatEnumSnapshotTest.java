package dev.spm.core.api;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Pins the public enum vocabulary consumed by hosts; additions are deliberate API changes. */
class ModelFormatEnumSnapshotTest {
    @Test void mxcFormatAndSourceKindArePublishedWithoutMovingExistingOrdinals() {
        assertEquals(List.of("AUTO", "YSM", "YSM_PAYLOAD", "BEDROCK", "BBMODEL", "V3D", "GLTF", "GLB", "FIGURA", "YSM_V3"),
                names(FormatHint.values()));
        assertEquals(9, FormatHint.YSM_V3.ordinal());
        assertEquals(List.of("YSM_MANIFEST", "YSM_LEGACY_ARCHIVE", "YSM_COMPILED_WIRE", "FIGURA_AVATAR", "FIGURA_NBT",
                        "BBMODEL_PROJECT", "BBMODEL_PACK", "BEDROCK_PACK", "GLTF_GLB", "V3D_PACKAGE", "UNKNOWN",
                        "YSM_V3_CONTAINER"), names(ModelSourceKind.values()));
        assertEquals(11, ModelSourceKind.YSM_V3_CONTAINER.ordinal());
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }
}
