package dev.spm.core.api.action.runtime;

import dev.spm.core.api.ModelSourceKind;
import dev.spm.core.api.action.ActionBindingTable;
import dev.spm.core.api.action.ActionFormatKind;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;
import dev.spm.core.api.action.ActionResolutionSource;
import dev.spm.core.api.action.EngineActionLibrary;
import dev.spm.core.api.action.ResolvedClipName;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Format mapping and YSM legacy-convention parity of {@link ModelBindingCompiler}. */
class ModelBindingCompilerTest {

    @Test
    void sourceKindsMapLikeTheHostModelSourceFormatSwitch() {
        // YSM native / built-in sample / unknown all compile as YSM.
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.YSM_MANIFEST));
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.YSM_LEGACY_ARCHIVE));
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.YSM_COMPILED_WIRE));
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.UNKNOWN));
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind((ModelSourceKind) null));
        // Formats without an action binder keep falling back to the YSM family.
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.GLTF_GLB));
        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.V3D_PACKAGE));
        assertEquals(ActionFormatKind.BBMODEL, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.BBMODEL_PROJECT));
        assertEquals(ActionFormatKind.BBMODEL, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.BEDROCK_PACK));
        assertEquals(ActionFormatKind.FIGURA, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.FIGURA_AVATAR));
        assertEquals(ActionFormatKind.FIGURA, ModelBindingCompiler.toActionFormatKind(ModelSourceKind.FIGURA_NBT));

        assertEquals(ActionFormatKind.YSM, ModelBindingCompiler.normalizeFormat(null));
        assertEquals(ActionFormatKind.FIGURA, ModelBindingCompiler.normalizeFormat(ActionFormatKind.FIGURA));
    }

    @Test
    void ysmInventoriesGainTheLegacyMaceSpearAndShieldConventions() {
        ModelBindingCompiler.CompiledModelActions compiled = ModelBindingCompiler.compile(
                "mace_and_spear",
                ActionFormatKind.YSM,
                List.of("hold_mainhand$minecraft:mace", "swing$minecraft:mace",
                        "hold_mainhand:spear", "use_mainhand:spear", "swing:spear",
                        "use_mainhand:shield"),
                List.of());

        ActionBindingTable table = compiled.bindingTable();
        assertEquals("hold_mainhand$minecraft:mace", clip(table, "action.item_hold:mace"));
        assertEquals("swing$minecraft:mace", clip(table, "action.item_swing:mace"));
        assertEquals("hold_mainhand:spear", clip(table, "action.item_hold:trident"));
        assertEquals("use_mainhand:spear", clip(table, "action.item_use:trident"));
        assertEquals("swing:spear", clip(table, "action.item_swing:trident"));
        assertEquals("use_mainhand:shield", clip(table, "action.item_use:block"));
        assertEquals(ActionFormatKind.YSM, compiled.format());
        assertNotNull(compiled.thirdPersonReport());
        assertNotNull(compiled.firstPersonReport());
        assertEquals("mace_and_spear", compiled.thirdPersonReport().modelId());
    }

    @Test
    void callerExplicitBindingsOverrideTheConventions() {
        ActionId mace = ActionId.of("action.item_hold:mace");
        ModelBindingCompiler.CompiledModelActions compiled = ModelBindingCompiler.compile(
                "override",
                ActionFormatKind.YSM,
                List.of("hold_mainhand$minecraft:mace", "hold_mainhand:mace#custom"),
                List.of(),
                Map.of(mace, "hold_mainhand:mace#custom"),
                Map.of());

        assertEquals("hold_mainhand:mace#custom", clip(compiled.bindingTable(), "action.item_hold:mace"));
        assertSame(compiled.engineLibrary(), EngineActionLibrary.empty());
    }

    @Test
    void conventionsNeverApplyToNonYsmFormatsOrEmptyInventories() {
        assertEquals(Set.of(), ModelBindingCompiler.compile(
                "bbmodel",
                ActionFormatKind.BBMODEL,
                List.of("hold_mainhand:spear", "use_mainhand:shield"),
                List.of()).bindingTable().explicitBindings(ActionPerspective.THIRD_PERSON).keySet());

        assertEquals(Set.of(), ModelBindingCompiler.compile(
                "empty_ysm",
                ActionFormatKind.YSM,
                List.of(),
                List.of()).bindingTable().explicitBindings(ActionPerspective.THIRD_PERSON).keySet());
    }

    @Test
    void nullModelIdAndNullFormatFallBackToTheHistoricalDefaults() {
        ModelBindingCompiler.CompiledModelActions compiled = ModelBindingCompiler.compile(
                null, null, List.of("idle"), List.of());

        assertEquals(ActionFormatKind.YSM, compiled.format());
        assertEquals("unknown", compiled.thirdPersonReport().modelId());
        assertEquals("unknown", compiled.firstPersonReport().modelId());
        assertEquals(ActionResolutionSource.MODEL, compiled.resolver()
                .resolve(ActionId.of("action.idle"), compiled.format(), compiled.bindingTable(),
                        ActionPerspective.THIRD_PERSON).source());
    }

    @Test
    void engineLibraryComesFromTheInjectedSourceInsteadOfAHostPresetLookup() {
        EngineActionLibrary library = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "extra0")
                .firstPerson(ActionId.of("action.wave"), "fp_wave")
                .build();

        ModelBindingCompiler.CompiledModelActions injected = ModelBindingCompiler.compileWithLibrarySource(
                "library_model",
                ActionFormatKind.YSM,
                List.of(),
                List.of(),
                Map.of(),
                Map.of(),
                format -> library);
        assertSame(library, injected.engineLibrary());
        ResolvedClipName resolved = injected.resolver().resolve(
                ActionId.of("action.wave"), injected.format(), injected.bindingTable(), ActionPerspective.THIRD_PERSON);
        assertEquals("extra0", resolved.clipName());
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, resolved.source());

        ModelBindingCompiler.CompiledModelActions none = ModelBindingCompiler.compile(
                "no_library", ActionFormatKind.YSM, List.of(), List.of());
        assertEquals(ActionResolutionSource.UNAVAILABLE, none.resolver().resolve(
                ActionId.of("action.wave"), none.format(), none.bindingTable(), ActionPerspective.THIRD_PERSON).source());

        // A provider that returns null degrades to the empty library instead of throwing.
        assertSame(EngineActionLibrary.empty(), ModelBindingCompiler.defaultEngineLibraryFor(
                ActionFormatKind.YSM, format -> null));
        assertSame(EngineActionLibrary.empty(), ModelBindingCompiler.defaultEngineLibraryFor(
                ActionFormatKind.YSM, null));
        assertSame(library, ModelBindingCompiler.defaultEngineLibraryFor(ActionFormatKind.FIGURA, format -> library));
        assertTrue(ModelBindingCompiler.EngineLibrarySource.none().libraryFor(ActionFormatKind.BBMODEL)
                .clips(ActionPerspective.THIRD_PERSON).isEmpty());
    }

    @Test
    void compileRequestRoutesTheOverrideAheadOfTheSource() {
        EngineActionLibrary override = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "override_wave")
                .build();
        ModelBindingCompiler.CompileRequest request = new ModelBindingCompiler.CompileRequest(
                "request_model",
                ActionFormatKind.YSM,
                List.of(),
                List.of(),
                null,
                null,
                override,
                format -> EngineActionLibrary.empty());

        assertSame(override, ModelBindingCompiler.compile(request).engineLibrary());
        assertEquals(override.clips(ActionPerspective.THIRD_PERSON), Map.of(ActionId.of("action.wave"), "override_wave"));
    }

    @Test
    void strictModeRejectsAnEmptyEngineLibraryNamingModelAndFormat() {
        ModelBindingCompiler.resetEmptyEngineLibraryWarnings();

        IllegalArgumentException fromSource = assertThrows(IllegalArgumentException.class,
                () -> ModelBindingCompiler.compileStrict(
                        "strict_spear_model", ActionFormatKind.YSM, List.of("idle"), List.of(),
                        Map.of(), Map.of(), ModelBindingCompiler.EngineLibrarySource.none()));
        assertTrue(fromSource.getMessage().contains("strict_spear_model"));
        assertTrue(fromSource.getMessage().contains("YSM"));
        assertTrue(fromSource.getMessage().contains("preset"));
        assertTrue(fromSource.getMessage().contains("empty"));

        // Same guarantee through the request factory and the request wither.
        assertThrows(IllegalArgumentException.class,
                () -> ModelBindingCompiler.compile(ModelBindingCompiler.CompileRequest.ofRequired(
                        "strict_request_model", ActionFormatKind.BBMODEL, List.of(), List.of(),
                        Map.of(), Map.of(), ModelBindingCompiler.EngineLibrarySource.none())));
        ModelBindingCompiler.CompileRequest lenient = ModelBindingCompiler.CompileRequest.of(
                "strict_request_model", ActionFormatKind.BBMODEL, List.of(), List.of(),
                Map.of(), Map.of(), ModelBindingCompiler.EngineLibrarySource.none());
        assertFalse(lenient.requireEngineLibrary());
        assertTrue(lenient.withRequiredEngineLibrary(true).requireEngineLibrary());
        assertThrows(IllegalArgumentException.class, () -> ModelBindingCompiler.compile(
                lenient.withRequiredEngineLibrary(true)));
    }

    @Test
    void nonStrictModeWarnsOncePerFormatForAnEmptyEngineLibrary() {
        RecordingLogger recorder = new RecordingLogger("model-binding-compiler-test");
        ModelBindingCompiler.setLoggerForTesting(recorder);
        ModelBindingCompiler.resetEmptyEngineLibraryWarnings();

        ModelBindingCompiler.compile("warn_model", ActionFormatKind.YSM, List.of("idle"), List.of());
        ModelBindingCompiler.compile("warn_model", ActionFormatKind.YSM, List.of("idle"), List.of());

        assertEquals(1, recorder.warningCount());
        assertTrue(recorder.warnings().get(0).contains("YSM"));
        assertTrue(recorder.warnings().get(0).contains("warn_model"));
        assertTrue(recorder.warnings().get(0).contains("tier 2"));

        // Each family owns its own once-only warning.
        ModelBindingCompiler.compile("warn_figura", ActionFormatKind.FIGURA, List.of(), List.of());
        assertEquals(2, recorder.warningCount());
        assertTrue(recorder.warnings().get(1).contains("FIGURA"));
    }

    @Test
    void strictModeAcceptsANonEmptyLibrary() {
        EngineActionLibrary library = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.wave"), "extra0")
                .build();

        ModelBindingCompiler.CompiledModelActions viaOverride = ModelBindingCompiler.compileStrict(
                "strict_ok", ActionFormatKind.YSM, List.of(), List.of(), Map.of(), Map.of(), library);
        assertSame(library, viaOverride.engineLibrary());
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, viaOverride.resolver()
                .resolve(ActionId.of("action.wave"), viaOverride.format(), viaOverride.bindingTable(),
                        ActionPerspective.THIRD_PERSON).source());

        ModelBindingCompiler.CompiledModelActions viaSource = ModelBindingCompiler.compileStrict(
                "strict_ok", ActionFormatKind.YSM, List.of(), List.of(), Map.of(), Map.of(),
                ModelBindingCompiler.EngineLibrarySource.required(format -> library));
        assertSame(library, viaSource.engineLibrary());
    }

    @Test
    void requiredSourceFailsLoudlyWhenTheDelegateSuppliesNothing() {
        ModelBindingCompiler.EngineLibrarySource required = ModelBindingCompiler.EngineLibrarySource.required(format -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ModelBindingCompiler.compileWithLibrarySource(
                        "required_model", ActionFormatKind.YSM, List.of(), List.of(), Map.of(), Map.of(), required));
        assertTrue(error.getMessage().contains("YSM"));
        assertTrue(error.getMessage().contains("required"));
        assertThrows(NullPointerException.class, () -> ModelBindingCompiler.EngineLibrarySource.required(null));
    }

    @AfterEach
    void restoreDiagnosticHooks() {
        ModelBindingCompiler.setLoggerForTesting(null);
        ModelBindingCompiler.resetEmptyEngineLibraryWarnings();
    }

    /** Counts WARNING lines so the once-per-format rule is observable. */
    private static final class RecordingLogger implements System.Logger {

        private final String name;
        private final List<String> warnings = new ArrayList<>();

        RecordingLogger(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return this.name;
        }

        @Override
        public boolean isLoggable(Level level) {
            return true;
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String msg, Throwable thrown) {
            record(level, msg);
        }

        @Override
        public void log(Level level, ResourceBundle bundle, String format, Object... params) {
            record(level, format);
        }

        private void record(Level level, String message) {
            if (level == Level.WARNING) {
                this.warnings.add(String.valueOf(message));
            }
        }

        int warningCount() {
            return this.warnings.size();
        }

        List<String> warnings() {
            return this.warnings;
        }
    }

    private static String clip(ActionBindingTable table, String actionKey) {
        return table.explicit(ActionId.of(actionKey), ActionPerspective.THIRD_PERSON).orElse("<unbound>");
    }
}
