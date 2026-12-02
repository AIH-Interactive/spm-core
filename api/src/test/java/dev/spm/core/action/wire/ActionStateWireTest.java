package dev.spm.core.action.wire;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ActionStateWireTest {

    @Test
    void roundTripsCoreWirePlayerFrameAndTaggedFrame() {
        byte flags = (byte) (ActionStateWire.FLAG_ACTIVE | ActionStateWire.FLAG_LOOPING);
        ActionStateWire.CoreState core = ActionStateWire.CoreState.of(42, flags, 123456);
        byte[] coreBytes = ActionStateWire.encodeCore(core);
        assertEquals(ActionStateWire.CORE_WIRE_BYTES, coreBytes.length);
        assertEquals(core, ActionStateWire.decodeCore(coreBytes));

        // Offset round-trip
        byte[] padded = new byte[16];
        ActionStateWire.encodeCore(core, padded, 5);
        assertEquals(core, ActionStateWire.decodeCore(padded, 5));

        // ByteBuffer round-trip preserves original buffer order
        ByteBuffer buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        ActionStateWire.encodeCore(core, buf);
        assertEquals(ByteOrder.LITTLE_ENDIAN, buf.order());
        buf.flip();
        assertEquals(core, ActionStateWire.decodeCore(buf));
        assertEquals(ByteOrder.LITTLE_ENDIAN, buf.order());

        // 11-byte player frame
        ActionStateWire.PlayerFrame frame = ActionStateWire.PlayerFrame.of(9001, 138, ActionStateWire.FLAG_FIRST_PERSON, -7);
        byte[] playerBytes = ActionStateWire.encodePlayerFrame(frame);
        assertEquals(ActionStateWire.PLAYER_FRAME_BYTES, playerBytes.length);
        assertEquals(frame, ActionStateWire.decodePlayerFrame(playerBytes));
        assertEquals(frame.toCoreState().actionOrdinal(), coreStateOrdinal(frame));

        // 16-byte tagged frame
        byte[] taggedBytes = ActionStateWire.encodeTaggedFrame(frame);
        assertEquals(ActionStateWire.TAGGED_FRAME_BYTES, taggedBytes.length);
        assertEquals(frame, ActionStateWire.decodeTaggedFrame(taggedBytes));
    }

    private static short coreStateOrdinal(ActionStateWire.PlayerFrame frame) {
        return frame.toCoreState().actionOrdinal();
    }

    @Test
    void rejectsInvalidHeaderBoundsAndNegativeOrdinals() {
        assertThrows(IllegalArgumentException.class, () -> new ActionStateWire.CoreState((short) -1, (byte) 0, 0));
        assertThrows(IllegalArgumentException.class, () -> ActionStateWire.CoreState.of(Short.MAX_VALUE + 1, (byte) 0, 0));
        assertThrows(IllegalArgumentException.class, () -> ActionStateWire.decodeCore(new byte[6]));
        assertThrows(IllegalArgumentException.class, () -> ActionStateWire.decodePlayerFrame(new byte[10]));

        byte[] tagged = ActionStateWire.encodeTaggedFrame(ActionStateWire.PlayerFrame.of(1, 0, (byte) 0, 0));
        tagged[0] = 0;
        assertThrows(IllegalArgumentException.class, () -> ActionStateWire.decodeTaggedFrame(tagged));

        byte[] wrongVersion = ActionStateWire.encodeTaggedFrame(ActionStateWire.PlayerFrame.of(1, 0, (byte) 0, 0));
        wrongVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> ActionStateWire.decodeTaggedFrame(wrongVersion));
    }

    @Test
    void validateAppendOnlyEnforcesStrictPrefixAndValidKeys() {
        List<String> baseline = List.of("action.idle", "action.walk");
        ActionStateWire.validateAppendOnly(baseline, List.of("action.idle", "action.walk", "action.run"));
        assertThrows(IllegalStateException.class,
                () -> ActionStateWire.validateAppendOnly(baseline, List.of("action.idle", "action.idle")));
        assertThrows(IllegalStateException.class,
                () -> ActionStateWire.validateAppendOnly(baseline, List.of("action.idle", "INVALID")));
    }
}
