package dev.spm.core.format.mxc;

import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodePolicy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Zero-dependency typed views of the public YSM 3.0 model-schema proto wire format.
 *
 * <p>Every decoder consumes an exact message slice, preserves authored order, skips unknown fields,
 * keeps packed float/uint32 encodings bounded, and never interprets program bytecode.
 */
public final class MxcSchema {
    private MxcSchema() {}

    private static MxcFormatException malformed(String message) { return new MxcFormatException(MxcFormatException.Reason.MALFORMED, message); }
    private static int enum32(long value) throws IOException { return (int) uint32(value); }
    private static boolean boolean32(long value) throws IOException {
        if (value != 0 && value != 1) throw malformed("Illegal protobuf boolean encoding");
        return value != 0;
    }
    private static int signed32(long value) { return (int) value; }
    private static Integer presentEnum(long value) throws IOException { return enum32(value); }
    private static ProtoReader reader(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        Objects.requireNonNull(bytes); Objects.requireNonNull(policy); Objects.requireNonNull(token);
        return new ProtoReader(bytes, 0, bytes.length, 0, new ProtoReader.ProtoScope(policy, token));
    }

    public static Manifest decodeManifest(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return manifest(reader(bytes, policy, token));
    }
    public static ModelData decodeModelData(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return modelData(reader(bytes, policy, token));
    }
    public static GeoModel decodeGeoModel(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return geoModel(reader(bytes, policy, token));
    }
    public static AnimationFile decodeAnimationFile(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return animationFile(reader(bytes, policy, token));
    }
    public static AnimationControllerFile decodeAnimationControllerFile(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return controllerFile(reader(bytes, policy, token));
    }
    public static StringData decodeStringData(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return stringData(reader(bytes, policy, token));
    }
    public static Program decodeProgram(byte[] bytes, DecodePolicy policy, CancellationToken token) throws IOException {
        return program(reader(bytes, policy, token));
    }

