package dev.spm.core.format.figura;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.bbmodel.BbmodelDiagnostic;
import dev.spm.core.format.bbmodel.BbmodelAnimationLibrary;
import dev.spm.core.format.bbmodel.BbmodelJsonImporter;
import dev.spm.core.format.common.BoundedJson;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipInputStream;

/**
 * Independent Figura avatar archive/NBT importer (models, animations, embedded textures, .lua scripts, .ogg audio).
 *
 * <p>An avatar is a container of independently authored parts, so the importer isolates a broken
 * {@code .bbmodel} from its siblings: that model is skipped with a {@code model-skipped} diagnostic
 * and the rest of the archive still imports. A structural failure of the archive itself (truncated
 * central directory, traversal, colliding paths, nested binary) still fails the whole package, and a
 * failed package never publishes partial output. Budget, entry/expansion limits and cancellation are
 * never isolated, because they describe the request rather than one model.
 */
public final class FiguraAssetImporter implements ModelFormatAdapter {
    /** Upper bound on retained notes; an archive cannot grow diagnostics without bound. */
    private static final int MAX_DIAGNOSTICS = 512;

    @Override public String formatId() { return "figura"; }

    @Override public boolean supports(FormatHint hint) {
        return hint == FormatHint.FIGURA || hint == FormatHint.AUTO;
    }

    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        int p = prefix.position();
        if (prefix.remaining() < 2) return false;
        boolean zipMagic = prefix.remaining() >= 4
                && prefix.get(p) == 'P' && prefix.get(p + 1) == 'K'
                && prefix.get(p + 2) == 3 && prefix.get(p + 3) == 4;
        boolean gzipMagic = (prefix.get(p) & 0xFF) == 0x1F && (prefix.get(p + 1) & 0xFF) == 0x8B;
        boolean nbtRoot = prefix.get(p) == 0x0A && prefix.get(p + 1) == 0x00;
        if (hint == FormatHint.FIGURA) return zipMagic || gzipMagic || nbtRoot;
        if (hint == FormatHint.AUTO) {
            String path = entry.path().toLowerCase(Locale.ROOT);
            if (zipMagic && (path.endsWith(".figura.zip") || path.endsWith(".figura"))) return true;
            return (gzipMagic || nbtRoot) && path.endsWith(".nbt");
        }
        return false;
    }

    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        var quota = new BoundedJson.Quota(request.policy(), request.budget(), request.cancellation());
        var partial = new ArrayList<ModelAsset>();
        var diagnostics = new ArrayList<ImportDiagnostic>();
        Domain domain = null;
        List<ResourceBudget.Reservation> owned = null;
        try {
            request.cancellation().check();
            byte[] inputBytes;
            try (InputStream in = request.source().resolver().open(request.source().entry())) {
                if (in == null) throw new IOException("Resolver returned null stream");
                inputBytes = read(in, request.policy().maxInputBytes(), ImportErrorCode.INPUT_LIMIT, request, quota);
            } catch (IOException sourceFailure) {
                if (sourceFailure instanceof DecodeLimitException || budgetFailure(sourceFailure)) throw sourceFailure;
                throw new SourceFailure(sourceFailure);
            }

            if (isStandaloneNbt(inputBytes)) {
                var files = new LinkedHashMap<ResourceKey, byte[]>();
                var decoded = FiguraNbtDecoder.decode(NbtReader.readRootCompound(inputBytes, quota),
                        request.source().identity(), quota, files);
                request.cancellation().check();
                owned = quota.transfer();
                domain = new Domain(files, owned);
                var models = new ArrayList<ImportResult.Model>();
                Domain retained = domain;
                for (int i = 0; i < decoded.documents().size(); i++) {
                    retained.retain();
                    models.add(new ImportResult.Model(decoded.modelKeys().get(i),
                            new ModelAsset(decoded.documents().get(i), List.of(), retained::release)));
                }
                return new ImportResult(models, List.of(), ResourceCatalog.of(files.keySet(), retained::open),
                        retained::closeRoot, summaryFor(decoded.documents(), true));
            }

            var centralNames = validateZip(inputBytes, request.policy());
            var files = new LinkedHashMap<ResourceKey, byte[]>();
            var names = new HashSet<String>();
            var exactNames = new HashSet<String>();
            int entries = 0;
            try (var in = new ZipInputStream(new ByteArrayInputStream(inputBytes))) {
                java.util.zip.ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    request.cancellation().check();
                    if (++entries > request.policy().maxEntries()) {
                        throw new DecodeLimitException(ImportErrorCode.RESOURCE_LIMIT, "Figura ZIP entry limit");
                    }
                    // An entry authored on Windows keeps its separators; they are not part of the
                    // logical name, and a raw backslash is not a legal resource key segment.
                    String name = entry.getName().replace('\\', '/');
                    if (entry.isDirectory() && name.endsWith("/")) name = name.substring(0, name.length() - 1);
                    if (name.indexOf('%') >= 0) throw new IOException("Encoded Figura paths are not supported");
                    var key = new ResourceKey(name);
                    String folded = name.toLowerCase(Locale.ROOT);
                    if (!names.add(folded)) throw new IOException("Duplicate or case-colliding Figura path");
                    exactNames.add(name);
                    if (entry.isDirectory()) {
                        ZipInfo directory = centralNames.get(name);
                        if (directory == null || directory.size() != 0) {
                            throw new IOException("Figura directory entry contains payload data");
                        }
                        read(in, 0, ImportErrorCode.EXPANDED_LIMIT, request, quota);
                        in.closeEntry();
                        continue;
                    }
                    if (folded.endsWith(".zip") || folded.endsWith(".jar") || folded.endsWith(".class") || folded.endsWith(".exe")) {
                        throw new Unsupported("Nested archive or native binary is unsupported in Figura archive: " + name);
                    }
                    boolean supported = supportedAsset(name, folded);
                    byte[] content = read(in, request.policy().maxExpandedBytes(), ImportErrorCode.EXPANDED_LIMIT, request, quota);
                    ZipInfo expected = centralNames.get(name);
                    if (expected == null || entry.getCrc() != expected.crc()
                            || entry.getSize() != expected.size() || entry.getMethod() != expected.method()) {
                        throw new IOException("Figura ZIP local and central metadata disagree");
                    }
                    in.closeEntry();
                    if (!supported) {
                        // One unrecognised companion file (a README, a PSD, an .ogg rename variant)
                        // must not cost the whole avatar.
                        note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.UNSUPPORTED_FEATURE, key, -1,
                                "skipped unsupported Figura asset: " + name);
                        continue;
                    }
                    files.put(key, content);
                }
            }
            if (!exactNames.equals(centralNames.keySet())) {
                throw new IOException("Figura ZIP directory differs from local entries");
            }

            byte[] avatarJsonBytes = files.get(new ResourceKey("avatar.json"));
            byte[] avatarNbtBytes = files.get(new ResourceKey("avatar.nbt"));
            if (avatarJsonBytes == null && avatarNbtBytes == null) {
                throw new IOException("Figura avatar.json or avatar.nbt root marker is missing");
            }

            JsonObject avatarMeta = null;
            if (avatarJsonBytes != null && avatarJsonBytes.length > 0) {
                avatarMeta = BoundedJson.read(avatarJsonBytes, quota);
            }

            var keys = new ArrayList<String>();
            var embeddedResources = new LinkedHashMap<ResourceKey, byte[]>();
            int skippedModels = 0;
            for (var entry : files.entrySet()) {
                if (!entry.getKey().path().toLowerCase(Locale.ROOT).endsWith(".bbmodel")) continue;
                ModelAsset asset = null;
                try {
                    var project = BoundedJson.read(entry.getValue(), quota);
                    var embeddedByIndex = new LinkedHashMap<Integer, ResourceKey>();
                    var embeddedHere = new LinkedHashMap<ResourceKey, byte[]>();
                    collectEmbedded(project, entry.getKey(), files, embeddedByIndex, embeddedHere, diagnostics, quota);
                    var bbDiagnostics = new ArrayList<BbmodelDiagnostic>();
                    asset = BbmodelJsonImporter.importAsset(entry.getValue(), request.policy(), request.budget(),
                            request.cancellation(), BbmodelJsonImporter.RotationOrder.ZYX, bbDiagnostics);
                    for (BbmodelDiagnostic bb : bbDiagnostics) {
                        note(diagnostics, bb.severity(), codeFor(bb.code()), entry.getKey(), -1,
                                "model " + entry.getKey().path() + ": " + bb.code() + " - " + bb.message());
                    }
                    ModelDocument doc = attachEmbeddedAndAvatarMeta(asset.document(), avatarMeta, embeddedByIndex);
                    partial.add(new ModelAsset(doc, asset.skinningRig().orElse(null), asset.defaultSkinState(),
                            List.of(), asset::close));
                    asset = null;
                    keys.add(entry.getKey().path());
                    embeddedResources.putAll(embeddedHere);
                } catch (Exception failure) {
                    if (asset != null) closeQuietly(asset);
                    if (fatal(failure)) throw new FatalDecode(failure);
                    skippedModels++;
                    note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.MALFORMED_INPUT, entry.getKey(), -1,
                            "model-skipped: " + entry.getKey().path() + ": " + failure.getMessage());
                } catch (Error fatalError) {
                    if (asset != null) closeQuietly(asset);
                    throw fatalError;
                }
            }
            files.putAll(embeddedResources);

            if (partial.isEmpty() && avatarNbtBytes != null) {
                var decoded = FiguraNbtDecoder.decode(NbtReader.readRootCompound(avatarNbtBytes, quota),
                        request.source().identity(), quota, files);
                for (int i = 0; i < decoded.documents().size(); i++) {
                    ModelDocument doc = avatarMeta == null ? decoded.documents().get(i)
                            : new ModelDocument(decoded.documents().get(i).identity(), decoded.documents().get(i).sourceFormat(),
                            decoded.documents().get(i).skeleton(), decoded.documents().get(i).meshes(),
                            decoded.documents().get(i).bindPose(), decoded.documents().get(i).materials(),
                            decoded.documents().get(i).locators(),
                            decoded.documents().get(i).metadata().with("figuraAvatar", avatarMeta));
                    partial.add(new ModelAsset(doc, List.of()));
                    keys.add(decoded.modelKeys().get(i));
                }
            }
            if (partial.isEmpty() && !hasLuaScript(files)) {
                throw new IOException("Figura ZIP has no supported model or script"
                        + (skippedModels == 0 ? "" : " (" + skippedModels + " model(s) skipped, see diagnostics)"));
            }
            if (partial.isEmpty()) {
                // Script-only Figura avatar with no geometry cubes: synthesize an empty root document.
                var skel = new Skeleton(List.of("root"), new int[] {-1}, new float[3]);
                var meta = avatarMeta == null ? new JsonObject(Map.of()) : new JsonObject(Map.of("figuraAvatar", avatarMeta));
                var doc = new ModelDocument(request.source().identity(), "figura", skel, List.of(),
                        BonePose.identity(1), List.of(new Material("figura:empty", 16, 16, List.of())),
                        List.of(), meta);
                partial.add(new ModelAsset(doc, List.of()));
                keys.add("avatar");
            }

            request.cancellation().check();
            owned = quota.transfer();
            domain = new Domain(files, owned);
            var models = new ArrayList<ImportResult.Model>();
            Domain retained = domain;
            for (int i = 0; i < partial.size(); i++) {
                ModelAsset inner = partial.get(i);
                retained.retain();
                models.add(new ImportResult.Model(keys.get(i),
                        new ModelAsset(inner.document(), inner.skinningRig().orElse(null), inner.defaultSkinState(),
                                List.of(), () -> {
                            try { inner.close(); } finally { retained.release(); }
                        })));
            }
            return new ImportResult(models, List.copyOf(diagnostics), ResourceCatalog.of(files.keySet(), retained::open),
                    retained::closeRoot, summary(partial, false));
        } catch (Exception | Error failure) {
            partial.forEach(ModelAsset::close);
            if (domain != null) domain.abort();
            else if (owned != null) owned.forEach(ResourceBudget.Reservation::close);
            else quota.close();
            if (failure instanceof Error error) throw error;
            Throwable root = failure instanceof FatalDecode wrapped ? wrapped.getCause() : failure;
            ImportErrorCode code = root instanceof java.util.concurrent.CancellationException ? ImportErrorCode.CANCELLED
                    : root instanceof DecodeLimitException limit ? limit.code()
                    : root instanceof SourceFailure ? ImportErrorCode.SOURCE_IO
                    : root instanceof Unsupported ? ImportErrorCode.UNSUPPORTED_FEATURE
                    : budgetFailure(root) ? ImportErrorCode.BUDGET_EXCEEDED : ImportErrorCode.MALFORMED_INPUT;
            throw new ModelImportException(new ImportDiagnostic(
                    ImportDiagnostic.Severity.ERROR, code, request.source().entry(), -1, String.valueOf(root.getMessage())),
                    root);
        }
    }

    /**
     * Resolves every texture descriptor of one project against the archive.
     *
     * <p>A blank {@code relative_path} or {@code path} is what Blockbench writes for an embedded
     * texture, so it means "no path" and the {@code source} base64 payload is used instead. A field
     * that is neither absent nor a string is ignored rather than failing the model, because an
     * exporter that writes an object there still wrote a usable project.
     */
    private static void collectEmbedded(JsonObject project, ResourceKey modelKey, Map<ResourceKey, byte[]> files,
                                        Map<Integer, ResourceKey> embeddedByIndex, Map<ResourceKey, byte[]> embedded,
                                        List<ImportDiagnostic> diagnostics, BoundedJson.Quota quota) throws IOException {
        if (!(project.get("textures") instanceof JsonArray list)) return;
        int index = 0;
        for (var value : list.values()) {
            int textureIndex = index++;
            if (!(value instanceof JsonObject texture)) {
                note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.MALFORMED_INPUT, modelKey, -1,
                        "model " + modelKey.path() + ": texture descriptor " + textureIndex + " is not an object");
                continue;
            }
            boolean external = false;
            for (String field : List.of("path", "relative_path")) {
                JsonValue raw = texture.get(field);
                if (raw == null || raw == JsonNull.INSTANCE) continue;
                if (!(raw instanceof JsonString path)) {
                    note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.MALFORMED_INPUT, modelKey, -1,
                            "model " + modelKey.path() + ": texture " + textureIndex + " field '" + field
                                    + "' is not a string; treated as absent");
                    continue;
                }
                if (path.value().isBlank()) continue;
                external = true;
                if (path.value().contains("%")) throw new IOException("Figura external texture is outside the archive");
                var textureKey = new ResourceKey(path.value());
                if (!files.containsKey(textureKey)) throw new IOException("Figura external texture is outside the archive");
            }
            if (external) continue;
            JsonValue source = texture.get("source");
            if (source == null || source == JsonNull.INSTANCE) continue;
            if (!(source instanceof JsonString embeddedSource)) {
                note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.MALFORMED_INPUT, modelKey, -1,
                        "model " + modelKey.path() + ": texture " + textureIndex + " has a non-string 'source'; ignored");
                continue;
            }
            byte[] png;
            try {
                png = decodeDataImage(embeddedSource.value(), quota);
            } catch (DecodeLimitException limit) {
                throw limit;
            } catch (IOException unusable) {
                note(diagnostics, ImportDiagnostic.Severity.WARNING, ImportErrorCode.UNSUPPORTED_FEATURE, modelKey, -1,
                        "model " + modelKey.path() + ": texture " + textureIndex + " source is not a base64 image; ignored");
                continue;
            }
            var embKey = new ResourceKey("embedded/" + modelKey.path().replace('/', '_') + "_" + textureIndex + ".png");
            embedded.put(embKey, png);
            embeddedByIndex.put(textureIndex, embKey);
        }
    }

    /**
     * Describes an archive import: packaging kind plus what the contained projects actually evaluate.
     *
     * <p>Capabilities come from {@link BbmodelAnimationLibrary#capabilities(ModelDocument)} for the
     * Blockbench documents in the archive and are left unprobed when the archive carries none, so a
     * Host can tell "measured, nothing animated" from "this path does not report capability".
     */
    private static ModelSummary summary(List<ModelAsset> assets, boolean nbt) {
        if (nbt) return new ModelSummary(ModelSourceKind.FIGURA_NBT, AnimationCapabilities.unprobed(),
                assets.size(), Set.of());
        AnimationCapabilities capabilities = null;
        var slots = new LinkedHashSet<String>();
        for (ModelAsset asset : assets) {
            ModelDocument document = asset.document();
            if (!"bbmodel".equals(document.sourceFormat())) continue;
            capabilities = AnimationCapabilities.merge(capabilities,
                    BbmodelAnimationLibrary.capabilities(document));
            slots.addAll(BbmodelAnimationLibrary.authorSlots(document));
        }
        return new ModelSummary(ModelSourceKind.FIGURA_AVATAR,
                capabilities == null ? AnimationCapabilities.unprobed() : capabilities, assets.size(), slots);
    }
    private static ModelSummary summaryFor(List<ModelDocument> documents, boolean nbt) {
        AnimationCapabilities capabilities = null;
        var slots = new LinkedHashSet<String>();
        for (ModelDocument document : documents) {
            if (!"bbmodel".equals(document.sourceFormat())) continue;
            capabilities = AnimationCapabilities.merge(capabilities,
                    BbmodelAnimationLibrary.capabilities(document));
            slots.addAll(BbmodelAnimationLibrary.authorSlots(document));
        }
        return new ModelSummary(nbt ? ModelSourceKind.FIGURA_NBT : ModelSourceKind.FIGURA_AVATAR,
                capabilities == null ? AnimationCapabilities.unprobed() : capabilities, documents.size(), slots);
    }

    /** True when the failure describes the request rather than one model, so it must abort the package. */
    private static boolean fatal(Throwable failure) {
        return failure instanceof java.util.concurrent.CancellationException
                || failure instanceof DecodeLimitException
                || budgetFailure(failure);
    }

    private static ImportErrorCode codeFor(String code) {
        return switch (code) {
            case BbmodelDiagnostic.VERSION_DOWNGRADE, BbmodelDiagnostic.ELEMENT_DEGRADED,
                 BbmodelDiagnostic.CUBE_RESCALE_IGNORED, BbmodelDiagnostic.UV_ROTATION_IGNORED,
                 BbmodelDiagnostic.TEXTURE_REFERENCE_DEGRADED -> ImportErrorCode.UNSUPPORTED_FEATURE;
            default -> ImportErrorCode.MALFORMED_INPUT;
        };
    }

    private static void note(List<ImportDiagnostic> diagnostics, ImportDiagnostic.Severity severity,
                             ImportErrorCode code, ResourceKey resource, long offset, String message) {
        if (diagnostics.size() >= MAX_DIAGNOSTICS) return;
        String bounded = message == null || message.isBlank() ? "unspecified import note" : message;
        diagnostics.add(new ImportDiagnostic(severity, code, resource, offset,
                bounded.length() > 2048 ? bounded.substring(0, 2048) : bounded));
    }

    private static void closeQuietly(ModelAsset asset) {
        try {
            asset.close();
        } catch (RuntimeException | Error ignored) {
            // The model is already being skipped; its release must not mask the original failure.
        }
    }

    private static ModelDocument attachEmbeddedAndAvatarMeta(ModelDocument doc, JsonObject avatarMeta,
                                                             Map<Integer, ResourceKey> embeddedByIndex) {
        if (avatarMeta == null && embeddedByIndex.isEmpty()) return doc;
        List<Material> materials = doc.materials();
        if (!embeddedByIndex.isEmpty()) {
            var updatedMats = new ArrayList<Material>(materials.size());
            for (int i = 0; i < materials.size(); i++) {
                Material m = materials.get(i);
                // Material index 0 is bbmodel:untextured, textures follow at i = idx + 1.
                ResourceKey emb = i > 0 ? embeddedByIndex.get(i - 1) : null;
                if (emb != null && m.resources().isEmpty()) {
                    updatedMats.add(new Material(m.name(), m.textureWidth(), m.textureHeight(), List.of(emb)));
                } else {
                    updatedMats.add(m);
                }
            }
            materials = updatedMats;
        }
        JsonObject meta = avatarMeta == null ? doc.metadata() : doc.metadata().with("figuraAvatar", avatarMeta);
        return new ModelDocument(doc.identity(), doc.sourceFormat(), doc.skeleton(), doc.meshes(),
                doc.bindPose(), materials, doc.locators(), meta);
    }

    private static byte[] decodeDataImage(String uri, BoundedJson.Quota quota) throws IOException {
        if (!uri.startsWith("data:image/")) throw new IOException("Unsupported embedded texture URI");
        int comma = uri.indexOf(',');
        if (comma < 0 || !uri.substring(0, comma).contains(";base64")) {
            throw new IOException("Embedded texture must use base64 data URI");
        }
        byte[] decoded = Base64.getDecoder().decode(uri.substring(comma + 1));
        if (decoded.length > quota.policy.maxExpandedBytes()) {
            throw new DecodeLimitException(ImportErrorCode.EXPANDED_LIMIT, "Embedded texture exceeds limit");
        }
        quota.charge(decoded.length);
        return decoded;
    }

    private static boolean hasLuaScript(Map<ResourceKey, byte[]> files) {
        for (ResourceKey k : files.keySet()) {
            if (k.path().toLowerCase(Locale.ROOT).endsWith(".lua")) return true;
        }
        return false;
    }

    /** Archive constituents that carry meaning for an avatar; everything else is skipped with a note. */
    private static boolean supportedAsset(String name, String folded) {
        if (name.equals("avatar.json") || name.equals("avatar.nbt")) return true;
        return folded.endsWith(".bbmodel") || folded.endsWith(".png") || folded.endsWith(".lua")
                || folded.endsWith(".ogg") || folded.endsWith(".jpg") || folded.endsWith(".jpeg")
                || folded.endsWith(".webp") || folded.endsWith(".gif") || folded.endsWith(".json")
                || folded.endsWith(".txt");
    }

    private static boolean isStandaloneNbt(byte[] bytes) {
        if (bytes.length < 2) return false;
        return ((bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B)
                || (bytes[0] == 0x0A && bytes[1] == 0x00);
    }

    private record ZipInfo(long crc, long size, int method) {}

    private static Map<String, ZipInfo> validateZip(byte[] bytes, DecodePolicy policy) throws IOException {
        var in = ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int end = -1;
        for (int p = bytes.length - 22; p >= Math.max(0, bytes.length - 65557); p--) {
            if (in.getInt(p) == 0x06054b50 && p + 22 + Short.toUnsignedInt(in.getShort(p + 20)) == bytes.length) {
                end = p;
                break;
            }
        }
        if (end < 0) throw new IOException("Missing/truncated Figura ZIP central directory");
        int count = Short.toUnsignedInt(in.getShort(end + 10));
        long size = Integer.toUnsignedLong(in.getInt(end + 12));
        long offset = Integer.toUnsignedLong(in.getInt(end + 16));
        if (in.getShort(end + 4) != 0 || in.getShort(end + 6) != 0
                || Short.toUnsignedInt(in.getShort(end + 8)) != count || count == 65535
                || offset + size != end || count > policy.maxEntries()) {
            throw new IOException("Unsupported Figura ZIP directory");
        }
        int p = Math.toIntExact(offset);
        var names = new HashMap<String, ZipInfo>();
        var foldedNames = new HashSet<String>();
        for (int i = 0; i < count; i++) {
            if (p > end - 46 || in.getInt(p) != 0x02014b50) {
                throw new IOException("Invalid Figura ZIP directory entry");
            }
            int length = Short.toUnsignedInt(in.getShort(p + 28));
            int extra = Short.toUnsignedInt(in.getShort(p + 30));
            int comment = Short.toUnsignedInt(in.getShort(p + 32));
            if (length > policy.maxStringBytes() || (long) p + 46 + length + extra + comment > end
                    || (in.getShort(p + 8) & 1) != 0) {
                throw new IOException("Invalid/encrypted Figura ZIP directory entry");
            }
            String name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, p + 46, length)).toString();
            // Same normalization the local-entry loop applies, so a Windows-authored archive matches
            // its own central directory instead of failing the whole avatar.
            name = name.replace('\\', '/');
            if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
            if (name.contains("%")) throw new IOException("Encoded Figura paths are not supported");
            name = new ResourceKey(name).path();
            if (!foldedNames.add(name.toLowerCase(Locale.ROOT))) {
                throw new IOException("Duplicate Figura directory path");
            }
            names.put(name, new ZipInfo(
                    Integer.toUnsignedLong(in.getInt(p + 16)),
                    Integer.toUnsignedLong(in.getInt(p + 24)),
                    Short.toUnsignedInt(in.getShort(p + 10))));
            p += 46 + length + extra + comment;
        }
        if (p != end) throw new IOException("Unexpected Figura ZIP directory data");
        return names;
    }

    private static byte[] read(InputStream in, long limit, ImportErrorCode code, ImportRequest request,
                               BoundedJson.Quota quota) throws IOException {
        try (var out = new ByteArrayOutputStream()) {
            byte[] block = new byte[8192];
            int count;
            long total = 0;
            while ((count = in.read(block)) != -1) {
                request.cancellation().check();
                total = Math.addExact(total, count);
                if (total > limit) throw new DecodeLimitException(code, "Figura byte limit");
                quota.charge(Math.multiplyExact(2L, count));
                out.write(block, 0, count);
            }
            return out.toByteArray();
        }
    }

    private static boolean budgetFailure(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof ResourceBudgetExceededException) return true;
        }
        return false;
    }

    private static final class Unsupported extends IOException {
        private static final long serialVersionUID = 1L;
        Unsupported(String message) { super(message); }
    }

    private static final class SourceFailure extends IOException {
        private static final long serialVersionUID = 1L;
        SourceFailure(IOException cause) { super("Figura source could not be read", cause); }
    }

    /** Carries a request-level failure out of the per-model isolation, keeping its own type as the cause. */
    private static final class FatalDecode extends RuntimeException {
        private static final long serialVersionUID = 1L;
        FatalDecode(Throwable cause) { super(cause); }
    }

    private static final class Domain {
        private Map<ResourceKey, byte[]> files;
        private final List<ResourceBudget.Reservation> tickets;
        private int refs = 1;
        private boolean rootClosed;

        Domain(Map<ResourceKey, byte[]> files, List<ResourceBudget.Reservation> tickets) {
            this.files = Map.copyOf(files);
            this.tickets = tickets;
        }

        synchronized void retain() {
            if (refs == 0 || refs == Integer.MAX_VALUE) {
                throw new IllegalStateException("Figura domain closed or lease capacity exceeded");
            }
            refs++;
        }

        synchronized void release() {
            if (refs > 0 && --refs == 0) {
                files = Map.of();
                tickets.forEach(ResourceBudget.Reservation::close);
            }
        }

        synchronized void closeRoot() {
            if (!rootClosed) {
                rootClosed = true;
                release();
            }
        }

        synchronized void abort() {
            rootClosed = true;
            refs = 0;
            files = Map.of();
            tickets.forEach(ResourceBudget.Reservation::close);
        }

        synchronized InputStream open(ResourceKey key) throws IOException {
            if (rootClosed) throw new IOException("Figura import closed");
            byte[] bytes = files.get(key);
            if (bytes == null) throw new IOException("Unknown Figura resource: " + key.path());
            retain();
            return new FilterInputStream(new ByteArrayInputStream(bytes)) {
                private final java.util.concurrent.atomic.AtomicBoolean returned = new java.util.concurrent.atomic.AtomicBoolean();
                @Override public void close() throws IOException {
                    if (returned.compareAndSet(false, true)) {
                        try { super.close(); } finally {
                            in = InputStream.nullInputStream();
                            release();
                        }
                    }
                }
            };
        }
    }
}
