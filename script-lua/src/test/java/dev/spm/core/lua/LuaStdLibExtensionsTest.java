package dev.spm.core.lua;

import dev.spm.core.api.CancellationToken;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LuaStdLibExtensionsTest {

    private static LuaVm newVm(List<String> logs) {
        return new LuaVm(LuaBudget.avatarDefault(new CancellationToken()), null, logs::add);
    }

    @Test
    void mathMapShortAngleLerpAngleWorkAcrossBoundaries() {
        LuaVm vm = newVm(new ArrayList<>());
        LuaValue[] res = vm.execute("math_ext", """
                return math.map(5, 0, 10, 100, 200),
                       math.map(5, 3, 3, 42, 99),
                       math.shortAngle(350, 10),
                       math.shortAngle(10, 350),
                       math.lerpAngle(350, 10, 0.5)
                """);
        assertEquals(150.0, res[0].asDouble(), 1e-9);
        assertEquals(42.0, res[1].asDouble(), 1e-9);
        assertEquals(20.0, res[2].asDouble(), 1e-9);
        assertEquals(-20.0, res[3].asDouble(), 1e-9);
        assertEquals(360.0, res[4].asDouble(), 1e-9);
    }

    @Test
    void loadstringAndLogWorkUnderBudget() {
        List<String> logs = new ArrayList<>();
        LuaVm vm = newVm(logs);
        LuaValue[] res = vm.execute("load_log", """
                local fn = assert(loadstring("return 21 * 2", "inline"))
                local v = fn()
                log("answer", v)
                return v
                """);
        assertEquals(42.0, res[0].asDouble(), 1e-9);
        assertEquals(List.of("answer\t42"), logs);
    }

    @Test
    void boundedJsonRoundTripAndCycleRejection() {
        LuaVm vm = newVm(new ArrayList<>());
        LuaValue[] res = vm.execute("json_ok", """
                local src = { name = "sparkle", items = { 1, 2, 3 }, active = true }
                local text = toJson(src)
                local parsed = parseJson(text)
                local ser = json:serialize({ a = 1 })
                local de = json:deserialize(ser)
                return parsed.name, parsed.items[2], parsed.active, de.a, json:isSerializable(src), json:isSerializable(function() end)
                """);
        assertEquals("sparkle", res[0].asString());
        assertEquals(2.0, res[1].asDouble(), 1e-9);
        assertTrue(res[2].isTruthy());
        assertEquals(1.0, res[3].asDouble(), 1e-9);
        assertTrue(res[4].isTruthy());
        assertFalse(res[5].isTruthy());

        // Circular reference must fail cleanly rather than StackOverflowError
        assertThrows(LuaException.class, () -> vm.execute("json_cycle", """
                local a = {}
                a.self = a
                return toJson(a)
                """));
    }
}
