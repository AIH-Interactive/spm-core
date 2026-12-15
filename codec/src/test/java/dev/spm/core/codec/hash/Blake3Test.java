package dev.spm.core.codec.hash;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Blake3Test {
    @Test void passesEveryOfficialDefaultHashVector() throws Exception {
        String json;
        try (var input = Blake3Test.class.getResourceAsStream("blake3-official-vectors.json")) {
            assertNotNull(input, "official vector fixture is missing");
            json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher cases = Pattern.compile("\\{\\s*\"input_len\":\\s*(\\d+),\\s*\"hash\":\\s*\"([0-9a-f]+)\"").matcher(json);
        int checked = 0;
        while (cases.find()) {
            int length = Integer.parseInt(cases.group(1));
            byte[] input = new byte[length];
            for (int i = 0; i < length; i++) input[i] = (byte) (i % 251);
            byte[] expected = java.util.HexFormat.of().parseHex(cases.group(2).substring(0, 64));
            assertArrayEquals(expected, Blake3.hash(input), "official vector length " + length);
            assertEquals(cases.group(2).substring(0, 64), Blake3.hashHex(input.clone()));
            checked++;
        }
        assertEquals(35, checked, "all official length vectors");
    }

    @Test void streamsEverySplitAndOfficialVector() throws Exception {
        String json;
        try (var input = Blake3Test.class.getResourceAsStream("blake3-official-vectors.json")) {
            assertNotNull(input);
            json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher cases = Pattern.compile("\\{\\s*\"input_len\":\\s*(\\d+),\\s*\"hash\":\\s*\"([0-9a-f]+)\"").matcher(json);
        int checked = 0;
        while (cases.find()) {
            int length = Integer.parseInt(cases.group(1));
            byte[] input = new byte[length];
            for (int i = 0; i < length; i++) input[i] = (byte) (i % 251);
            for (int step : new int[]{1, 2, 7, 63, 64, 65, 511, 512, 1023, 1024, 1025, 65537}) {
                var hash = Blake3.newHasher();
                for (int i = 0; i < length; i += step) {
                    int n = Math.min(step, length - i);
                    hash.update(input, i, n);
                    // Repeated calls on a slice of the same update must not consume it twice.
                }
                String hx = java.util.HexFormat.of().formatHex(hash.digest());
                assertTrue(hx.equals(cases.group(2).substring(0, 64)), "streamed vector length " + length + " step " + step);
                assertArrayEquals(hash.digest(), Blake3.hash(input));
            }
            checked++;
        }
        assertEquals(35, checked);
        byte[] a = new byte[1025]; for (int i=0;i<a.length;i++) a[i]=(byte)i;
        assertThrows(IndexOutOfBoundsException.class, () -> Blake3.newHasher().update(a, 1, 1025));
        assertEquals(Blake3.HASH_SIZE, Blake3.newHasher().update(a, 0, 0).digest().length);
    }

    @Test void hashesSubrangesAndCanonicalEmptyDigest() {
        byte[] buffer = "prefix--the quick brown fox jumps over the lazy dog--suffix".getBytes(StandardCharsets.UTF_8);
        byte[] slice = java.util.Arrays.copyOfRange(buffer, 8, buffer.length - 8);
        assertArrayEquals(Blake3.hash(slice), Blake3.hash(buffer, 8, slice.length));
        assertEquals("af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262",
                Blake3.hashHex(new byte[0]));
        assertNotEquals(Blake3.hashHex(new byte[1023]), Blake3.hashHex(new byte[1024]));
        assertThrows(IndexOutOfBoundsException.class, () -> Blake3.hash(buffer, 1, buffer.length));
        assertThrows(NullPointerException.class, () -> Blake3.hash(null));
    }
}
