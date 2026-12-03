package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionFormatKind;
import dev.spm.core.api.action.ActionId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Value-record behaviour of {@link ActionContext} and its nested {@code ItemState}. */
class ActionContextTest {

    @Test
    void builderDefaultsDescribeAGroundedIdleYsmActor() {
        ActionContext ctx = ActionContext.builder().build();

        assertEquals(LocomotionState.IDLE, ctx.locomotionState());
        assertEquals(LocomotionSnapshot.builder().onGround(true).build(), ctx.locomotionSnapshot());
        assertFalse(ctx.preview());
        assertFalse(ctx.parcooling());
        assertFalse(ctx.sleeping());
        assertEquals(ActionContext.ItemState.EMPTY, ctx.mainHand());
        assertEquals(ActionContext.ItemState.EMPTY, ctx.offHand());
        assertEquals(ActionContext.Hand.MAIN, ctx.usedHand());
        assertEquals(ActionContext.Hand.MAIN, ctx.swingingHand());
        assertEquals(0, ctx.ticksUsingItem());
        assertEquals(Set.of(), ctx.equippedArmor());
        assertEquals(Set.of(), ctx.activeCompatActions());
        assertEquals(ActionFormatKind.YSM, ctx.formatKind());
        assertNull(ctx.ridingKind());
        assertNull(ctx.requestedEmote());
        assertNull(ctx.rawCustomAnimation());
    }

    @Test
    void previewAndParcoolFramesResolveToTheEmptyLocomotionState() {
        assertEquals(LocomotionState.NONE, ActionContext.builder().preview(true).build().locomotionState());
        assertEquals(LocomotionState.NONE, ActionContext.builder().parcooling(true).build().locomotionState());
    }

    @Test
    void sleepingLatchesFromTheSnapshotAndTicksAreClamped() {
        ActionContext ctx = ActionContext.builder()
                .locomotionSnapshot(LocomotionSnapshot.builder().onGround(true).sleeping(true).build())
                .ticksUsingItem(-7)
                .build();

        assertTrue(ctx.sleeping());
        assertEquals(LocomotionState.SLEEP, ctx.locomotionState());
        assertEquals(0, ctx.ticksUsingItem());
    }

    @Test
    void nullArgumentsAreNormalizedInsteadOfRejected() {
        ActionContext ctx = ActionContext.builder()
                .locomotionSnapshot(LocomotionSnapshot.builder().onGround(true).build())
                .mainHand(null)
                .offHand(null)
                .usedHand(null)
                .swingingHand(null)
                .formatKind(null)
                .ridingKind(null)
                .requestedEmote(null)
                .equippedArmor((Set<ActionContext.ArmorSlot>) null)
                .build();

        assertEquals(ActionContext.ItemState.EMPTY, ctx.mainHand());
        assertEquals(ActionContext.ItemState.EMPTY, ctx.offHand());
        assertEquals(ActionContext.Hand.MAIN, ctx.usedHand());
        assertEquals(ActionContext.Hand.MAIN, ctx.swingingHand());
        assertEquals(ActionFormatKind.YSM, ctx.formatKind());
        assertEquals(Set.of(), ctx.equippedArmor());
        assertThrows(NullPointerException.class, () -> ActionContext.builder().locomotionSnapshot(null));
    }

    @Test
    void equippedArmorAndCompatActionsAreImmutableSnapshots() {
        ActionId compat = ActionId.of("action.compat.parcool");
        ActionContext ctx = ActionContext.builder()
                .equippedArmor(ActionContext.ArmorSlot.HEAD)
                .equippedArmor(ActionContext.ArmorSlot.CHEST)
                .activeCompatAction(compat)
                .build();

        assertEquals(Set.of(ActionContext.ArmorSlot.HEAD, ActionContext.ArmorSlot.CHEST), ctx.equippedArmor());
        assertEquals(List.of(compat), List.copyOf(ctx.activeCompatActions()));
        assertThrows(UnsupportedOperationException.class, () -> ctx.equippedArmor().add(ActionContext.ArmorSlot.LEGS));
        assertThrows(UnsupportedOperationException.class, () -> ctx.activeCompatActions().add(compat));
    }

    @Test
    void handLookupFallsBackToTheMainHandForNullOrMain() {
        ActionContext.ItemState sword = ActionContext.ItemState.ofType("minecraft:iron_sword");
        ActionContext ctx = ActionContext.builder().mainHand(sword).build();

        assertEquals(sword, ctx.itemInHand(ActionContext.Hand.MAIN));
        assertEquals(ActionContext.ItemState.EMPTY, ctx.itemInHand(ActionContext.Hand.OFF));
        // A null hand is treated as the main hand, matching the historical implementation.
        assertEquals(sword, ctx.itemInHand(null));
    }

    @Test
    void evaluatorsWithoutAHostEvaluatorNeverFire() {
        ActionContext ctx = ActionContext.builder().build();

        assertFalse(ctx.evaluateMolang("query.anim_time > 0"));
        assertFalse(ctx.evaluateMolang(null));
        assertFalse(ctx.evaluateMolang(""));
        assertFalse(ctx.evaluateScriptSignal("wave"));
        assertFalse(ctx.evaluateScriptSignal(null));
    }

    @Test
    void evaluatorsDelegateToTheSuppliedPredicates() {
        ActionContext ctx = ActionContext.builder()
                .molangEvaluator(expression -> expression.startsWith("v."))
                .scriptEvaluator("play_wave"::equals)
                .build();

        assertTrue(ctx.evaluateMolang("v.anim_jump"));
        assertFalse(ctx.evaluateMolang("query.anim_time"));
        assertTrue(ctx.evaluateScriptSignal("play_wave"));
        assertFalse(ctx.evaluateScriptSignal("other_signal"));
    }

    @Test
    void itemStateNormalizesNullsAndProvidesShorthands() {
        ActionContext.ItemState normalized = new ActionContext.ItemState(false, null, null, null, null, false, false);
        assertEquals("", normalized.itemType());
        assertEquals("", normalized.importedItemType());
        assertEquals(WeaponKind.NONE, normalized.weaponKind());
        assertEquals("none", normalized.useAnimationName());

        assertEquals(ActionContext.ItemState.EMPTY, ActionContext.ItemState.ofType(""));
        assertEquals(ActionContext.ItemState.EMPTY, ActionContext.ItemState.ofType(null));
        assertEquals(ActionContext.ItemState.ofType("apple"), ActionContext.ItemState.ofType("apple"));

        assertTrue(ActionContext.ItemState.ofChargedCrossbow().chargedCrossbow());
        assertEquals("crossbow", ActionContext.ItemState.ofChargedCrossbow().useAnimationName());
        assertTrue(ActionContext.ItemState.fishingRod(true).fishing());
        assertFalse(ActionContext.ItemState.fishingRod(true).empty());

        ActionContext.ItemState lance = ActionContext.ItemState.ofWeapon(WeaponKind.LANCE, "lance", "", "lance");
        assertEquals(WeaponKind.LANCE, lance.weaponKind());
        assertFalse(lance.empty());
    }
}
