package dev.spm.core.api.action;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActionBindingAndResolverTest {

    @Test
    void bindingTableFollowsExplicitThenConventionThenRegexPrecedence() {
        ActionId wave = ActionId.of("action.wave");
        ActionId holdSword = ActionId.of("action.item_hold:sword");
        ActionId holdAxe = ActionId.of("action.item_hold:axe");

        ActionBindingTable table = ActionBindingTable.builder()
                .thirdPersonClips(List.of("explicit_wave", "hold_mainhand:sword", "hold_mainhand:axe#combat"))
                .firstPersonClips(List.of("fp_hold_sword"))
                .explicitThirdPerson(wave, "explicit_wave")
                .explicitFirstPerson(holdSword, "fp_hold_sword")
                .convention(ActionPerspective.THIRD_PERSON, wave, List.of("wave"))
                .convention(ActionPerspective.THIRD_PERSON, holdSword, List.of("hold_mainhand:sword"))
                .convention(ActionPerspective.THIRD_PERSON, holdAxe, List.of("hold_mainhand:axe"))
                .regexRule(new ActionBindingTable.RegexRule(
                        holdAxe, ActionPerspective.THIRD_PERSON, Pattern.compile("^hold_mainhand:axe#.*$"), "axe-tag"))
                .build();

        assertTrue(table.declared(wave));
        assertTrue(table.declared(wave, ActionPerspective.THIRD_PERSON));
        assertFalse(table.declared(wave, ActionPerspective.FIRST_PERSON));

        ActionBindingTable.BindingMatch waveMatch = table.match(wave, ActionPerspective.THIRD_PERSON).orElseThrow();
        assertEquals("explicit_wave", waveMatch.clipName());
        assertEquals(ActionBindingTable.MatchKind.EXPLICIT, waveMatch.kind());

        ActionBindingTable.BindingMatch sword3p = table.match(holdSword, ActionPerspective.THIRD_PERSON).orElseThrow();
        assertEquals("hold_mainhand:sword", sword3p.clipName());
        assertEquals(ActionBindingTable.MatchKind.CONVENTION, sword3p.kind());

        // First-person namespace never leaks third-person clips
        ActionBindingTable.BindingMatch sword1p = table.match(holdSword, ActionPerspective.FIRST_PERSON).orElseThrow();
        assertEquals("fp_hold_sword", sword1p.clipName());
        assertTrue(table.match(holdAxe, ActionPerspective.FIRST_PERSON).isEmpty());

        ActionBindingTable.BindingMatch axeMatch = table.match(holdAxe, ActionPerspective.THIRD_PERSON).orElseThrow();
        assertEquals("hold_mainhand:axe#combat", axeMatch.clipName());
        assertEquals(ActionBindingTable.MatchKind.REGEX, axeMatch.kind());
    }

    @Test
    void resolverEnforcesThreeTierFallbackAndFirstPersonIsolation() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ActionId lanceCharge = ActionId.of("action.lance_charge");
        ActionId lanceRideCharge = ActionId.of("action.lance_ride_charge");
        ActionId ladderUp = ActionId.of("action.ladder_up");
        ActionId clap = ActionId.of("action.clap");
        ActionId fpArmSway = ActionId.of("action.first_person:arm_sway");

        ActionBindingTable bindings = YsmBinder.INSTANCE.bind(
                catalog,
                ModelClipInventory.of(
                        List.of("lance_charge", "climb"),
                        List.of("fp_lance_charge")),
                Map.of(),
                Map.of(lanceCharge, "fp_lance_charge"));

        EngineActionLibrary library = EngineActionLibrary.builder()
                .thirdPerson(ActionId.of("action.item_use:lance"), "lib.use_lance")
                .thirdPerson(ActionId.of("action.walk"), "lib.walk")
                .firstPerson(fpArmSway, "lib.fp_arm_sway")
                .build();

        ActionResolver resolver = new ActionResolver(catalog, library);

        // Tier 1 via fallbackChain: action.lance_ride_charge -> action.lance_charge (on MODEL)
        ResolvedClipName r1 = resolver.resolveThirdPerson(lanceRideCharge, ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.MODEL, r1.source());
        assertEquals("lance_charge", r1.clipName());
        assertEquals(List.of("model:action.lance_ride_charge", "model:action.lance_charge"), r1.fallbackPath());

        // Tier 1 via fallbackChain: action.ladder_up -> action.climbing -> action.climb (on MODEL)
        ResolvedClipName r2 = resolver.resolveThirdPerson(ladderUp, ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.MODEL, r2.source());
        assertEquals("climb", r2.clipName());

        // Tier 2: action.walk resolved from ENGINE_LIBRARY
        ResolvedClipName r3 = resolver.resolveThirdPerson(ActionId.of("action.walk"), ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, r3.source());
        assertEquals("lib.walk", r3.clipName());

        // Tier 3: action.run has no model or library clip -> VANILLA_HUMANOID
        ResolvedClipName r4 = resolver.resolveThirdPerson(ActionId.of("action.run"), ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.VANILLA_HUMANOID, r4.source());
        assertNull(r4.clipName());
        assertTrue(r4.isAvailable());
        assertFalse(r4.hasClip());

        // Emote with vanilla=false -> UNAVAILABLE
        ResolvedClipName r5 = resolver.resolveThirdPerson(clap, ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.UNAVAILABLE, r5.source());
        assertFalse(r5.isAvailable());

        // First-person vs third-person separation
        ResolvedClipName fpOnlyIn3p = resolver.resolveThirdPerson(fpArmSway, ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.UNAVAILABLE, fpOnlyIn3p.source());
        ResolvedClipName fpOnlyIn1p = resolver.resolveFirstPerson(fpArmSway, ActionFormatKind.YSM, bindings);
        assertEquals(ActionResolutionSource.ENGINE_LIBRARY, fpOnlyIn1p.source());
        assertEquals("lib.fp_arm_sway", fpOnlyIn1p.clipName());

        ResolvedClipName charge1p = resolver.resolveFirstPerson(lanceCharge, ActionFormatKind.YSM, bindings);
        assertEquals("fp_lance_charge", charge1p.clipName());
        assertNotEquals(charge1p.clipName(), resolver.resolveThirdPerson(lanceCharge, ActionFormatKind.YSM, bindings).clipName());
    }

    @Test
    void availabilityReportExplainsMissingExplicitClipAndFormatsSummary() {
        ActionCatalog catalog = ActionCatalog.defaultCatalog();
        ActionBindingTable bindings = YsmBinder.INSTANCE.bind(
                catalog,
                ModelClipInventory.ofThirdPerson(List.of("idle")),
                Map.of(ActionId.of("action.wave"), "missing_clip"),
                Map.of());
        ActionResolver resolver = new ActionResolver(catalog, EngineActionLibrary.empty());

        ActionAvailabilityReport report = resolver.inspect("broken_model", ActionFormatKind.YSM, bindings, ActionPerspective.THIRD_PERSON);
        ActionAvailabilityReport.Entry waveEntry = report.entry(ActionId.of("action.wave")).orElseThrow();
        assertEquals(ActionResolutionSource.UNAVAILABLE, waveEntry.source());
        assertTrue(waveEntry.reason().contains("missing_clip"), "reason should diagnose missing explicit clip: " + waveEntry.reason());
        assertTrue(report.formatSummary().contains("broken_model"));
    }
}
