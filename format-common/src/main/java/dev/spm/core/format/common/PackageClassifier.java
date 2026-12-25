package dev.spm.core.format.common;

import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.ResourceKey;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Classifies a model container from its entry names, before any importer decodes it.
 *
 * <p>Three behaviours here exist because their absence cost a real avatar or model pack:
 * <ul>
 *   <li><strong>Local-code-page entry names.</strong> Windows archivers write ZIP entry names in the
 *       system code page. A UTF-8 decode of such a name raises, which used to make the container
 *       undiscoverable before anything inspected it, so the scan retries with {@code GBK};</li>
 *   <li><strong>Backslash separators.</strong> A name authored with {@code \} is folded to {@code /}
 *       before classification, matching the archive importers and the script-key normalization;</li>
 *   <li><strong>A single wrapper directory.</strong> A pack zipped as {@code MyModel/ysm.json} is
 *       classified as if its entries were at the root, because that is how authors ship them and how
 *       the importers address them.</li>
 * </ul>
 *
 * <p>Classification reads <em>names only</em>: no entry content is inflated, so a zip bomb costs
 * nothing here. Names that would not be addressable at all ({@code ../x}, an absolute path, a control
 * character) are dropped from the returned entry set rather than throwing, because this call is
 * advisory: a container that is classified {@link ModelSourceKind#UNKNOWN} is still handed to the
 * importer, which owns the error the caller sees.
 */
public final class PackageClassifier {
    /**
     * A classification and the entry names it was derived from.
     *
     * @param kind    the classified container kind
     * @param entries addressable entry names after root stripping; never includes directories
     */
    public record Classified(ModelSourceKind kind, Set<ResourceKey> entries) {
        public Classified {
            if (kind == null) throw new IllegalArgumentException("Missing classified kind");
            entries = Set.copyOf(entries);
        }
    }

    private PackageClassifier() {}

    /** Classifies a set of archive entry names, after the same normalisation the ZIP scan applies. */
    public static ModelSourceKind classify(Set<ResourceKey> entries) {
        return classifyNames(paths(entries));
    }

    /**
     * Reads a ZIP container's central directory and classifies it.
     *
     * @throws IOException when the container is not a readable ZIP at all
     */
    public static Classified read(byte[] zip, DecodePolicy policy) throws IOException {
        if (zip == null || zip.length < 22) {
            throw new IOException("Not a ZIP container");
        }
        Set<String> names;
        try {
            names = scan(zip, policy, StandardCharsets.UTF_8);
        } catch (IOException | IllegalArgumentException malformedUtf8Name) {
            // An archive whose entry names were written in the local code page fails either as an
            // undecodable name (IllegalArgumentException) or as a bad local header, depending on
            // where the reader notices. Both mean the same thing here, so both retry as GBK.
            try {
                names = scan(zip, policy, gbk());
            } catch (IOException second) {
                second.addSuppressed(malformedUtf8Name);
                throw second;
            }
        }
        var stripped = stripRoot(names);
        var entries = new LinkedHashSet<ResourceKey>();
        // A name the API cannot address is not something an importer could open either; drop it here
        // rather than let a single stray entry hide the rest of the container.
        for (String name : stripped) {
            try {
                entries.add(new ResourceKey(name));
            } catch (IllegalArgumentException unaddressable) {
                // Advisory classification: the importer reports the real error if it matters.
            }
        }
        return new Classified(classifyNames(stripped), entries);
    }

    /** Convenience overload with the strict default limits. */
    public static Classified read(byte[] zip) throws IOException {
        return read(zip, DecodePolicy.conservative());
    }

    /** Lower-cased paths of the entries, which is all the rules below need. */
    private static Set<String> paths(Set<ResourceKey> entries) {
        var names = new LinkedHashSet<String>();
        for (ResourceKey key : entries) names.add(normalize(key.path()));
        return names;
    }

    private static Set<String> scan(byte[] zip, DecodePolicy policy, Charset charset) throws IOException {
        var names = new LinkedHashSet<String>();
        try (var in = new ZipInputStream(new ByteArrayInputStream(zip), charset)) {
            ZipEntry entry;
            int count = 0;
            while ((entry = in.getNextEntry()) != null) {
                if (++count > policy.maxEntries()) throw new IOException("ZIP entry limit exceeded");
                if (entry.isDirectory()) continue;
                String name = normalize(entry.getName());
                if (name.isEmpty()) continue;
                if (name.getBytes(StandardCharsets.UTF_8).length > policy.maxStringBytes()) {
                    throw new IOException("ZIP entry name limit exceeded");
                }
                names.add(name);
            }
        }
        return names;
    }

    /** Folds Windows separators so a name authored on either platform classifies identically. */
    private static String normalize(String name) {
        String folded = name.replace('\\', '/');
        while (folded.startsWith("./")) folded = folded.substring(2);
        while (folded.endsWith("/")) folded = folded.substring(0, folded.length() - 1);
        return folded;
    }

    private static Charset gbk() {
        try {
            return Charset.forName("GBK");
        } catch (RuntimeException unavailable) {
            // A JDK built without the extended charsets cannot fall back; use the platform default,
            // which is the same code page on the systems that produce these archives.
            return Charset.defaultCharset();
        }
    }

    /**
     * Drops a single directory that wraps every entry.
     *
     * <p>Only a wrapper that <em>all</em> entries share is removed, and only when no entry sits at the
     * root: {@code Model/a.png} plus {@code Model/b.bbmodel} becomes {@code a.png},
     * {@code b.bbmodel}, while {@code a.png} plus {@code Model/b.bbmodel} keeps both names, because
     * the archive genuinely has a root entry and stripping would change which file is which.
     */
    static Set<String> stripRoot(Set<String> names) {
        String wrapper = null;
        for (String name : names) {
            int slash = name.indexOf('/');
            if (slash < 0) return names;
            String first = name.substring(0, slash);
            if (wrapper == null) wrapper = first;
            else if (!wrapper.equals(first)) return names;
        }
        if (wrapper == null) return names;
        var stripped = new LinkedHashSet<String>();
        for (String name : names) stripped.add(name.substring(wrapper.length() + 1));
        return stripped;
    }

    private static ModelSourceKind classifyNames(Set<String> names) {
        boolean v3d = has(names, "v3d.json");
        boolean ysmManifest = has(names, "ysm.json");
        boolean ysmLegacy = has(names, "main.json") && has(names, "arm.json");
        boolean avatarJson = has(names, "avatar.json");
        boolean avatarNbt = has(names, "avatar.nbt");
        boolean cpmModel = has(names, "model.json");
        boolean bbmodel = false, bedrock = false, gltf = false, wire = false;
        for (String name : names) {
            String lower = name.toLowerCase(Locale.ROOT);
            String base = baseName(lower);
            if (lower.endsWith(".bbmodel")) bbmodel = true;
            else if (lower.endsWith(".geo.json") || base.equals("geometry.json") || lower.endsWith(".animation.json")) bedrock = true;
            else if (lower.endsWith(".glb") || lower.endsWith(".gltf")) gltf = true;
            else if (lower.endsWith(".wire")) wire = true;
        }
        if (v3d) return ModelSourceKind.V3D_PACKAGE;
        if (ysmManifest) return ModelSourceKind.YSM_MANIFEST;
        if (ysmLegacy) return ModelSourceKind.YSM_LEGACY_ARCHIVE;
        if (avatarJson) return ModelSourceKind.FIGURA_AVATAR;
        if (avatarNbt) return ModelSourceKind.FIGURA_NBT;
        // CPM packages ship model.json alongside optional *.geo.json / *.bbmodel backups.
        // Route them to FormatHint.AUTO so CpmArchiveAdapter inspects model.json first.
        if (cpmModel) return ModelSourceKind.UNKNOWN;
        if (bbmodel) {
            boolean bare = names.size() == 1 && names.iterator().next().toLowerCase(Locale.ROOT).endsWith(".bbmodel");
            return bare ? ModelSourceKind.BBMODEL_PROJECT : ModelSourceKind.BBMODEL_PACK;
        }
        if (bedrock) return ModelSourceKind.BEDROCK_PACK;
        if (gltf) return ModelSourceKind.GLTF_GLB;
        if (wire) return ModelSourceKind.YSM_COMPILED_WIRE;
        return ModelSourceKind.UNKNOWN;
    }

    /** True when the exact path, or a name equal to its last segment, is present. */
    private static boolean has(Set<String> names, String target) {
        for (String name : names) {
            if (name.equals(target) || baseName(name).equals(target)) return true;
        }
        return false;
    }

    private static String baseName(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }
}