    public record Program(long format, byte[] bytecode, String source) {
        public static final Program EMPTY = new Program(0, null, "");
        public Program {
            if (format < 0 || format > 0xFFFFFFFFL) throw new IllegalArgumentException("Invalid program format");
            if (bytecode != null && source != null) throw new IllegalArgumentException("Program has both payload branches");
            if (bytecode != null) bytecode = bytecode.clone();
        }
        @Override public byte[] bytecode() { return bytecode == null ? null : bytecode.clone(); }
        byte[] bytecodeView() { return bytecode; }
        public boolean hasBytecode() { return bytecode != null; }
        public boolean hasSource() { return source != null; }
    }
    public record StringPair(String key, String value) {}
    public record Image(long blobId, String format, long width, long height, long frameCount) {}
    public record PbrTextureSet(Image uv, Image normal, Image specular) {}
    public record ModelSettings(float heightScale, float widthScale, boolean renderLayersFirst,
                                boolean forceCulling, boolean guiNoLighting, boolean mergeMultilineExpr) {}
    public record ModelStats(long bones, long cubes, long faces) {}
    public record RenderTarget(String targetId, int kind, List<String> match, long blobId,
                               Map<String, PbrTextureSet> textures, ModelSettings settings, ModelStats stats,
                               List<String> roamingFields) {
        public RenderTarget {
            Objects.requireNonNull(targetId); match = List.copyOf(match);
            textures = Collections.unmodifiableMap(new LinkedHashMap<>(textures));
            roamingFields = List.copyOf(roamingFields);
        }
        public static final int KIND_UNSPECIFIED = 0;
        public static final int KIND_PLAYER = 1;
        public static final int KIND_PROJECTILE = 3;
        public static final int KIND_VEHICLE = 4;
    }
    public record Sound(String name, String encoding, long channels, long sampleRate, long samples,
                        byte[] firstPage, List<Long> chunkIds) {
        public Sound {
            Objects.requireNonNull(firstPage); firstPage = firstPage.clone();
            chunkIds = List.copyOf(chunkIds);
        }
        @Override public byte[] firstPage() { return firstPage.clone(); }
    }
    public record Common(List<Sound> sounds, long stringsBlobId) {
        public Common { sounds = List.copyOf(sounds); }
    }
    public record LanguageFile(String locale, Map<String, String> entries) {
        public LanguageFile { entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries)); }
    }
    public record Properties(String modelId, boolean free, String originVer) {}
    public record ConfigLabel(String name, Program actionProgram) {}
    public record ConfigForms(String type, String title, String description, Program readProgram,
                              float step, float min, float max, List<ConfigLabel> labels, Program writeProgram) {
        public ConfigForms { labels = List.copyOf(labels); }
    }
    public record ExtraAnimationButton(String id, String name, String sound, List<ConfigForms> configForms) {
        public ExtraAnimationButton { configForms = List.copyOf(configForms); }
    }
    public record ExtraAnimationClassify(String id, List<StringPair> extraAnimation) {
        public ExtraAnimationClassify { extraAnimation = List.copyOf(extraAnimation); }
    }
    public record Settings(List<StringPair> extraAnimation, List<ExtraAnimationButton> extraAnimationButtons,
                           List<ExtraAnimationClassify> extraAnimationClassifies, String defaultTexture,
                           String previewAnimation, boolean disablePreviewRotation, Image guiForeground,
                           Image guiBackground) {
        public Settings {
            extraAnimation = List.copyOf(extraAnimation);
            extraAnimationButtons = List.copyOf(extraAnimationButtons);
            extraAnimationClassifies = List.copyOf(extraAnimationClassifies);
        }
    }
    public record License(String type, String desc) {}
    public record Author(String name, String role, List<StringPair> contacts, String comment, Image avatar) {
        public Author { contacts = List.copyOf(contacts); }
    }
    public record Metadata(String name, String tips, License license, List<Author> authors, List<StringPair> links) {
        public Metadata { authors = List.copyOf(authors); links = List.copyOf(links); }
    }
    public record ExportInfo(long timestamp, String extra) {}
    public record Info(List<LanguageFile> languageFiles, Properties properties, Settings settings,
                       Metadata metadata, ExportInfo export, Integer thumbnailSource, Integer iconSource) {
        public Info { languageFiles = List.copyOf(languageFiles); }
    }
    public record Manifest(List<RenderTarget> renderTargets, Common commonAssets, Info info) {
        public Manifest { renderTargets = List.copyOf(renderTargets); }
    }
    public record CubeLegacy(long faceCount, float[] pos, int[] posIndices, float[] uv, int[] uvIndices,
                             float[] normal) {
        public CubeLegacy {
            pos = pos.clone(); posIndices = posIndices.clone(); uv = uv.clone();
            uvIndices = uvIndices.clone(); normal = normal.clone();
        }
        @Override public float[] pos() { return pos.clone(); }
        @Override public int[] posIndices() { return posIndices.clone(); }
        @Override public float[] uv() { return uv.clone(); }
        @Override public int[] uvIndices() { return uvIndices.clone(); }
        @Override public float[] normal() { return normal.clone(); }
    }
    public record Cubes(List<CubeLegacy> cubesLegacy) {
        public Cubes { cubesLegacy = List.copyOf(cubesLegacy); }
    }
    public record Bone(String name, String parent, float[] pivot, float[] rotate, Boolean debug, Long cubeCount) {
        public Bone {
            Objects.requireNonNull(name); pivot = pivot.clone(); rotate = rotate.clone();
        }
        @Override public float[] pivot() { return pivot.clone(); }
        @Override public float[] rotate() { return rotate.clone(); }
    }
    public record GeoProperties(float textureHeight, float textureWidth) {}
    public record GeoModel(List<Bone> bones, GeoProperties properties, Cubes cubes) {
        public GeoModel { bones = List.copyOf(bones); }
    }
    public record ExpressionValue(Float num, Program program) {
        public ExpressionValue {
            if (num != null && program != null) throw new IllegalArgumentException("Expression has both branches");
        }
        public boolean isNumeric() { return num != null; }
    }
    public record BoneKeyFrame(float startTick, int easingType, List<ExpressionValue> pre,
                               List<ExpressionValue> post) {
        public BoneKeyFrame { pre = List.copyOf(pre); post = List.copyOf(post); }
    }
    public record BoneAnimation(String boneName, List<BoneKeyFrame> rotation, List<BoneKeyFrame> position,
                                List<BoneKeyFrame> scale) {
        public BoneAnimation {
            rotation = List.copyOf(rotation); position = List.copyOf(position); scale = List.copyOf(scale);
        }
    }
    public record EventKeyFrame(String data, float startTick) {}
    public record InstructionKeyFrame(List<Program> programs, float startTick) {
        public InstructionKeyFrame { programs = List.copyOf(programs); }
    }
    public record Animation(String name, float length, Integer loop, ExpressionValue blendWeight,
                            List<BoneAnimation> boneAnimations, List<InstructionKeyFrame> instructionKeyframes,
                            List<EventKeyFrame> soundKeyframes) {
        public Animation {
            boneAnimations = List.copyOf(boneAnimations);
            instructionKeyframes = List.copyOf(instructionKeyframes);
            soundKeyframes = List.copyOf(soundKeyframes);
        }
    }
    public record AnimationFile(List<Animation> animations) {
        public AnimationFile { animations = List.copyOf(animations); }
    }
    public record AnimationReference(String name, Program condition) {}
    public record Transition(String dst, Program condition) {}
    public record BlendPoint(float key, float value) {}
    public record BlendTransition(Float linearLength, List<BlendPoint> points) {
        public BlendTransition { points = List.copyOf(points); }
    }
    public record State(String name, List<AnimationReference> animations, List<Transition> transitions,
                        List<Program> onEntry, List<Program> onExit, BlendTransition blendTransition,
                        List<String> soundEffects, Boolean blendViaShortestPath) {
        public State {
            animations = List.copyOf(animations); transitions = List.copyOf(transitions);
            onEntry = List.copyOf(onEntry); onExit = List.copyOf(onExit);
            soundEffects = List.copyOf(soundEffects);
        }
    }
    public record AnimationController(String name, String defaultState, List<State> states) {
        public AnimationController { states = List.copyOf(states); }
    }
    public record AnimationControllerFile(List<AnimationController> controllers) {
        public AnimationControllerFile { controllers = List.copyOf(controllers); }
    }
    public record UserFunction(String name, Program body) {}
    public record StringData(List<UserFunction> userFunctions) {
        public StringData { userFunctions = List.copyOf(userFunctions); }
    }
    public record ModelData(Map<String, GeoModel> geoModels, Map<String, AnimationFile> animationFiles,
                            Map<String, AnimationControllerFile> animationControllers) {
        public ModelData {
            geoModels = Collections.unmodifiableMap(new LinkedHashMap<>(geoModels));
            animationFiles = Collections.unmodifiableMap(new LinkedHashMap<>(animationFiles));
            animationControllers = Collections.unmodifiableMap(new LinkedHashMap<>(animationControllers));
        }
    }

    // ---- manifest ----
    private static Manifest manifest(ProtoReader r) throws IOException {
        r.scope.object();
        List<RenderTarget> targets = new ArrayList<>();
        Common common = new Common(List.of(), 0);
        Info info = new Info(List.of(), new Properties("", false, ""), settingsEmpty(), null, null, null, null);
        while (r.next()) {
            switch (r.field()) {
                case 1 -> { if (r.wire() == 2) add(r, targets, renderTarget(r.message())); else r.rejectKnownWire(); }
                case 2 -> { if (r.wire() == 2) common = common(r.message()); else r.rejectKnownWire(); }
                case 3 -> { if (r.wire() == 2) info = info(r.message()); else r.rejectKnownWire(); }
                default -> r.skipUnknown(r.wire());
            }
        }
        return new Manifest(targets, common, info);
    }
    private static Settings settingsEmpty() {
        return new Settings(List.of(), List.of(), List.of(), null, null, false, null, null);
    }
    private static RenderTarget renderTarget(ProtoReader r) throws IOException {
        r.scope.object();
        String id = ""; int kind = 0; List<String> match = new ArrayList<>(); long blobId = 0;
        Map<String, PbrTextureSet> textures = new LinkedHashMap<>();
        ModelSettings settings = new ModelSettings(0, 0, false, false, false, false);
        ModelStats stats = null; List<String> roaming = new ArrayList<>();
        while (r.next()) {
            switch (r.field()) {
                case 1 -> { if (r.wire() == 2) id = r.string(); else r.rejectKnownWire(); }
                case 2 -> { if (r.wire() == 0) kind = enum32(r.varint()); else r.rejectKnownWire(); }
                case 3 -> { if (r.wire() == 2) { r.scope.item(); add(r, match, r.string()); } else r.rejectKnownWire(); }
                case 4 -> { if (r.wire() == 0) blobId = uint32(r.varint()); else r.rejectKnownWire(); }
                case 5 -> { if (r.wire() == 2) { MapEntry e = mapEntry(r.message()); if (!textures.containsKey(e.key())) r.scope.collection(textures.size() + 1L); textures.put(e.key, pbrTextureSet(e.value)); } else r.rejectKnownWire(); }
                case 6 -> { if (r.wire() == 2) settings = modelSettings(r.message()); else r.rejectKnownWire(); }
                case 7 -> { if (r.wire() == 2) stats = modelStats(r.message()); else r.rejectKnownWire(); }
                case 8 -> { if (r.wire() == 2) { r.scope.item(); add(r, roaming, r.string()); } else r.rejectKnownWire(); }
                default -> r.skipUnknown(r.wire());
            }
        }
        return new RenderTarget(id, kind, match, blobId, textures, settings, stats, roaming);
    }
    private static PbrTextureSet pbrTextureSet(ProtoReader r) throws IOException {
        r.scope.object(); Image uv = null, normal = null, specular = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) uv = image(r.message()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) normal = image(r.message()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) specular = image(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new PbrTextureSet(uv, normal, specular);
    }
    private static Image image(ProtoReader r) throws IOException {
        r.scope.object(); long blobId = 0, width = 0, height = 0, frames = 0; String format = "";
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 0) blobId = uint32(r.varint()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) format = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 0) width = uint32(r.varint()); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 0) height = uint32(r.varint()); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 0) frames = uint32(r.varint()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Image(blobId, format, width, height, frames);
    }
    private static ModelSettings modelSettings(ProtoReader r) throws IOException {
        r.scope.object(); float hs = 0, ws = 0; boolean rl = false, fc = false, gnl = false, mm = false;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) hs = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) ws = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 0) rl = r.varint() != 0; else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 0) fc = r.varint() != 0; else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 0) gnl = r.varint() != 0; else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 0) mm = r.varint() != 0; else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(hs, ws);
        return new ModelSettings(hs, ws, rl, fc, gnl, mm);
    }
    private static ModelStats modelStats(ProtoReader r) throws IOException {
        r.scope.object(); long bones = 0, cubes = 0, faces = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 0) bones = uint32(r.varint()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 0) cubes = uint32(r.varint()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 0) faces = uint32(r.varint()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ModelStats(bones, cubes, faces);
    }
    private static Common common(ProtoReader r) throws IOException {
        r.scope.object(); List<Sound> sounds = new ArrayList<>(); long strings = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, sounds, sound(r.message())); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 0) strings = uint32(r.varint()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        r.scope.collection(sounds.size());
        return new Common(sounds, strings);
    }
    private static Sound sound(ProtoReader r) throws IOException {
        r.scope.object(); String name = "", encoding = ""; long channels = 0, rate = 0, samples = 0;
        byte[] firstPage = new byte[0]; List<Long> ids = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) encoding = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 0) channels = uint32(r.varint()); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 0) rate = uint32(r.varint()); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 0) samples = r.varint(); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 2) firstPage = r.bytes(); else r.rejectKnownWire(); }
            case 7 -> {
                if (r.wire() == 0 || r.wire() == 2) r.repeatedVarints(r.wire(), v -> { r.scope.collection(ids.size() + 1L); ids.add(uint32(v)); });
                else r.rejectKnownWire();
            }
            default -> r.skipUnknown(r.wire());
        }
        r.scope.collection(ids.size());
        return new Sound(name, encoding, channels, rate, samples, firstPage, ids);
    }
    private static Info info(ProtoReader r) throws IOException {
        r.scope.object(); List<LanguageFile> langs = new ArrayList<>();
        Properties props = new Properties("", false, "");
        Settings settings = settingsEmpty(); Metadata metadata = null; ExportInfo export = null;
        Integer thumb = null, icon = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, langs, languageFile(r.message())); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) props = properties(r.message()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) settings = settings(r.message()); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) metadata = metadata(r.message()); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) export = exportInfo(r.message()); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 0) thumb = enum32(r.varint()); else r.rejectKnownWire(); }
            case 7 -> { if (r.wire() == 0) icon = enum32(r.varint()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Info(langs, props, settings, metadata, export, thumb, icon);
    }
    private static LanguageFile languageFile(ProtoReader r) throws IOException {
        r.scope.object(); String locale = ""; Map<String, String> entries = new LinkedHashMap<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) locale = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) { StringPair e = stringPair(r.message()); if (!entries.containsKey(e.key())) r.scope.collection(entries.size() + 1L); entries.put(e.key(), e.value()); } else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new LanguageFile(locale, entries);
    }
    private static Properties properties(ProtoReader r) throws IOException {
        r.scope.object(); String modelId = "", origin = ""; boolean free = false;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) modelId = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 0) free = r.varint() != 0; else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) origin = r.string(); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Properties(modelId, free, origin);
    }
    private static Settings settings(ProtoReader r) throws IOException {
        r.scope.object(); List<StringPair> extra = new ArrayList<>(); List<ExtraAnimationButton> buttons = new ArrayList<>();
        List<ExtraAnimationClassify> classes = new ArrayList<>();
        String defaultTexture = null, preview = null; boolean noRotate = false; Image fg = null, bg = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, extra, stringPair(r.message())); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) add(r, buttons, extraButton(r.message())); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, classes, extraClassify(r.message())); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) defaultTexture = r.string(); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) preview = r.string(); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 0) noRotate = r.varint() != 0; else r.rejectKnownWire(); }
            case 7 -> { if (r.wire() == 2) fg = image(r.message()); else r.rejectKnownWire(); }
            case 8 -> { if (r.wire() == 2) bg = image(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Settings(extra, buttons, classes, defaultTexture, preview, noRotate, fg, bg);
    }
    private static ExtraAnimationButton extraButton(ProtoReader r) throws IOException {
        r.scope.object(); String id = "", name = "", sound = ""; List<ConfigForms> forms = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) id = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) sound = r.string(); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) add(r, forms, configForms(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ExtraAnimationButton(id, name, sound, forms);
    }
    private static ConfigForms configForms(ProtoReader r) throws IOException {
        r.scope.object(); String type = "", title = "", desc = ""; Program read = Program.EMPTY, write = Program.EMPTY;
        float step = 0, min = 0, max = 0; List<ConfigLabel> labels = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) type = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) title = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) desc = r.string(); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) read = program(r.message()); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 5) step = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 5) min = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 7 -> { if (r.wire() == 5) max = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 8 -> { if (r.wire() == 2) add(r, labels, configLabel(r.message())); else r.rejectKnownWire(); }
            case 9 -> { if (r.wire() == 2) write = program(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(step, min, max);
        return new ConfigForms(type, title, desc, read, step, min, max, labels, write);
    }
    private static ConfigLabel configLabel(ProtoReader r) throws IOException {
        r.scope.object(); String name = ""; Program action = Program.EMPTY;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) action = program(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ConfigLabel(name, action);
    }
    private static ExtraAnimationClassify extraClassify(ProtoReader r) throws IOException {
        r.scope.object(); String id = ""; List<StringPair> pairs = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) id = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) add(r, pairs, stringPair(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ExtraAnimationClassify(id, pairs);
    }
    private static StringPair stringPair(ProtoReader r) throws IOException {
        r.scope.object(); String key = "", value = "";
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) key = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) value = r.string(); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new StringPair(key, value);
    }
    private static Metadata metadata(ProtoReader r) throws IOException {
        r.scope.object(); String name = "", tips = null; License license = new License("", null);
        List<Author> authors = new ArrayList<>(); List<StringPair> links = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) tips = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) license = license(r.message()); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) add(r, authors, author(r.message())); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) add(r, links, stringPair(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Metadata(name, tips, license, authors, links);
    }
    private static License license(ProtoReader r) throws IOException {
        r.scope.object(); String type = "", desc = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) type = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) desc = r.string(); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new License(type, desc);
    }
    private static Author author(ProtoReader r) throws IOException {
        r.scope.object(); String name = "", role = "", comment = null; List<StringPair> contacts = new ArrayList<>();
        Image avatar = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) role = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, contacts, stringPair(r.message())); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) comment = r.string(); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) avatar = image(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Author(name, role, contacts, comment, avatar);
    }
    private static ExportInfo exportInfo(ProtoReader r) throws IOException {
        r.scope.object(); long timestamp = 0; String extra = "";
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 0) timestamp = r.varint(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) extra = r.string(); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ExportInfo(timestamp, extra);
    }

    // ---- programs and asset model ----
    private static Program program(ProtoReader r) throws IOException {
        r.scope.object(); long format = 0; byte[] bytecode = null; String source = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 0) format = uint32(r.varint()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) { bytecode = r.bytes(); source = null; } else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) { source = r.string(); bytecode = null; } else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Program(format, bytecode, source);
    }
    private static ModelData modelData(ProtoReader r) throws IOException {
        r.scope.object(); Map<String, GeoModel> geos = new LinkedHashMap<>();
        Map<String, AnimationFile> animations = new LinkedHashMap<>();
        Map<String, AnimationControllerFile> controllers = new LinkedHashMap<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) { MapEntry e = mapEntry(r.message()); if (!geos.containsKey(e.key())) r.scope.collection(geos.size() + 1L); geos.put(e.key, geoModel(e.value)); } else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) { MapEntry e = mapEntry(r.message()); if (!animations.containsKey(e.key())) r.scope.collection(animations.size() + 1L); animations.put(e.key, animationFile(e.value)); } else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) { MapEntry e = mapEntry(r.message()); if (!controllers.containsKey(e.key())) r.scope.collection(controllers.size() + 1L); controllers.put(e.key, controllerFile(e.value)); } else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new ModelData(geos, animations, controllers);
    }
    private static GeoModel geoModel(ProtoReader r) throws IOException {
        r.scope.object(); List<Bone> bones = new ArrayList<>();
        GeoProperties properties = new GeoProperties(0, 0); Cubes cubes = new Cubes(List.of());
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, bones, bone(r.message())); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) properties = geoProperties(r.message()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) cubes = cubes(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new GeoModel(bones, properties, cubes);
    }
    private static GeoProperties geoProperties(ProtoReader r) throws IOException {
        r.scope.object(); float height = 0, width = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) height = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) width = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(height, width);
        return new GeoProperties(height, width);
    }
    private static Bone bone(ProtoReader r) throws IOException {
        r.scope.object(); String name = "", parent = null; FloatArray pivot = new FloatArray(), rotate = new FloatArray();
        Boolean debug = null; Long cubeCount = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) parent = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2 || r.wire() == 5) r.repeatedFloats(r.wire(), v -> { r.scope.collection(pivot.size() + 1L); pivot.add(v); }); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2 || r.wire() == 5) r.repeatedFloats(r.wire(), v -> { r.scope.collection(rotate.size() + 1L); rotate.add(v); }); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 0) debug = r.varint() != 0; else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 0) cubeCount = uint32(r.varint()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(pivot.array()); finite(rotate.array());
        return new Bone(name, parent, pivot.array(), rotate.array(), debug, cubeCount);
    }
    private static Cubes cubes(ProtoReader r) throws IOException {
        r.scope.object(); List<CubeLegacy> cubes = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, cubes, cubeLegacy(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Cubes(cubes);
    }
    private static CubeLegacy cubeLegacy(ProtoReader r) throws IOException {
        r.scope.object(); long faceCount = 0; FloatArray pos = new FloatArray(), uv = new FloatArray(), normal = new FloatArray();
        LongArray posIndex = new LongArray(), uvIndex = new LongArray();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 0) faceCount = uint32(r.varint()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2 || r.wire() == 5) r.repeatedFloats(r.wire(), v -> { r.scope.collection(pos.size() + 1L); pos.add(v); }); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2 || r.wire() == 0) r.repeatedVarints(r.wire(), v -> { r.scope.collection(posIndex.size() + 1L); posIndex.add(uint32(v)); }); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2 || r.wire() == 5) r.repeatedFloats(r.wire(), v -> { r.scope.collection(uv.size() + 1L); uv.add(v); }); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2 || r.wire() == 0) r.repeatedVarints(r.wire(), v -> { r.scope.collection(uvIndex.size() + 1L); uvIndex.add(uint32(v)); }); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 2 || r.wire() == 5) r.repeatedFloats(r.wire(), v -> { r.scope.collection(normal.size() + 1L); normal.add(v); }); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(pos.array()); finite(uv.array()); finite(normal.array());
        r.scope.collection(pos.size()); r.scope.collection(posIndex.size()); r.scope.collection(uv.size());
        r.scope.collection(uvIndex.size()); r.scope.collection(normal.size());
        return new CubeLegacy(faceCount, pos.array(), indices(posIndex), uv.array(), indices(uvIndex), normal.array());
    }
    private static int[] indices(LongArray values) throws IOException {
        long[] raw = values.array(); int[] result = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] > Integer.MAX_VALUE) throw new MxcFormatException(MxcFormatException.Reason.LIMIT, "Index exceeds supported range");
            result[i] = (int) raw[i];
        }
        return result;
    }
    private static AnimationFile animationFile(ProtoReader r) throws IOException {
        r.scope.object(); List<Animation> animations = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, animations, animation(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new AnimationFile(animations);
    }
    private static Animation animation(ProtoReader r) throws IOException {
        r.scope.object(); String name = ""; float length = 0; Integer loop = null; ExpressionValue blend = null;
        List<BoneAnimation> bones = new ArrayList<>(); List<InstructionKeyFrame> instructions = new ArrayList<>();
        List<EventKeyFrame> sounds = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) length = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 0) loop = enum32(r.varint()); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) blend = expressionValue(r.message()); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) add(r, bones, boneAnimation(r.message())); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 2) add(r, instructions, instructionKeyFrame(r.message())); else r.rejectKnownWire(); }
            case 7 -> { if (r.wire() == 2) add(r, sounds, eventKeyFrame(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(length);
        if (blend != null && blend.num() != null) finite(blend.num());
        return new Animation(name, length, loop, blend, bones, instructions, sounds);
    }
    private static ExpressionValue expressionValue(ProtoReader r) throws IOException {
        r.scope.object(); Float num = null; Program program = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) { num = Float.intBitsToFloat(r.fixed32()); program = null; } else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) { program = program(r.message()); num = null; } else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        if (num == null && program == null) num = 0f;
        if (num != null) finite(num);
        return new ExpressionValue(num, program);
    }
    private static BoneKeyFrame boneKeyFrame(ProtoReader r) throws IOException {
        r.scope.object(); float tick = 0; int easing = 0; List<ExpressionValue> pre = new ArrayList<>(), post = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) tick = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 0) easing = enum32(r.varint()); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, pre, expressionValue(r.message())); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) add(r, post, expressionValue(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(tick);
        return new BoneKeyFrame(tick, easing, pre, post);
    }
    private static BoneAnimation boneAnimation(ProtoReader r) throws IOException {
        r.scope.object(); String bone = ""; List<BoneKeyFrame> rotation = new ArrayList<>(), position = new ArrayList<>(), scale = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) bone = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) add(r, rotation, boneKeyFrame(r.message())); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, position, boneKeyFrame(r.message())); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) add(r, scale, boneKeyFrame(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new BoneAnimation(bone, rotation, position, scale);
    }
    private static EventKeyFrame eventKeyFrame(ProtoReader r) throws IOException {
        r.scope.object(); String data = ""; float tick = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) data = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) tick = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(tick);
        return new EventKeyFrame(data, tick);
    }
    private static InstructionKeyFrame instructionKeyFrame(ProtoReader r) throws IOException {
        r.scope.object(); List<Program> programs = new ArrayList<>(); float tick = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, programs, program(r.message())); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) tick = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(tick);
        return new InstructionKeyFrame(programs, tick);
    }

    // ---- animation controllers ----
    private static AnimationControllerFile controllerFile(ProtoReader r) throws IOException {
        r.scope.object(); List<AnimationController> controllers = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, controllers, animationController(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new AnimationControllerFile(controllers);
    }
    private static AnimationController animationController(ProtoReader r) throws IOException {
        r.scope.object(); String name = "", defaultState = null; List<State> states = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) defaultState = r.string(); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, states, state(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new AnimationController(name, defaultState, states);
    }
    private static State state(ProtoReader r) throws IOException {
        r.scope.object(); String name = ""; List<AnimationReference> animations = new ArrayList<>();
        List<Transition> transitions = new ArrayList<>(); List<Program> entry = new ArrayList<>(), exit = new ArrayList<>();
        BlendTransition blend = null; List<String> sounds = new ArrayList<>(); Boolean shortest = null;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) add(r, animations, animationReference(r.message())); else r.rejectKnownWire(); }
            case 3 -> { if (r.wire() == 2) add(r, transitions, transition(r.message())); else r.rejectKnownWire(); }
            case 4 -> { if (r.wire() == 2) add(r, entry, program(r.message())); else r.rejectKnownWire(); }
            case 5 -> { if (r.wire() == 2) add(r, exit, program(r.message())); else r.rejectKnownWire(); }
            case 6 -> { if (r.wire() == 2) blend = blendTransition(r.message()); else r.rejectKnownWire(); }
            case 7 -> { if (r.wire() == 0) shortest = r.varint() != 0; else r.rejectKnownWire(); }
            case 8 -> { if (r.wire() == 2) { r.scope.item(); add(r, sounds, r.string()); } else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new State(name, animations, transitions, entry, exit, blend, sounds, shortest);
    }
    private static Transition transition(ProtoReader r) throws IOException {
        r.scope.object(); String dst = ""; Program condition = Program.EMPTY;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) dst = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) condition = program(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new Transition(dst, condition);
    }
    private static AnimationReference animationReference(ProtoReader r) throws IOException {
        r.scope.object(); String name = ""; Program condition = Program.EMPTY;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) condition = program(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new AnimationReference(name, condition);
    }
    private static BlendTransition blendTransition(ProtoReader r) throws IOException {
        r.scope.object(); Float linear = null; List<BlendPoint> points = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) linear = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) add(r, points, blendPoint(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        if (linear != null) finite(linear);
        return new BlendTransition(linear, points);
    }
    private static BlendPoint blendPoint(ProtoReader r) throws IOException {
        r.scope.object(); float key = 0, value = 0;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 5) key = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 5) value = Float.intBitsToFloat(r.fixed32()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        finite(key, value);
        return new BlendPoint(key, value);
    }
    private static StringData stringData(ProtoReader r) throws IOException {
        r.scope.object(); List<UserFunction> functions = new ArrayList<>();
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) add(r, functions, userFunction(r.message())); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new StringData(functions);
    }
    private static UserFunction userFunction(ProtoReader r) throws IOException {
        r.scope.object(); String name = ""; Program body = Program.EMPTY;
        while (r.next()) switch (r.field()) {
            case 1 -> { if (r.wire() == 2) name = r.string(); else r.rejectKnownWire(); }
            case 2 -> { if (r.wire() == 2) body = program(r.message()); else r.rejectKnownWire(); }
            default -> r.skipUnknown(r.wire());
        }
        return new UserFunction(name, body);
    }

    private record MapEntry(String key, ProtoReader value) {}
    private static MapEntry mapEntry(ProtoReader entry) throws IOException {
        entry.scope.object(); String key = ""; ProtoReader value = null;
        while (entry.next()) switch (entry.field()) {
            case 1 -> { if (entry.wire() == 2) key = entry.string(); else entry.rejectKnownWire(); }
            case 2 -> { if (entry.wire() == 2) value = entry.message(); else entry.rejectKnownWire(); }
            default -> entry.skipUnknown(entry.wire());
        }
        if (value == null) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED, "Missing map message value");
        return new MapEntry(key, value);
    }
    private static <T> void add(ProtoReader reader, List<T> list, T value) throws IOException {
        reader.scope.collection(list.size() + 1L);
        list.add(value);
    }
    private static long uint32(long value) throws IOException {
        if ((value & ~0xFFFFFFFFL) != 0) throw new MxcFormatException(MxcFormatException.Reason.MALFORMED,
                "uint32 field exceeds 32 bits");
        return value;
    }
    private static void finite(float... values) {
        // Raw typed views preserve every IEEE-754 bit. Semantic validation records non-finite values.
        Objects.requireNonNull(values);
    }
    private static final class FloatArray {
        private float[] values = new float[16];
        private int size;
        void add(float value) {
            if (size == values.length) values = Arrays.copyOf(values, Math.multiplyExact(size, 2));
            values[size++] = value;
        }
        float[] array() { return Arrays.copyOf(values, size); }
        int size() { return size; }
    }
    private static final class LongArray {
        private long[] values = new long[16];
        private int size;
        void add(long value) {
            if (size == values.length) values = Arrays.copyOf(values, Math.multiplyExact(size, 2));
            values[size++] = value;
        }
        long[] array() { return Arrays.copyOf(values, size); }
        int size() { return size; }
    }
}
