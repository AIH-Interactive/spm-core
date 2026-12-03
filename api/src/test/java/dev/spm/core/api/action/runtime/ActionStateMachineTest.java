package dev.spm.core.api.action.runtime;

import dev.spm.core.api.action.ActionChannel;
import dev.spm.core.api.action.ActionId;
import dev.spm.core.api.action.ActionPerspective;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end behaviour of {@link ActionStateMachine} against the shipped catalog. */
class ActionStateMachineTest {

    private static ModelBindingCompiler.CompiledModelActions compileSwordModel() {
        return ModelBindingCompiler.compile(
                "sword_model",
                null,
                List.of("idle", "walk", "run", "hold_mainhand:sword", "swing_hand", "use_mainhand:eat"),
                List.of("parallel_0"),
                Map.of(),
                Map.of());
    }

    private static ActionStateMachine machine(ModelBindingCompiler.CompiledModelActions compiled) {
        return new ActionStateMachine(compiled.catalog(), compiled.bindingTable(), compiled.engineLibrary(), compiled.format());
    }

    private static ActionContext.Builder grounded() {
        return ActionContext.builder().locomotionSnapshot(LocomotionSnapshot.builder().onGround(true).build());
    }

    @Test
    void idleContextSelectsTheLocomotionChannelFirst() {
        ActionStateMachine machine = machine(compileSwordModel());

        ActionFrame frame = machine.evaluate(grounded().build());

        assertEquals(List.of(ActionId.of("action.idle")), frame.actionIds(ActionPerspective.THIRD_PERSON));
        assertEquals("idle", frame.clipNames(ActionPerspective.THIRD_PERSON).get(0));
        assertEquals(ActionChannel.LOCOMOTION,
                frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.LOCOMOTION).orElseThrow().channel());
        assertTrue(frame.firstPerson().isEmpty());
    }

    @Test
    void previewContextsSelectNothingButStillProduceAFrame() {
        ActionFrame frame = machine(compileSwordModel()).evaluate(grounded().preview(true).build());

        assertTrue(frame.thirdPerson().isEmpty());
        assertTrue(frame.firstPerson().isEmpty());
        assertEquals(ActionFrame.empty(), frame);
    }

    @Test
    void heldItemAddsAnItemHoldLayerAboveLocomotion() {
        ActionStateMachine machine = machine(compileSwordModel());
        ActionContext ctx = grounded()
                .mainHand(ActionContext.ItemState.ofType("sword"))
                .build();

        ActionFrame frame = machine.evaluate(ctx);

        assertEquals(List.of(ActionId.of("action.idle"), ActionId.of("action.item_hold:sword")),
                frame.actionIds(ActionPerspective.THIRD_PERSON));
        ActionSelection hold = frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.ITEM_HOLD).orElseThrow();
        assertEquals("hold_mainhand:sword", hold.clipName());
        assertEquals(ActionContext.Hand.MAIN, hold.hand());
        assertEquals("LOOP", hold.codedLoopModeName());
    }

    @Test
    void swingingSuppressesTheHoldLayerOnTheSameHand() {
        ActionStateMachine machine = machine(compileSwordModel());
        ActionContext ctx = grounded()
                .mainHand(ActionContext.ItemState.ofType("sword"))
                .swinging(true)
                .swingingHand(ActionContext.Hand.MAIN)
                .build();

        ActionFrame frame = machine.evaluate(ctx);

        assertTrue(frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.ITEM_SWING).isPresent());
        assertTrue(frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.ITEM_HOLD).isEmpty());
    }

    @Test
    void sleepingDropsEveryItemLayer() {
        ActionStateMachine machine = machine(compileSwordModel());
        ActionContext ctx = grounded()
                .mainHand(ActionContext.ItemState.ofType("sword"))
                .swinging(true)
                .sleeping(true)
                .build();

        ActionFrame frame = machine.evaluate(ctx);

        assertTrue(frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.ITEM_HOLD).isEmpty());
        assertTrue(frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.ITEM_SWING).isEmpty());
    }

    @Test
    void taczOwnershipSuppressesTheFirstPersonLayer() {
        ActionStateMachine machine = machine(compileSwordModel());
        ActionContext ctx = grounded()
                .mainHand(ActionContext.ItemState.ofType("sword"))
                .taczOwnsFirstPerson(true)
                .build();

        assertTrue(machine.evaluate(ctx).firstPerson().isEmpty());
        assertFalse(machine.evaluate(grounded()
                .mainHand(ActionContext.ItemState.ofType("sword"))
                .build()).firstPerson().isEmpty());
    }

    @Test
    void neverInterruptActionsLockTheirChannelUntilFinished() {
        ActionStateMachine machine = machine(compileSwordModel());
        ActionContext dead = grounded()
                .locomotionSnapshot(LocomotionSnapshot.builder().onGround(true).deadOrDying(true).build())
                .build();

        ActionFrame frame = new ActionFrame(machine.evaluatePerspective(dead, ActionPerspective.THIRD_PERSON), List.of());

        ActionSelection death = frame.firstForChannel(ActionPerspective.THIRD_PERSON, ActionChannel.BODY_POSE).orElseThrow();
        assertEquals(ActionId.of("action.death"), death.actionId());
        assertTrue(death.lockedUntilFinished());
        assertTrue(machine.isChannelLocked(ActionPerspective.THIRD_PERSON, ActionChannel.BODY_POSE));

        machine.markChannelFinished(ActionPerspective.THIRD_PERSON, ActionChannel.BODY_POSE);
        assertFalse(machine.isChannelLocked(ActionPerspective.THIRD_PERSON, ActionChannel.BODY_POSE));

        machine.reset();
        assertFalse(machine.isChannelLocked(ActionPerspective.THIRD_PERSON, ActionChannel.LOCOMOTION));
    }

    @Test
    void customTriggersMustTargetRegisteredCatalogActions() {
        ActionStateMachine machine = machine(compileSwordModel());

        assertThrows(IllegalArgumentException.class,
                () -> machine.registerTrigger(ActionTrigger.always(), ActionId.of("action.not_registered")));
        assertThrows(NullPointerException.class,
                () -> machine.registerTrigger(null, ActionId.of("action.wave")));

        machine.registerTrigger(ActionTrigger.always(), ActionId.of("action.wave"));
        ActionFrame frame = machine.evaluate(grounded().build());
        assertTrue(frame.actionIds(ActionPerspective.THIRD_PERSON).contains(ActionId.of("action.wave")));
    }

    @Test
    void staticRouteHelpersMapTheContextOntoCatalogIds() {
        ActionContext riding = grounded()
                .locomotionSnapshot(LocomotionSnapshot.builder().onGround(true).riding(true).build())
                .ridingKind(VehicleKind.BOAT)
                .build();

        assertEquals(ActionId.of("action.boat"), ActionStateMachine.resolveLocomotionOrBodyPoseId(riding));
        assertEquals(ActionId.of("action.ride"), ActionStateMachine.resolveRidingActionId(null));
        assertEquals(ActionId.of("action.sit"), ActionStateMachine.resolveRidingActionId(VehicleKind.SEATED));

        ActionContext idle = grounded().build();
        assertEquals(ActionId.of("action.idle"), ActionStateMachine.resolveLocomotionOrBodyPoseId(idle));
        assertNull(ActionStateMachine.resolveLocomotionOrBodyPoseId(ActionContext.builder().preview(true).build()));

        assertEquals(ActionId.of("action.item_hold:lance"),
                ActionStateMachine.resolveItemHoldActionId(
                        ActionContext.ItemState.ofWeapon(WeaponKind.LANCE, "lance", "", "none"), idle,
                        ActionContext.Hand.MAIN));
        assertEquals(ActionId.of("action.item_hold:trident"),
                ActionStateMachine.resolveItemHoldActionId(
                        ActionContext.ItemState.ofWeapon(WeaponKind.TRIDENT, "trident", "", "none"), idle,
                        ActionContext.Hand.MAIN));
        assertEquals(ActionId.of("action.item_use:fishing"),
                ActionStateMachine.resolveItemUseActionId(
                        ActionContext.ItemState.fishingRod(true), idle, ActionContext.Hand.MAIN));
        assertEquals(ActionId.of("action.item_swing:empty"),
                ActionStateMachine.resolveItemSwingActionId(null, idle, ActionContext.Hand.MAIN));
        assertNull(ActionStateMachine.resolveItemHoldActionId(null, idle, ActionContext.Hand.MAIN));
        assertNotNull(compileSwordModel().thirdPersonReport());
    }
}
