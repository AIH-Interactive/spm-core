package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.codec.hash.Blake3;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImageChunkTest {
    @Test void packedDimensionsDoNotChangeTheHashedBytes() throws Exception {
        for (String encoding : List.of("WEBP", "AVIF")) {
            var budget = new ResourceBudget(32);
            byte[] source = {1, 2, 3};
            var chunk = new ChunkInfo("image", encoding, 0, 3, (4096 << 16) | 2048,
                    0, 0, 0, Blake3.hash(source));
            try (var container = new AssetContainer(source, budget.reserve(3), new byte[16], "",
                    new ContainerVersion(0, 1, 2, "unstable"), "image", Map.of(),
                    Map.of("image", chunk), List.of(chunk), "image", 0, 0, 3)) {
                var token = new CancellationToken();
                var small = new DecodePolicy(32, (32L << 20) - 1, 1, 1, 1);
                assertThrows(MxcFormatException.class, () -> container.readLogical("image", small, budget, token));
                var exact = new DecodePolicy(32, 32L << 20, 1, 1, 1);
                try (var payload = container.readLogical("image", exact, budget, token)) {
                    assertArrayEquals(source, payload.bytes());
                    assertEquals(6, budget.used());
                }
                source[0] ^= 1;
                assertThrows(MxcFormatException.class, () -> container.readLogical("image", exact, budget, token));
                assertEquals(3, budget.used());
            }
            assertEquals(0, budget.used());
        }
    }
}
