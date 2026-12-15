package dev.spm.core.format.ysm;

import dev.spm.core.api.ResourceKey;
import java.util.*;

/**
 * Typed ownership of the non-runtime media carried by {@link YsmImportResult}.
 * Binary payloads live in the import's one budgeted resource store; every record here only
 * refers to them through {@link ResourceKey}. Encoding, image size and frame count are authored
 * wire metadata, not guesses from the bytes. Optional first/last page and authored hashes are
 * retained verbatim when the wire's version provides them.
 */
public final class YsmAssetBundle {
    public enum ImageEncoding { RGBA, PNG, JPG, WEBP, AVIF }

    /** @param contentHash optional authored hash, not a re-hash of {@code bytes} */
    public record Audio(ResourceKey bytes, byte[] contentHash) {
        public Audio { Objects.requireNonNull(bytes, "bytes"); contentHash = contentHash == null ? null : contentHash.clone(); }
        @Override public byte[] contentHash() { return contentHash == null ? null : contentHash.clone(); }
        @Override public boolean equals(Object o) {
            return o instanceof Audio a && bytes.equals(a.bytes) && Arrays.equals(contentHash, a.contentHash);
        }
        @Override public int hashCode() { return 31 * bytes.hashCode() + Arrays.hashCode(contentHash); }
    }

    /** @param hashes authored wire hashes by locale; anything not on the wire stays absent */
    public record Languages(Map<String, Map<String, String>> entries, Map<String, byte[]> hashes) {
        public Languages {
            var copy = new LinkedHashMap<String, Map<String, String>>();
            entries.forEach((locale, strings) -> copy.put(locale, Collections.unmodifiableMap(new LinkedHashMap<>(strings))));
            entries = Collections.unmodifiableMap(copy);
            var hcopy = new LinkedHashMap<String, byte[]>();
            hashes.forEach((locale, hash) -> hcopy.put(locale, hash.clone()));
            hashes = Collections.unmodifiableMap(hcopy);
        }
        public boolean isEmpty() { return entries.isEmpty() && hashes.isEmpty(); }
        @Override public Map<String, byte[]> hashes() {
            var copy = new LinkedHashMap<String, byte[]>();
            hashes.forEach((locale, hash) -> copy.put(locale, hash.clone()));
            return Collections.unmodifiableMap(copy);
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Languages l) || !entries.equals(l.entries) || !hashes.keySet().equals(l.hashes.keySet())) return false;
            for (var h : hashes.entrySet()) if (!Arrays.equals(h.getValue(), l.hashes.get(h.getKey()))) return false;
            return true;
        }
        @Override public int hashCode() {
            int sum = entries.hashCode();
            for (var h : hashes.entrySet()) sum += h.getKey().hashCode() ^ Arrays.hashCode(h.getValue());
            return sum;
        }
    }

    /**
     * @param frameCount optional (legacy/modern pre-v23 have no authored frame count)
     * @param firstPage,lastPage optional encoded audio range for the corresponding sound key
     */
    public record Image(ResourceKey bytes, int width, int height, ImageEncoding encoding, Integer frameCount) {
        public Image { Objects.requireNonNull(bytes, "bytes"); Objects.requireNonNull(encoding, "encoding"); }
    }
    public record AudioPages(ResourceKey raw) { public AudioPages { Objects.requireNonNull(raw, "raw"); } }

    private final Map<String, Audio> sounds;
    private final Map<String, byte[]> hashes;
    private final Map<String, AudioPages> pages;
    private final Languages languages;
    private final Map<String, Image> avatars, gui;

    YsmAssetBundle(Map<String, Audio> sounds, Map<String, byte[]> soundHashes, Map<String, AudioPages> pages,
                   Languages languages, Map<String, Image> avatars, Map<String, Image> gui) {
        this.sounds = Collections.unmodifiableMap(new LinkedHashMap<>(sounds));
        var ownedHashes = new LinkedHashMap<String, byte[]>();
        soundHashes.forEach((name, value) -> ownedHashes.put(name, value.clone()));
        this.hashes = Collections.unmodifiableMap(ownedHashes);
        this.pages = Collections.unmodifiableMap(new LinkedHashMap<>(pages));
        this.languages = languages;
        this.avatars = Collections.unmodifiableMap(new LinkedHashMap<>(avatars));
        this.gui = Collections.unmodifiableMap(new LinkedHashMap<>(gui));
    }
    public Map<String, Audio> sounds() { return sounds; }
    /** Separate authored hash map: hash records do not imply that an audio payload exists. */
    public Map<String, byte[]> soundHashes() {
        var copy = new LinkedHashMap<String, byte[]>();
        hashes.forEach((name, hash) -> copy.put(name, hash.clone()));
        return Collections.unmodifiableMap(copy);
    }
    public Map<String, AudioPages> audioPages() { return pages; }
    public Languages languages() { return languages; }
    public Map<String, Image> avatars() { return avatars; }
    /** {@code gui_foreground}, {@code gui_background} (where authored) and {@code thumb-button}/{@code thumb-icon}. */
    public Map<String, Image> gui() { return gui; }
    public boolean isEmpty() { return sounds.isEmpty() && hashes.isEmpty() && languages.isEmpty() && avatars.isEmpty() && gui.isEmpty(); }
}
