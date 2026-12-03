package dev.spm.core.api.action.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Decision-table parity of {@link LocomotionStateResolver}. */
class LocomotionStateResolverTest {

    private static LocomotionSnapshot.Builder grounded() {
        return LocomotionSnapshot.builder().onGround(true);
    }

    @Test
    void ridingSuppressesEveryOtherState() {
        assertEquals(LocomotionState.RIDE, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().riding(true).deadOrDying(true).riptide(true).build()));
    }

    @Test
    void bodyPosesWinInDeclarationOrder() {
        assertEquals(LocomotionState.DEATH, LocomotionStateResolver.resolveState(
                grounded().deadOrDying(true).riptide(true).build()));
        assertEquals(LocomotionState.RIPTIDE, LocomotionStateResolver.resolveState(
                grounded().riptide(true).sleeping(true).build()));
        assertEquals(LocomotionState.SLEEP, LocomotionStateResolver.resolveState(
                grounded().sleeping(true).swimming(true).build()));
        assertEquals(LocomotionState.SWIM, LocomotionStateResolver.resolveState(
                grounded().swimming(true).swimmingPose(true).moving(true).build()));
    }

    @Test
    void swimmingPoseMapsToClimbOrClimbing() {
        assertEquals(LocomotionState.CLIMB, LocomotionStateResolver.resolveState(
                grounded().swimmingPose(true).moving(true).build()));
        assertEquals(LocomotionState.CLIMBING, LocomotionStateResolver.resolveState(
                grounded().swimmingPose(true).build()));
    }

    @Test
    void climbableBlocksSplitOnVerticalSpeed() {
        assertEquals(LocomotionState.LADDER_UP, LocomotionStateResolver.resolveState(
                grounded().onClimbable(true).verticalSpeed(0.2f).build()));
        assertEquals(LocomotionState.LADDER_DOWN, LocomotionStateResolver.resolveState(
                grounded().onClimbable(true).verticalSpeed(-0.2f).build()));
        assertEquals(LocomotionState.LADDER_STILLNESS, LocomotionStateResolver.resolveState(
                grounded().onClimbable(true).verticalSpeed(0.005f).build()));
    }

    @Test
    void flightStatesPrecedeTheWaterAndAttackBranches() {
        assertEquals(LocomotionState.ELYTRA_FLY, LocomotionStateResolver.resolveState(
                grounded().elytraFlying(true).flying(true).build()));
        assertEquals(LocomotionState.FLY, LocomotionStateResolver.resolveState(
                grounded().flying(true).attacked(true).build()));
        assertEquals(LocomotionState.SWIM_STAND, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().inWater(true).attacked(true).build()));
        assertEquals(LocomotionState.ATTACKED, LocomotionStateResolver.resolveState(
                grounded().attacked(true).moving(true).build()));
    }

    @Test
    void airborneFramesOnlyClaimJumpForRealTakeoffsFallsOrIdleActors() {
        assertEquals(LocomotionState.JUMP, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).verticalSpeed(0.3f).build()));
        assertEquals(LocomotionState.JUMP, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).verticalSpeed(-0.9f).build()));
        assertEquals(LocomotionState.JUMP, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).airborneJumpLatched(true).build()));
        assertEquals(LocomotionState.JUMP, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().build()));

        // A leaked onGround=false frame while moving keeps the ground gait instead of JUMP.
        assertEquals(LocomotionState.WALK, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).verticalSpeed(0.05f).build()));
        assertEquals(LocomotionState.SNEAK, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).crouching(true).build()));
        assertEquals(LocomotionState.RUN, LocomotionStateResolver.resolveState(
                LocomotionSnapshot.builder().moving(true).sprinting(true).groundSpeed(3.5f).build()));
    }

    @Test
    void groundedGaitBranchesCoverCrouchSprintAndCoast() {
        assertEquals(LocomotionState.SNEAK, LocomotionStateResolver.resolveState(
                grounded().crouching(true).moving(true).build()));
        assertEquals(LocomotionState.SNEAKING, LocomotionStateResolver.resolveState(
                grounded().crouching(true).build()));
        assertEquals(LocomotionState.RUN, LocomotionStateResolver.resolveState(
                grounded().moving(true).sprinting(true).groundSpeed(4.0f).build()));
        // Sprint flag lingering at walking pace falls back to WALK instead of running in place.
        assertEquals(LocomotionState.WALK, LocomotionStateResolver.resolveState(
                grounded().moving(true).sprinting(true).groundSpeed(1.0f).build()));
        // An unknown speed (<= 0) trusts the sprint flag.
        assertEquals(LocomotionState.RUN, LocomotionStateResolver.resolveState(
                grounded().moving(true).sprinting(true).build()));
        assertEquals(LocomotionState.RUN, LocomotionStateResolver.resolveState(
                grounded().moving(true).movementInput(false).coastingFromRun(true).build()));
        assertEquals(LocomotionState.WALK, LocomotionStateResolver.resolveState(
                grounded().moving(true).build()));
        assertEquals(LocomotionState.IDLE, LocomotionStateResolver.resolveState(grounded().build()));
    }

    @Test
    void actionIdBridgeMirrorsTheStateTable() {
        assertEquals("action.run", LocomotionStateResolver.resolveActionId(
                grounded().moving(true).sprinting(true).groundSpeed(4.0f).build()).key());
        assertEquals("action.idle", LocomotionStateResolver.resolveActionId(grounded().build()).key());
        assertNull(LocomotionStateResolver.toActionId(LocomotionState.NONE));
        assertNull(LocomotionStateResolver.toActionId(null));
        assertEquals("action.ride", LocomotionStateResolver.toActionId(LocomotionState.RIDE).key());
    }
}
