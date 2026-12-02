# spm-core

Independent, host-neutral 3D model runtime in Java 17-compatible bytecode (`dev.spm.core:*`, version `1.0.0`), with an optional Rust SIMD compute library (`native-rust/`).

- **Java scalar baseline is mandatory:** the pure-Java path runs everywhere without native binaries or `jdk.incubator.vector`.
- **Explicit SIMD is Rust-only:** `native-rust/` provides optional JNI/C ABI acceleration (`SSE2`, `AVX`, `AVX2`, `AVX2+FMA`, `AVX-512` on x86/x86_64; `NEON` on aarch64) verified by explicit path, SHA-256 digest, and ABI handshake before loading.
- **Host-neutral by design:** Minecraft, mod loaders, GPU buffers/shaders, Cloud/P2P transport, and game effects live outside `spm-core` in the host application (such as Sparkle's Morpher).

---

## Upstream References & Provenance

`spm-core` is an independent clean-room runtime. Every upstream reference and redistributed fixture is tracked explicitly in [`provenance/allowed-sources.json`](provenance/allowed-sources.json), [`NOTICE`](NOTICE), and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

### Reference & Attribution Matrix

| Upstream Project | Pinned Revision | Upstream License | How It Is Used in `spm-core` | Source / Assets Incorporated? |
|---|---|---|---|---|
| **[YesSteveModel/YesSteveModel](https://github.com/YesSteveModel/YesSteveModel)** | `c0fff0bc99c58ff623e2f2acc2545521bdd8909c` | Apache-2.0 | Model, material, animation, and runtime behavior specification only. | **No.** No upstream source code, binary, or artwork is included. |
| **[AndreaFrederica/OhMyYesSteveModel](https://github.com/AndreaFrederica/OhMyYesSteveModel)** | `d2536542747a1aa5c02594827f579171c525843c` | Apache-2.0 | 1) Historical YSM format specifications (V1/V2 raw archives, V3 envelopes, compiled payloads 1–32) and independent Java runtime semantics.<br>2) Historical wire primitives (`ModifiedCityHash`, `HistoricalChaCha`, `Mt19937` in `runtime/java-v3/.../legacy/java/`) independently reimplemented in `codec` (`LegacyHash`, `LegacyCipher`).<br>3) **Verbatim synthetic test vectors** under `verification/src/test/resources/ysm/`. | **Test vectors only** (`verification/src/test/resources/ysm/`), redistributed unmodified under **Apache-2.0**. No upstream Java/native implementation source or artwork is included. |
| **[JannisX11/blockbench](https://github.com/JannisX11/blockbench)** | `ec0b2827104d0799c153bfb5f867579c0c44652f` (historical `813379d114aab14a2ff1e40e4bba6985dfa6844e`) | GPL-3.0 | `.bbmodel` file-format and transform-order (`ZYX`/`XYZ`) specification for `format-bbmodel`. | **No.** No Blockbench JS/TS source code or assets are included. |
| **[KhronosGroup/glTF](https://github.com/KhronosGroup/glTF)** | `60d514b8079f19230a2f49ef5884dd09fa3feb6d` | CC-BY-4.0 | glTF 2.0 / GLB container, accessor, buffer, node transform, skinning, morph target, PBR material, and animation specification for `format-gltf` and `GltfAnimationLibrary`. | **No.** Independently written importer and evaluator; no upstream code or fixtures copied. |
| **[FiguraMC/Figura](https://github.com/FiguraMC/Figura)** | `7afeb6a2f7635cfbad87ec65fe116cd3cfd4cdaa` | LGPL-2.1 *(pinned historical commit only)* | Avatar container, NBT/BBModel layout, and Lua API contract specification for `format-figura` and `script-lua`. | **No.** Independently written pure-Java adapter, NBT reader, and bounded Lua 5.3 VM; no Figura code, artwork, or later PolyForm releases used. |

### Historical Wire Primitive & Dependency Notices

- **CityHash** (Copyright (c) 2011 Google, Inc. — MIT): `codec` (`dev.spm.core.codec.legacy.LegacyHash`) implements the historical modified-constant / reversed-reduction wire hash documented in OhMyYesSteveModel. The MIT permission and warranty notice is bundled in [`codec/src/main/resources/META-INF/spm-core/legacy-third-party.txt`](codec/src/main/resources/META-INF/spm-core/legacy-third-party.txt) and inside the published `codec` JAR.
- **ChaCha / HChaCha** (`floodyberry/chacha-opt` — Public Domain / MIT): Attribution for the dynamic ChaCha stream semantics in `dev.spm.core.codec.legacy.LegacyCipher` is retained in [`legacy-third-party.txt`](codec/src/main/resources/META-INF/spm-core/legacy-third-party.txt).
- **Verifiable Test Vectors (Apache-2.0)**: The 34 historical wire vectors (`verification/src/test/resources/ysm/historical/v1.wire`–`v32.wire`, including `v5-face.wire` and `v32-infinite-animation.wire`) and `legacy_v3_dynamic_vector.ysm` are verbatim copies from `AndreaFrederica/OhMyYesSteveModel` (`d2536542747a1aa5c02594827f579171c525843c`). Per-file SHA-256 digests and provenance notes live in [`verification/src/test/resources/ysm/historical/hashes.json`](verification/src/test/resources/ysm/historical/hashes.json), [`PROVENANCE.md`](verification/src/test/resources/ysm/PROVENANCE.md), and [`LICENSE`](verification/src/test/resources/ysm/LICENSE).
- **External Runtime & Build Dependencies (Not Relicensed)**:
  - `io.airlift:aircompressor:0.27` (Apache-2.0) — Zstd compression/decompression consumed by `format-ysm` as an ordinary dependency.
  - `com.google.code.gson:gson:2.10.1` (Apache-2.0) — JSON support consumed by `format-v3d`.
  - Gradle Wrapper (`gradle/wrapper/gradle-wrapper.jar`, `gradlew`, `gradlew.bat`) — unmodified Apache-2.0 build tooling.

### Strict Exclusions

By repository policy (enforced by [`scripts/audit_core.py`](scripts/audit_core.py) and [`provenance/allowed-sources.json`](provenance/allowed-sources.json)):

- **OpenYSM** source code, native binaries (`ysm-core.dll`, `libysm-core.so`, `libysm-core.dylib`, `com.elfmcys.yesstevemodel.*`, `com.ysm.parser.*`), behavior oracles, and fallbacks are **strictly excluded**.
- Unreviewed legacy Sparkle Morpher algorithms, post-LGPL PolyForm Figura releases, and upstream model artwork are excluded.

---

## Architecture & Modules

### Java Product Modules (`dev.spm.core:*`)

| Module | Responsibility |
|---|---|
| `api` | Public host-neutral contracts (`ModelDocument`, `ModelAsset`, `Skeleton`, `BonePose`, `MeshSkin`, `SkinningMethod`, `SdefParameters`, `MorphTarget`, `DecodePolicy`, `ResourceBudget`, `CancellationToken`, `ImportRequest`, `ImportResult`, `ModelFormatAdapter`). Strictly restricted to `java.*` and `dev.spm.core.api.*` imports. |
| `acceleration-api` | Compute SPI (`CpuComputeProvider`, `Isa`, `ScalarTransforms`, `TransformResult`). |
| `codec` | `CacheEnvelopeCodec` and `dev.spm.core.codec.legacy` (`LegacyHash`, `LegacyCipher`). |
| `format-common` | Shared bounded JSON reader and quota accounting (`BoundedJson`). |
| `format-ysm` | YSM V1/V2 raw archives (`YsmArchiveCodec`), V3 encrypted envelopes (`YsmEnvelopeCodec`), historical compiled payloads 1–32 (`YsmHistoricalCodec`, `YsmModelImporter`). |
| `format-bedrock` | Bounded Bedrock geometry (`minecraft:geometry` `1.12.0`/`1.16.0`) importer (`BedrockJsonImporter`). |
| `format-bbmodel` | Bounded Blockbench `.bbmodel` project importer with a documented capability-downgrade path for 4.0–5.x projects (`BbmodelJsonImporter`, `ZYX` / `XYZ` rotation order, `BbmodelDiagnostic`) and a host-neutral clip evaluator for the animations it archives (`BbmodelAnimationLibrary`). |
| `format-v3d` | Verified V3D package codec, manifest, metadata, and package validation (`V3dCodec`, `V3dManifest`, `V3dMetadata`, `V3dPackage`). |
| `format-gltf` | Bounded glTF 2.0 and GLB v2 importer (`GltfModelImporter`, `GltfAccessors`, `GltfTransforms`). |
| `format-figura` | Bounded `.figura`/`.figura.zip` and `avatar.nbt` importer (`FiguraAssetImporter`), NBT reader (`FiguraNbtDecoder`, `NbtReader`), vector math (`FiguraVectorApi`), and stateful avatar runtime (`FiguraAvatarRuntime`). |
| `script-lua` | Independently written pure-Java bounded Lua 5.3 runtime (`LuaVm`, `LuaLexer`, `LuaParser`, `LuaEvaluator`, `LuaStdLib`, `LuaPatterns`, `LuaBudget`). |
| `scene` | Animation players, controllers, Molang compiler/evaluator, and lifecycle hooks (`SceneInstance`, `PoseAnimationLibrary`, `PoseAnimationPlayer`, `PoseAnimationController`, `GltfAnimationLibrary`, `ControllerRuntime`, `MolangProgram`, `MolangFunctionLibrary`, `MolangBindings`, `MolangHooks`, `EffectTimeline`, `EffectCursor`, `AnimationDecodeLimits`, `PeerScriptPolicy`). |
| `render-cpu` | Mandatory Java scalar compute backend (`JavaComputeProvider`, `JavaCpuRenderer`, `BoneEvaluator`, `SkinningRenderer`, `MorphApplicator`). |
| `native-jni` | Optional JNI bridge (`NativeComputeProvider`, `NativeTransforms`, `NativeBoneEvaluator`, `NativeRigidRenderer`, `NativeArena`). |
| `runtime` | Frame composition (`ModelFrameRenderer`, `WeightedFrameRenderer`, `CpuFrame`, `BoneWirePacker`, `ResourceRegistry`). |
| `parser` | Unified model import entry point (`SpmModelParser`, `RawYsmParser`, `V3dModelAdapter`). |

### Verification & Native Workspace

- `verification` / `integration-tests` — Non-published test suites covering cross-format equivalence, cache wire compatibility, skinning math, weighted frames, glTF/Figura pipelines, retained asset budgets, Apache-2.0 historical YSM vectors, and explicit native JNI integration.
- `native-rust/` — Rust (`1.98`) workspace containing `spm-native-abi`, `spm-render-scalar`, `spm-render-simd`, and `spm-native-jni` (producing `spm_core_native.dll` / `libspm_core_native.so` / `libspm_core_native.dylib`).

---

## Capabilities & Use

### Unified Model Import (`parser`)

`dev.spm.core.parser.SpmModelParser` is the unified import entry point—no separate native parser binary is required. It handles YSM V1/V2 archives, V3 envelopes, compiled historical payloads 1–32, verified V3D packages, Bedrock/BBModel geometry subsets, glTF 2.0 / GLB, and Figura archives. `FormatHint.AUTO` detects file domains automatically; headerless compiled payloads require `FormatHint.YSM_PAYLOAD`.

```java
var policy = DecodePolicy.localModel(); // or DecodePolicy.conservative() for untrusted/remote input
var budget = new ResourceBudget(256L << 20);
var cancel = new CancellationToken();

var request = new ImportRequest(
    new ModelSource("local-model", new ResourceKey("avatar.ysm"), authorizedResolver),
    FormatHint.AUTO, policy, budget, cancel);

try (ImportResult imported = new SpmModelParser().importModel(request)) {
    for (var model : imported.models()) {
        try (CpuFrame frame = ModelFrameRenderer.render(
                model.asset(), model.asset().document().bindPose(), budget, cancel)) {
            // Submit frame.meshes() through the Host's graphics implementation.
        }
    }
}
```

Key format notes:

- **Extensions:** Additional formats register via `new SpmModelParser(List<ModelFormatAdapter>)` with unique `formatId`s, bounded read-only probing, and exact root snapshot replay.
- **YSM:** Raw YSM authoring JSON accepts C/Java comments while generic JSON remains strict. `YsmModelImporter` projects representable historical variants into `ModelDocument` while retaining archival tree/resource metadata.
- **glTF 2.0 / GLB (`gltf2`):** Maps node TRS/matrix hierarchies, `JOINTS_0`/`WEIGHTS_0`/inverse bind matrices, morph targets & weights, PBR materials & texture references, and `LINEAR`/`STEP`/`CUBICSPLINE` animations (`GltfAnimationLibrary`). Bounded external buffers/images resolve relative to the logical entry; base64 data URIs are supported. Sparse accessors and unsupported required extensions are explicitly rejected.
- **Figura (`figura`):** Reads `.figura` / `.figura.zip` archives and `avatar.nbt` bundles, Blockbench models and animations, embedded/archive PNG textures, `.ogg` sound assets, and `.lua` scripts executed in the bounded pure-Java Lua 5.3 runtime (`FiguraAvatarRuntime`). Nested archives and unsafe path traversal remain rejected.
- **V3D:** Uses a logical `v3d.json` entry and authorized sibling resources, validating decrypted sources against declared wire & hashes; filesystem cache publication remains Host-owned.
- **Skinning & Frames (`runtime`):**
  - Rigid per-bone meshes run through `CpuComputeProvider` (`JavaComputeProvider` by default, or an explicitly loaded `NativeComputeProvider.load(path, expectedSha256, Isa.AUTO)`).
  - Weighted meshes (`ModelFrameRenderer.render(..., SkinningRig, SkinState, ...)`) run `BDEF`, `SDEF`, and `QDEF` skinning plus additive `MorphTarget` deltas through `WeightedFrameRenderer` and `SkinningRenderer`.
- **Ownership & Budgets:** `ImportResult`, `ModelAsset`, decoded payloads, and `CpuFrame` instances are `AutoCloseable` and must be closed. `ResourceRegistry` binds leases to concrete generations so replacement or late asynchronous completion cannot retire a newer asset. `DecodePolicy` distinguishes strict limits (`conservative()`) from local workloads (`localModel()`), and `ResourceBudget.peakUsed()` tracks admitted allocation credits rather than JVM heap size.

### Scene, Animation & Molang (`scene`)

- `PoseAnimationLibrary`, `PoseAnimationPlayer`, `PoseAnimationController`, `GltfAnimationLibrary`, and `ControllerRuntime` evaluate TRS animation trees, clip delays/weights, channel overrides, and shortest-axis blending into `BonePose`.
- `SceneInstance` evaluates numeric and typed Molang (`MolangProgram.evaluateValue` / `evaluate`), `MolangFunctionLibrary`, `MolangHooks` (transactional lifecycle & reverse-order defer flushing), and `EffectTimeline` / `EffectCursor.claim(frame, owner.generation())`.
- `SceneInputs` accepts immutable `MolangBindings` snapshots (no executable host callbacks or game objects). Unsampled queries fail explicitly with `MolangException.bindingRequest()` so the Host can retry with an enriched snapshot.
- `AnimationDecodeLimits` and `PeerScriptPolicy` separate local-asset budgets from shared per-frame Peer budgets (with a 512 active AST depth ceiling).

---

## Build & Verification

Build with **JDK 25** (product modules target `--release 17` with `-Xlint:all -Werror`). Tests can run on Java 17, 21, or 25. Optional native builds require **Rust `1.98.1`** (see `native-rust/rust-toolchain.toml`). Full verification scripts require **Python 3.11+**.

```sh
# Java build & unit/verification suites
./gradlew check

# Select a different test runtime JVM (e.g., Java 17)
./gradlew check -PspmTestJavaVersion=17

# Rust native checks & release build
cd native-rust
cargo fmt --all --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
cargo build --release --locked
```

Run explicit native JNI integration against a library built from this checkout (`spm_core_native.dll` on Windows, `libspm_core_native.so` on Linux, `libspm_core_native.dylib` on macOS):

```sh
./gradlew :integration-tests:test -PspmNativeLibrary=/absolute/path/to/libspm_core_native.so
```

On Windows, [`scripts/verify.ps1`](scripts/verify.ps1) runs Gradle verification, Python tooling tests, source/bytecode/JAR isolation auditing (`scripts/audit_core.py`), and platform matrix generation:

```powershell
.\scripts\verify.ps1 -Native -TestJavaVersion 25
```

Additional release/evidence tasks:

- `./gradlew bundleArtifacts` — builds binary, sources, javadoc JARs, POMs, and dependency inventories.
- `./gradlew sbom` — emits an SPDX 2.3 JSON SBOM (`build/reports/sbom.spdx.json`) for the exact Git `HEAD` and resolved Gradle closure.
- `./gradlew publishCandidate` + `scripts/package_candidate.py` — stages an immutable local Maven repository under `build/candidate-dist/` (verified by `scripts/validate_candidate_consumer.py` on JRE 17).

---

## Current Boundaries

- **Host responsibilities:** GPU vertex/bone buffers, render passes, shader layouts, resource reload fences, Minecraft/Loader adapters, Cloud/P2P identity & networking, and game-side effect execution belong to the Host (SPM), not `spm-core`.
- **Native acceleration scope:** `NativeTransforms.load(path, expectedSha256)` never downloads binaries and rejects incompatible ABIs before activation. If a native load fails before binding, execution stays on the Java path; if a broken native library has already entered the JVM, a fresh process may be needed to replace bindings. `NativeComputeProvider` accelerates rigid bone/vertex evaluation; weighted `BDEF`/`SDEF`/`QDEF` + morph skinning executes on the Core scalar path.
- **Format boundaries:** MMD (`PMX`/`PMD`/`VMD`), VRM/VRMA, FBX, and BVH are outside `spm-core`. Bedrock imports currently require one supported geometry per request. BBModel projects import from `format_version` 4.0 upwards; element types without cube geometry (`mesh`, plugin types) are retained as transform-only bones, non-unit node scales and `rescale` cubes import instead of failing, and every such decision is reported as a `BbmodelDiagnostic` rather than applied silently. A Figura archive skips one unreadable `.bbmodel` with a `model-skipped` diagnostic while its siblings import; a batch whose models all fail, and every request-level limit, still fails as a whole. Historical bone flags without an established allowed-source runtime mapping preserve exact archival values and report an explicit variant limitation rather than guessed behavior.
- **Verification honesty:** Core unit tests do not certify Minecraft/Loader compatibility-mod behavior or real Host Peer counting. Cross-compiled native targets (such as `aarch64-linux-android`) and unexecuted OS/ISA targets are recorded honestly in `scripts/platform_matrix.py` rather than claimed as executed support.

---

## Changelog

### 1.3.7 — cue payload across loops, and euler reordering

Two gaps a Host was working around.

1. **A looping cue keeps its author payload.** `BbmodelAnimationLibrary.soundCues/particleCues`
   re-time a cue on every loop pass; the rebuilt cue used to carry only time and effect name, so a
   particle fired on the second pass lost its `locator` and `pre_effect_script` and a Host had to look
   them up again by (time, name). The pass now moves the time and nothing else. Pinned by
   `BbmodelCueFieldsTest.aLoopingWindowKeepsTheAuthorFieldsOnEveryPass`, which asks one looping cue for
   the second pass and for a window spanning both.
2. **`AnimationSampler.reorder`** expresses one rotation in another euler order:
   `reorder(double[] euler, EulerOrder from, EulerOrder to)`, with
   `enum EulerOrder { ZYX, XYZ }` (ZYX is Core's `Rx*Ry*Rz`; XYZ is `Rz*Ry*Rx`), plus
   `toMatrix(euler, order)` / `fromMatrix(matrix, order)` / `transpose(matrix)` and the
   order-preserving `toConvention(euler, AxisConvention from, AxisConvention to)`. Gimbal lock uses
   the same deterministic rule as `fromMatrix` (x pinned to zero). A Host that turned an XYZ pose into
   a ZYX one by composing, transposing and re-decomposing by hand can delete that code: the identity
   it implements is now one call, and the tests check it against a hand-built rotation matrix
   (`AnimationSamplerReorderTest`, 500 random triples, 1e-9).

**Fixed-clock boundary (deliberate).** `PoseAnimationPlayer` and `CodedAnimationCollection` advance on
a fixed 1/60 s clock, and their controller semantics — transition evaluation, catch-up, `life_time`
— are defined on that clock, so they do not accept a variable frame delta. A Host that needs
per-frame `delta_time` (for `anim_time_update`, or to sample at its own frame rate) calls
`PoseAnimationLibrary.sample(name, elapsedSeconds, context, bindPose[, drive])` with `delta_time` in
the context, or `BbmodelAnimationLibrary.sample(name, seconds, deltaSeconds, ...)`; that is the
supported path, not a workaround.

### 1.3.6 — three seams a Host could not open itself

Three capabilities existed inside the runtime but had no way in: `anim_time_update` could not reach
per-frame playback, the axis conventions had no inverse, and a particle cue could not carry the
author's locator. This release opens them without changing any existing signature's meaning.

1. **`anim_time_update` in per-frame playback.** `PoseAnimationLibrary` now decodes
   `anim_time_update` and applies it once per sample, before any key is read: the clip rewrites its
   own sampling time, reading `query.delta_time` from the caller's `MolangContext`. A non-finite or
   negative result is ignored rather than allowed to corrupt a pose, and a clip without the field is
   bit-identical at any delta. `CodedAnimationCollection` keeps its fixed-step `delta_time` by
   design — its controller semantics are defined on a fixed clock — so a variable-frame Host drives
   `PoseAnimationLibrary.sample(...)` (or `BbmodelAnimationLibrary.sample(name, t, delta, ...)`) with
   a context carrying its real frame delta.
2. **The inverse axis conversion.** `AnimationSampler.toMatrix(euler)` composes Core's
   `Rx*Ry*Rz` into a row-major 3x3, `fromMatrix(matrix)` decomposes it, and
   `toConvention(matrix, convention)` / `fromConvention(euler, convention)` are the inverse pair of
   the existing `convert(value, convention, axis)`. Gimbal lock is not an error and not an ambiguity
   for the caller: `x` is pinned to zero and `z` carries the rotation, which reproduces the same
   matrix deterministically. No new matrix type is introduced and nothing depends on a math library.
3. **Cue metadata.** `BbmodelAnimationLibrary.Cue` gained `locator` and `preEffectScript`, carried
   verbatim from `particle_effects[].locator` and `particle_effects[].pre_effect_script`; either is
   `null` when the author wrote none, and `locatorName()` / `preEffectScriptText()` return
   `Optional`. Binary compatibility: the `Cue(double, String)` constructor is kept and delegates with
   both new components `null`, so a caller compiled against the 1.3.4/1.3.5 shape still links and
   behaves as before. The canonical four-argument constructor is the new shape; the record's
   `equals`/`hashCode`/`toString` follow it, which is the one behavioural difference a caller can
   observe.

### 1.3.5 — package classification, capability summary, and one sampler

An architecture audit of the format layer found dead dependencies, one asymmetric adapter
registration, four Blockbench fields that were parsed and never applied, and four copies of the same
curve arithmetic. This release closes all of it, so a Host can route, describe and animate an import
without owning any of it.

**Format layer**

1. **Dead dependencies removed.** `runtime` no longer depends on `format-bedrock`/`format-ysm`
   (zero references); `:runtime:dependencies --configuration compileClasspath` now lists only `api`,
   `acceleration-api`, `scene` and `render-cpu`. `format-v3d` keeps `format-ysm` — `V3dCodec` really
   calls `YsmEnvelopeCodec.decode` for the envelope inside a package.
2. **Uniform adapter registration.** Every format is a `ModelFormatAdapter` now, including the
   built-ins (`BedrockModelAdapter`, `BbmodelModelAdapter`, `YsmModelAdapter`), and `SpmModelParser`
   contains no format branch: it takes one snapshot, asks the adapters, and runs one transaction.
   Caller-supplied adapters are consulted first, so a Host can shadow a built-in; `FormatHint` is
   unchanged, and adding a format no longer edits `api`.
3. **Content probes belong to their format.** Automatic selection shares one bounded parse through
   `JsonKeys`/`DocumentProbe`, and each adapter answers with its own rule
   (`minecraft:geometry`, `elements`+`outliner`, `asset`+`buffers`), reached through the new
   `ModelFormatAdapter.acceptsDocument` default method.
4. **Format internals moved down.** `RawYsmParser`/`RawYsmJson` live in `format-ysm`;
   `V3dModelAdapter` lives in `format-v3d`; the transactional glue (`ImportTransaction`) and the
   bounded snapshot reader (`InputSnapshot`) are public in `format-common`. `parser` now imports only
   `api`, `format-common` and the format modules.
5. **`PackageClassifier`** (`format-common`) maps entry names to a `ModelSourceKind`, carrying the
   three behaviours that cost real packs: local-code-page (GBK) entry-name fallback, backslash
   separator normalisation, and single-wrapper-directory stripping. It reads names only, so a zip
   bomb costs nothing.
6. **`ImportResult.summary()`** returns an optional `ModelSummary` — source kind, measured
   `AnimationCapabilities`, variant count, and the author's slot names verbatim. Additive: an adapter
   that predates it still returns a usable result, and `AnimationCapabilities.Coverage` distinguishes
   a measurement from "this path does not report capability".
7. **Blockbench animation fields now apply.** `blend_weight` scales the clip (Molang included),
   `start_delay` holds it at its first key, `anim_time_update` replaces the Molang time (with
   `query.delta_time` from the new overload), and `sound_effects`/`particle_effects` are released
   through `soundCues`/`particleCues` with authored window and loop wrapping. `timeline` is archived
   and *declared* as not applied instead of being silently dropped.
8. **`BbmodelControllerLibrary`** evaluates `animation_controllers`: states, authored weights,
   array/map/unconditional transitions, `initial_state`, and a `Machine` that advances by Molang
   condition. Uncompilable conditions and unknown targets are dropped at compile time.
9. **One sampler.** `scene.AnimationSampler` owns the segment selection and the linear/step/
   cardinal/historical-YSM/non-uniform curve arithmetic that `PoseAnimationLibrary`,
   `BbmodelAnimationLibrary`, `FiguraAnimationSupport` and `GltfAnimationLibrary` each carried. Budget
   accounting stays at each call site (per track, per bone, per search step), and axis conventions
   (`LITERAL`, `POSITIVE_DEGREES`, `YSM_DEGREES`) are named rather than merged, because YSM bone space
   negates x and y while Blockbench authors positive degrees.
10. **Tests pin the migration.** Golden values were recorded from the pre-migration code and are
    asserted afterwards, including X and Y axes (the older suites only checked Z); a randomised
    reference test checks segment selection against an independent implementation; and the two
    uniform profiles are proven algebraically identical, with the non-uniform profile differing only
    when key spacing is uneven.

### 1.3.4 — native BBModel/Figura compatibility and a public animation library

A Host that imported real Blockbench and Figura work itself needed a converter in front of this
runtime: `SpmModelParser` → `ModelDocument` only understood a narrow subset, and `.bbmodel`
animation data was archived but not evaluable. This release moves that work into the Core format
layer, so a plain `.bbmodel` yields geometry, textures and samplable keyframes with no Host-side
pre-baking. Ten changes, each pinned by a module-level test:

1. **Version capability instead of a whitelist.** `format_version` `4.0` and upwards imports;
   `4.0–4.8` take the documented **downgrade path** (legacy 4.x group rules, reported as
   `version-downgrade`). An unreadable or newer-than-implemented version imports under the newest
   rules instead of failing.
2. **Blank texture paths.** `relative_path: ""` — what Blockbench writes beside an embedded base64
   `source` — is the absence of a path, not an invalid one.
3. **Windows separators.** ZIP entries authored with `\` are normalized in both the local-entry loop
   and the central directory, matching the runtime's script-key normalization.
4. **Texture extensions and unknown companions.** `.jpg/.jpeg/.webp/.gif` are accepted; an
   unrecognised entry is skipped with a diagnostic instead of failing the archive.
5. **Model-level isolation.** One unreadable `.bbmodel` is skipped as `model-skipped` while its
   siblings import. A batch whose models all fail, and every request-level limit, still fails whole.
6. **Downgradable element shapes.** `mesh`/plugin element types become transform-only bones, non-unit
   node `scale` reaches the bind pose, `rescale` cubes keep their authored box and UVs, and elements
   the outliner never placed attach to the root bone.
7. **Tolerant field reading.** A scalar `rotation` (`[0,0,v]`), null or object texture paths, null
   dimensions and non-numeric face `tint`/`rotation` degrade with a diagnostic rather than throwing.
8. **`groups[]` for every version.** A thin outliner recovers group name, origin and rotation from
   `groups[]` on 4.9/4.10 as well as 5.0.
9. **`visibility` / `mirror_uv`** are verified end-to-end: hidden bits reach `BonePose`, mirrored box
   UVs reach the generated faces and `Face.mirrored`.
10. **New public API** — `dev.spm.core.format.bbmodel.BbmodelAnimationLibrary`
    (`compile(ModelDocument[, ScriptBudget])`, `names()`, `clip()`, `lengthSeconds()`, `loop()`,
    `sample(name, seconds, rotations, translations, scales)`, sound/particle cues) and
    `BbmodelDiagnostic` (stable degradation codes such as `version-downgrade`, `element-degraded`,
    `orphan-attached`, `model-skipped`). `BbmodelJsonImporter` gains overloads that collect them.

---

## License

`spm-core` uses a **component-split mixed license**:

- **Independently written `spm-core` sources** (Java modules, `native-rust/`, Gradle build logic, and `scripts/`): **MIT License** — see [`LICENSE`](LICENSE).
- **Redistributed historical YSM test vectors** (`verification/src/test/resources/ysm/`): **Apache License 2.0** (verbatim copies from `AndreaFrederica/OhMyYesSteveModel`) — see [`verification/src/test/resources/ysm/LICENSE`](verification/src/test/resources/ysm/LICENSE).
- **Historical algorithm notices** (CityHash MIT, ChaCha/HChaCha Public Domain/MIT): shipped in [`codec/src/main/resources/META-INF/spm-core/legacy-third-party.txt`](codec/src/main/resources/META-INF/spm-core/legacy-third-party.txt).
- **External dependencies & Gradle wrapper**: remain under their own licenses (see `NOTICE` and `THIRD_PARTY_NOTICES.md`).

[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) is the authoritative component-by-component split.
