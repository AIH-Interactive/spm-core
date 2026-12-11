package dev.spm.core.scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact flat bytecode representation and stack VM for {@link MolangProgram}.
 *
 * <p>Eliminates recursive AST node traversal, megamorphic lambda dispatch, per-node {@code try/finally}
 * blocks, {@code HashMap} lookups for local {@code t.*} variables, and {@link MolangValue.NumberValue}
 * boxing across arithmetic, variable copies, and {@code fn.*} calls, while preserving exact
 * {@link ScriptBudget} step counts and depth/exception semantics.</p>
 */
final class MolangBytecode {
    static final int MODE_VOID = 0;
    static final int MODE_NUM = 1;
    static final int MODE_VAL = 2;

    // Budget & control
    static final byte OP_STEP_BULK = 1;
    static final byte OP_JMP = 2;
    static final byte OP_JZ_NUM = 3;
    static final byte OP_JNZ_NUM = 4;
    static final byte OP_JZ_VAL = 5;
    static final byte OP_JNZ_VAL = 6;
    static final byte OP_J_NOT_MISSING = 7;
    static final byte OP_RETURN_VAL = 8;
    static final byte OP_RETURN_NUM = 9;
    static final byte OP_RETURN_VOID = 10;
    static final byte OP_LOOP_INIT = 11;
    static final byte OP_LOOP_NEXT = 12;
    static final byte OP_LOOP_BREAK = 13;
    static final byte OP_LOOP_CONTINUE = 14;

    // Stack conversions & literals
    static final byte OP_PUSH_NUM = 15;
    static final byte OP_PUSH_VAL = 16;
    static final byte OP_PUSH_MISSING = 17;
    static final byte OP_PUSH_NUM_AS_VAL = 18;
    static final byte OP_NUM_TO_VAL = 19;
    static final byte OP_VAL_TO_NUM = 20;
    static final byte OP_POP_NUM = 21;
    static final byte OP_POP_VAL = 22;
    static final byte OP_DUP_NUM = 23;
    static final byte OP_DUP_VAL = 24;

    // Arithmetic & logic (unboxed double stack)
    static final byte OP_ADD = 25;
    static final byte OP_SUB = 26;
    static final byte OP_MUL = 27;
    static final byte OP_DIV = 28;
    static final byte OP_MOD = 29;
    static final byte OP_NEG = 30;
    static final byte OP_FINITE = 31;
    static final byte OP_LT_NUM = 32;
    static final byte OP_LE_NUM = 33;
    static final byte OP_GT_NUM = 34;
    static final byte OP_GE_NUM = 35;
    static final byte OP_EQ_NUM = 36;
    static final byte OP_NE_NUM = 37;
    static final byte OP_EQ_VAL = 38;
    static final byte OP_NE_VAL = 39;
    static final byte OP_NOT_NUM = 40;
    static final byte OP_NOT_VAL = 41;
    static final byte OP_BOOL_NUM_TO_VAL = 42;
    static final byte OP_BOOL_VAL = 43;

    // Math functions (compile-time op id)
    static final byte OP_MATH1 = 44;
    static final byte OP_MATH2 = 45;
    static final byte OP_MATH3 = 46;

    // Variables (v.*)
    static final byte OP_LOAD_VAR_NUM = 47;
    static final byte OP_LOAD_VAR_VAL = 48;
    static final byte OP_LOAD_VAR2_NUM = 49;
    static final byte OP_LOAD_VAR2_VAL = 50;
    static final byte OP_STORE_VAR_NUM = 51;
    static final byte OP_STORE_VAR_VAL = 52;
    static final byte OP_STORE_VAR2_NUM = 53;
    static final byte OP_STORE_VAR2_VAL = 54;

    // Local temporaries (t.*) - flat slot array
    static final byte OP_LOAD_TEMP_NUM = 55;
    static final byte OP_LOAD_TEMP_VAL = 56;
    static final byte OP_LOAD_TEMP2_NUM = 57;
    static final byte OP_LOAD_TEMP2_VAL = 58;
    static final byte OP_STORE_TEMP_NUM = 59;
    static final byte OP_STORE_TEMP_VAL = 60;
    static final byte OP_STORE_TEMP2_NUM = 61;
    static final byte OP_STORE_TEMP2_VAL = 62;

    // Queries, bindings, context vars, args, fields
    static final byte OP_LOAD_QUERY_NUM = 63;
    static final byte OP_LOAD_QUERY_VAL = 64;
    static final byte OP_LOAD_BOUND_NUM = 65;
    static final byte OP_LOAD_BOUND_VAL = 66;
    static final byte OP_LOAD_ARG_VAL = 67;
    static final byte OP_LOAD_ARG_NUM = 68;
    static final byte OP_LOAD_CTX_SIMPLE_VAL = 69;
    static final byte OP_LOAD_CTX_2_VAL = 70;
    static final byte OP_STORE_CTX_SIMPLE_VAL = 71;
    static final byte OP_STORE_CTX_2_VAL = 72;
    static final byte OP_FIELD_VAL = 73;
    static final byte OP_FIELD_NUM = 74;

    // Calls & specialized intrinsics
    static final byte OP_FN_GUARD = 75;
    static final byte OP_CALL_FN = 76;
    static final byte OP_Q_POS = 77;
    static final byte OP_PHYSICS1 = 78;
    static final byte OP_PHYSICS2 = 79;
    static final byte OP_CALL_QUERY = 80;

    // Fallback to AST node for rare constructs (for_each, 3+ segment dotted, etc.)
    static final byte OP_FALLBACK_NUM = 81;
    static final byte OP_FALLBACK_VAL = 82;
    static final byte OP_FALLBACK_VOID = 83;
    static final byte OP_CLEAR_TEMPS = 84;
    static final byte OP_BATCH_NEXT = 85;

    // Math1 IDs
    static final int M1_ABS = 0;
    static final int M1_SIN = 1;
    static final int M1_COS = 2;
    static final int M1_TAN = 3;
    static final int M1_ASIN = 4;
    static final int M1_ACOS = 5;
    static final int M1_ATAN = 6;
    static final int M1_CEIL = 7;
    static final int M1_FLOOR = 8;
    static final int M1_ROUND = 9;
    static final int M1_TRUNC = 10;
    static final int M1_SQRT = 11;
    static final int M1_EXP = 12;
    static final int M1_LN = 13;
    static final int M1_SIGN = 14;
    static final int M1_HERMITE = 15;
    static final int M1_MIN_ANGLE = 16;

    // Math2 IDs
    static final int M2_ATAN2 = 0;
    static final int M2_POW = 1;
    static final int M2_MIN = 2;
    static final int M2_MAX = 3;
    static final int M2_MOD = 4;
    static final int M2_RANDOM = 5;
    static final int M2_RANDOM_INT = 6;

    // Math3 IDs
    static final int M3_CLAMP = 0;
    static final int M3_LERP = 1;
    static final int M3_LERPROTATE = 2;
    static final int M3_ROLL = 3;
    static final int M3_ROLLI = 4;

    private static final int[] EMPTY_INTS = new int[0];

    private static final class SlotBinding {
        final Object layoutToken;
        final int[] slots;
        SlotBinding(Object layoutToken, int[] slots) {
            this.layoutToken = layoutToken;
            this.slots = slots;
        }
    }

    private static final class FnBinding {
        final Map<String, MolangProgram> map;
        final MolangProgram[] fns;
        FnBinding(Map<String, MolangProgram> map, MolangProgram[] fns) {
            this.map = map;
            this.fns = fns;
        }
    }

    private static final MolangProgram[] EMPTY_FNS = new MolangProgram[0];

    final byte[] ops;
    final int[] opA;
    final int[] opB;
    final double[] dConsts;
    final MolangValue[] vConsts;
    final String[] strs;
    final String[] varNames;
    final int[] varHashes;
    final String[] fnNames;
    final MolangProgram.Node[] fallbacks;
    final int maxTreeDepth;
    final int maxDStack;
    final int maxOStack;
    final int tempSlotCount;
    final boolean useFlatTemps;
    final int[][] tempChildrenByParent;
    private volatile SlotBinding cachedBinding;
    private volatile FnBinding cachedFns;

    MolangBytecode(
            byte[] ops, int[] opA, int[] opB,
            double[] dConsts, MolangValue[] vConsts,
            String[] strs, String[] varNames, int[] varHashes, String[] fnNames, MolangProgram.Node[] fallbacks,
            int maxTreeDepth, int maxDStack, int maxOStack,
            int tempSlotCount, boolean useFlatTemps, int[][] tempChildrenByParent) {
        this.ops = ops;
        this.opA = opA;
        this.opB = opB;
        this.dConsts = dConsts;
        this.vConsts = vConsts;
        this.strs = strs;
        this.varNames = varNames;
        this.varHashes = varHashes;
        this.fnNames = fnNames;
        this.fallbacks = fallbacks;
        this.maxTreeDepth = maxTreeDepth;
        this.maxDStack = maxDStack;
        this.maxOStack = maxOStack;
        this.tempSlotCount = tempSlotCount;
        this.useFlatTemps = useFlatTemps;
        this.tempChildrenByParent = tempChildrenByParent;
    }

    private int[] resolveVarSlotsFresh(VarStore vars) {
        String[] names = this.varNames;
        int[] hashes = this.varHashes;
        int n = names.length;
        int[] slots = new int[n];
        for (int i = 0; i < n; i++) {
            slots[i] = vars.findSlot(names[i], hashes[i]);
        }
        return slots;
    }

    private MolangProgram[] resolveFns(MolangContext ctx) {
        if (fnNames.length == 0) return EMPTY_FNS;
        Map<String, MolangProgram> map = ctx.functionsMap();
        FnBinding b = this.cachedFns;
        if (b != null && b.map == map) return b.fns;
        MolangProgram[] resolved = new MolangProgram[fnNames.length];
        for (int i = 0; i < fnNames.length; i++) {
            resolved[i] = map.get(fnNames[i]);
        }
        this.cachedFns = new FnBinding(map, resolved);
        return resolved;
    }

    /**
     * Eagerly pre-binds variable slot indices and function references against an immutable model-level
     * {@link VarStore} layout template and function map so entity evaluations hit O(1) slots on frame 0.
     */
    void prebind(VarStore layoutTemplate, Map<String, MolangProgram> functions) {
        if (layoutTemplate != null && layoutTemplate != VarStore.EMPTY && varNames.length > 0) {
            int[] slots = resolveVarSlotsFresh(layoutTemplate);
            this.cachedBinding = new SlotBinding(layoutTemplate.layoutToken, slots);
        }
        if (functions != null && fnNames.length > 0) {
            MolangProgram[] resolved = new MolangProgram[fnNames.length];
            for (int i = 0; i < fnNames.length; i++) {
                resolved[i] = functions.get(fnNames[i]);
            }
            this.cachedFns = new FnBinding(functions, resolved);
        }
    }

    static int math1Id(String fn) {
        return switch (fn) {
            case "abs" -> M1_ABS;
            case "sin" -> M1_SIN;
            case "cos" -> M1_COS;
            case "tan" -> M1_TAN;
            case "asin" -> M1_ASIN;
            case "acos" -> M1_ACOS;
            case "atan" -> M1_ATAN;
            case "ceil" -> M1_CEIL;
            case "floor" -> M1_FLOOR;
            case "round" -> M1_ROUND;
            case "trunc" -> M1_TRUNC;
            case "sqrt" -> M1_SQRT;
            case "exp" -> M1_EXP;
            case "ln" -> M1_LN;
            case "sign" -> M1_SIGN;
            case "hermite_blend", "hermite" -> M1_HERMITE;
            case "min_angle" -> M1_MIN_ANGLE;
            default -> -1;
        };
    }

    static int math2Id(String fn) {
        return switch (fn) {
            case "atan2" -> M2_ATAN2;
            case "pow" -> M2_POW;
            case "min" -> M2_MIN;
            case "max" -> M2_MAX;
            case "mod" -> M2_MOD;
            case "random" -> M2_RANDOM;
            case "random_integer", "randomi" -> M2_RANDOM_INT;
            default -> -1;
        };
    }

    static int math3Id(String fn) {
        return switch (fn) {
            case "clamp" -> M3_CLAMP;
            case "lerp" -> M3_LERP;
            case "lerprotate" -> M3_LERPROTATE;
            case "die_roll", "roll" -> M3_ROLL;
            case "die_roll_integer", "rolli" -> M3_ROLLI;
            default -> -1;
        };
    }

    static MolangBytecode compile(MolangProgram.Node root, int mode) {
        Compiler c = new Compiler(root);
        c.emitNode(root, mode, 0);
        c.closeBlock();
        return c.finish();
    }

    /** Fuses a sequence of timeline instructions into a single linear bytecode program. */
    static MolangBytecode compileBatch(List<MolangProgram> instructions) {
        Compiler c = new Compiler(instructions);
        for (int i = 0, n = instructions.size(); i < n; i++) {
            MolangProgram.Node root = instructions.get(i).root;
            c.beginBatchStatement();
            c.chargeStep(); // matches budget.stepFast(depth) per instruction in PoseClipTimeline
            c.emitNode(root, MODE_VOID, 0);
            c.endBatchStatement(i + 1 < n);
            if (c.varNames.size() > 65535) return null;
        }
        c.closeBlock();
        return c.finish();
    }

    /**
     * Executes this bytecode program against {@code eval}.
     *
     * <p>In {@link #MODE_NUM}, returns the numeric result. In {@link #MODE_VAL}, stores the unboxed-aware
     * result in {@code eval.retObj} / {@code eval.retNum}. In {@link #MODE_VOID}, discards the result.</p>
     */
    double execute(MolangProgram.Evaluation eval, int mode, int dpBase, int opBase, int tempBase, int lpBase) {
        MolangContext ctx = eval.context;
        VarStore vars = ctx.varStore;
        ScriptBudget budget = ctx.budget();
        int[] depth = eval.depth;
        int savedD0 = depth[0];
        int savedD2 = depth[2];
        int lease = depth[ScriptBudget.LEASE_SLOT];

        eval.ensureStacks(dpBase + maxDStack + 8, opBase + maxOStack + 8, tempBase + tempSlotCount, lpBase + 16);
        double[] dStack = eval.dStack;
        MolangValue[] oStack = eval.oStack;
        double[] ovNumStack = eval.ovNumStack;
        byte[] tempTags = eval.tempTags;
        double[] tempNums = eval.tempNums;
        MolangValue[] tempObjs = eval.tempObjs;
        long[] loopStack = eval.loopStack;

        byte[] ops = this.ops;
        int[] opA = this.opA;
        int[] opB = this.opB;
        double[] dConsts = this.dConsts;
        String[] strs = this.strs;

        Object boundLayout = vars.layoutToken;
        Object boundCompact = vars.compactToken;
        int[] vSlots;
        boolean vSlotsPrivate = false;
        if (varNames.length == 0) {
            vSlots = EMPTY_INTS;
        } else {
            SlotBinding sb = this.cachedBinding;
            if (sb != null && sb.layoutToken == boundLayout) {
                vSlots = sb.slots;
            } else {
                vSlots = resolveVarSlotsFresh(vars);
                vSlotsPrivate = true;
            }
        }
        byte[] varTags = vars.tags;
        double[] varNums = vars.numbers;
        MolangValue[] varObjs = vars.objects;
        MolangProgram[] fns = resolveFns(ctx);

        int dp = dpBase;
        int op = opBase;
        int lp = lpBase;
        int pc = 0;
        int len = ops.length;

        try {
            while (pc < len) {
                byte inst = ops[pc];
                int a = opA[pc];
                int b = opB[pc];
                pc++;
                switch (inst) {
                    case OP_STEP_BULK -> {
                        if (lease >= a) {
                            lease -= a;
                        } else {
                            int cur = lease;
                            lease = -1;
                            lease = budget.consumeBulkSlow(depth, cur, a);
                        }
                    }
                    case OP_PUSH_NUM -> dStack[dp++] = dConsts[a];
                    case OP_PUSH_NUM_AS_VAL -> {
                        oStack[op] = null;
                        ovNumStack[op] = dConsts[a];
                        op++;
                    }
                    case OP_NUM_TO_VAL -> {
                        oStack[op] = null;
                        ovNumStack[op] = dStack[--dp];
                        op++;
                    }
                    case OP_VAL_TO_NUM -> {
                        int idx = --op;
                        MolangValue mv = oStack[idx];
                        dStack[dp++] = mv == null ? ovNumStack[idx] : mv.number();
                    }
                    case OP_POP_NUM -> dp--;
                    case OP_POP_VAL -> { oStack[--op] = null; }
                    case OP_DUP_NUM -> { dStack[dp] = dStack[dp - 1]; dp++; }
                    case OP_ADD -> {
                        double r = dStack[dp - 2] + dStack[--dp];
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_SUB -> {
                        double r = dStack[dp - 2] - dStack[--dp];
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_MUL -> {
                        double r = dStack[dp - 2] * dStack[--dp];
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_DIV -> {
                        double y = dStack[--dp];
                        double r = y == 0.0 ? 0.0 : dStack[dp - 1] / y;
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_MOD -> {
                        double y = dStack[--dp];
                        double r = y == 0.0 ? 0.0 : dStack[dp - 1] % y;
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_NEG -> {
                        double r = -dStack[dp - 1];
                        if (!Double.isFinite(r)) throwNonFinite();
                        dStack[dp - 1] = r;
                    }
                    case OP_FINITE -> {
                        if (!Double.isFinite(dStack[dp - 1])) throwNonFinite();
                    }
                    case OP_LT_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] < y ? 1.0 : 0.0;
                    }
                    case OP_LE_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] <= y ? 1.0 : 0.0;
                    }
                    case OP_GT_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] > y ? 1.0 : 0.0;
                    }
                    case OP_GE_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] >= y ? 1.0 : 0.0;
                    }
                    case OP_EQ_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] == y ? 1.0 : 0.0;
                    }
                    case OP_NE_NUM -> {
                        double y = dStack[--dp];
                        dStack[dp - 1] = dStack[dp - 1] != y ? 1.0 : 0.0;
                    }
                    case OP_NOT_NUM -> dStack[dp - 1] = dStack[dp - 1] == 0.0 ? 1.0 : 0.0;
                    case OP_MATH1 -> dStack[dp - 1] = execMath1(a, dStack[dp - 1]);
                    case OP_MATH2 -> {
                        double y = dStack[--dp];
                        double x = dStack[dp - 1];
                        if (a < M2_RANDOM) {
                            dStack[dp - 1] = execMath2Pure(a, x, y);
                        } else {
                            depth[ScriptBudget.LEASE_SLOT] = lease;
                            lease = -1;
                            dStack[dp - 1] = execMath2Random(a, x, y, ctx);
                            lease = depth[ScriptBudget.LEASE_SLOT];
                        }
                    }
                    case OP_LOAD_VAR_NUM -> {
                        int s = vSlots[a];
                        dStack[dp++] = (s >= 0 && varTags[s] == 1) ? varNums[s] : (s < 0 ? 0.0 : vars.readSlotNumber(s));
                    }
                    case OP_LOAD_VAR_VAL -> {
                        int s = vSlots[a];
                        if (s >= 0 && varTags[s] == 1) {
                            oStack[op] = null;
                            ovNumStack[op] = varNums[s];
                        } else if (s >= 0) {
                            vars.loadSlotInto(s, oStack, ovNumStack, op);
                        } else {
                            oStack[op] = MolangValue.Missing.INSTANCE;
                        }
                        op++;
                    }
                    case OP_LOAD_VAR2_NUM -> {
                        int pSlot = vSlots[a >>> 16];
                        int fSlot = vSlots[a & 0xFFFF];
                        if (pSlot >= 0 && varTags[pSlot] == 2 && varObjs[pSlot] instanceof MolangValue.StructValue owner) {
                            dStack[dp++] = owner.fieldLowercaseNumber(strs[b]);
                        } else {
                            dStack[dp++] = (fSlot >= 0 && varTags[fSlot] == 1) ? varNums[fSlot] : (fSlot < 0 ? 0.0 : vars.readSlotNumber(fSlot));
                        }
                    }
                    case OP_STORE_VAR_NUM -> {
                        double v = b == 0 ? dStack[--dp] : dStack[dp - 1];
                        int s = vSlots[a];
                        if (s >= 0 && varTags[s] == 1) {
                            varNums[s] = v;
                        } else {
                            int ns = vars.setSimpleNumberSlot(varNames[a], varHashes[a], v);
                            int[] next = syncVarSlots(vars, vSlots, vSlotsPrivate, boundCompact, a, ns);
                            if (next != vSlots) { vSlots = next; vSlotsPrivate = true; }
                            boundCompact = vars.compactToken;
                            boundLayout = vars.layoutToken;
                            varTags = vars.tags; varNums = vars.numbers; varObjs = vars.objects;
                        }
                    }
                    case OP_STORE_VAR2_NUM -> {
                        double v = (b & 1) == 0 ? dStack[--dp] : dStack[dp - 1];
                        int pSlot = vSlots[a >>> 16];
                        int fSlot = vSlots[a & 0xFFFF];
                        if (fSlot >= 0 && varTags[fSlot] == 1 && (pSlot < 0 || varTags[pSlot] != 2)) {
                            varNums[fSlot] = v;
                        } else {
                            depth[ScriptBudget.LEASE_SLOT] = lease;
                            lease = -1;
                            int ns = execStoreVar2NumSlow(vars, a, b >>> 1, v, depth, ctx);
                            lease = depth[ScriptBudget.LEASE_SLOT];
                            int[] next = syncVarSlots(vars, vSlots, vSlotsPrivate, boundCompact, a & 0xFFFF, ns);
                            if (next != vSlots) { vSlots = next; vSlotsPrivate = true; }
                            boundCompact = vars.compactToken;
                            boundLayout = vars.layoutToken;
                            varTags = vars.tags; varNums = vars.numbers; varObjs = vars.objects;
                        }
                    }
                    case OP_LOAD_TEMP_NUM -> {
                        int slot = tempBase + a;
                        byte tag = tempTags[slot];
                        dStack[dp++] = tag == 1 ? tempNums[slot] : (tag == 2 ? tempObjs[slot].number() : 0.0);
                    }
                    case OP_LOAD_TEMP_VAL -> {
                        int slot = tempBase + a;
                        byte tag = tempTags[slot];
                        if (tag == 1) {
                            oStack[op] = null;
                            ovNumStack[op] = tempNums[slot];
                        } else {
                            oStack[op] = tag == 2 ? tempObjs[slot] : MolangValue.Missing.INSTANCE;
                        }
                        op++;
                    }
                    case OP_LOAD_TEMP2_NUM -> {
                        int pSlot = tempBase + (a >>> 16);
                        int fSlot = tempBase + (a & 0xFFFF);
                        if (tempTags[pSlot] == 2 && tempObjs[pSlot] instanceof MolangValue.StructValue owner) {
                            dStack[dp++] = owner.fieldLowercaseNumber(strs[b]);
                        } else {
                            byte tag = tempTags[fSlot];
                            dStack[dp++] = tag == 1 ? tempNums[fSlot] : (tag == 2 ? tempObjs[fSlot].number() : 0.0);
                        }
                    }
                    case OP_STORE_TEMP_NUM -> {
                        double v = b == 0 ? dStack[--dp] : dStack[dp - 1];
                        int slot = tempBase + a;
                        tempTags[slot] = 1;
                        tempNums[slot] = v;
                        tempObjs[slot] = null;
                    }
                    case OP_STORE_TEMP_VAL -> {
                        int idx = b == 0 ? --op : op - 1;
                        MolangValue mv = oStack[idx];
                        if (mv == null) {
                            int slot = tempBase + a;
                            tempTags[slot] = 1;
                            tempNums[slot] = ovNumStack[idx];
                            tempObjs[slot] = null;
                        } else if (mv instanceof MolangValue.NumberValue nv) {
                            int slot = tempBase + a;
                            tempTags[slot] = 1;
                            tempNums[slot] = nv.value();
                            tempObjs[slot] = null;
                        } else {
                            depth[ScriptBudget.LEASE_SLOT] = lease;
                            lease = -1;
                            execStoreTempVal(tempBase, a, mv, ovNumStack[idx], tempTags, tempNums, tempObjs, budget);
                            lease = depth[ScriptBudget.LEASE_SLOT];
                        }
                        if (b == 0) oStack[idx] = null;
                    }
                    case OP_LOAD_QUERY_NUM -> dStack[dp++] = ctx.queryNumber(strs[a]);
                    case OP_LOAD_ARG_VAL -> {
                        eval.loadArgumentInto(Math.max(0, (int) dStack[--dp]), oStack, ovNumStack, op);
                        op++;
                    }
                    case OP_LOAD_ARG_NUM -> dStack[dp - 1] = eval.loadArgumentNumber(Math.max(0, (int) dStack[dp - 1]));
                    case OP_JMP -> pc = a;
                    case OP_JZ_NUM -> {
                        if (dStack[--dp] == 0.0) pc = a;
                    }
                    case OP_JNZ_NUM -> {
                        if (dStack[--dp] != 0.0) pc = a;
                    }
                    case OP_CALL_QUERY -> {
                        int argc = b & 0x7F;
                        int resMode = (b >>> 7) & 3;
                        int argStart = op - argc;
                        depth[ScriptBudget.LEASE_SLOT] = lease;
                        lease = -1;
                        MolangValue res = execCallQuery(ctx, strs[a], oStack, ovNumStack, argStart, argc, depth, savedD0, savedD2, b >>> 9);
                        lease = depth[ScriptBudget.LEASE_SLOT];
                        for (int i = argStart; i < op; i++) oStack[i] = null;
                        op = argStart;
                        if (resMode == MODE_VAL) { pushBoxedOrUnboxed(res, oStack, ovNumStack, op); op++; }
                        else if (resMode == MODE_NUM) dStack[dp++] = res.number();
                    }
                    case OP_RETURN_VAL -> {
                        int idx = --op;
                        eval.retObj = oStack[idx];
                        eval.retNum = ovNumStack[idx];
                        oStack[idx] = null;
                        eval.flow = MolangProgram.Flow.RETURN;
                        return mode == MODE_NUM ? (eval.retObj == null ? eval.retNum : eval.retObj.number()) : 0.0;
                    }
                    case OP_RETURN_NUM -> {
                        double rv = dStack[--dp];
                        eval.retObj = null;
                        eval.retNum = rv;
                        eval.flow = MolangProgram.Flow.RETURN;
                        return rv;
                    }
                    case OP_CLEAR_TEMPS -> {
                        if (useFlatTemps && tempSlotCount > 0) {
                            for (int i = tempBase, end = tempBase + tempSlotCount; i < end; i++) {
                                tempTags[i] = 0;
                                tempObjs[i] = null;
                            }
                        } else {
                            eval.reset();
                        }
                    }
                    case OP_BATCH_NEXT -> {
                        dp = dpBase;
                        while (op > opBase) oStack[--op] = null;
                        lp = lpBase;
                        eval.flow = MolangProgram.Flow.NONE;
                        pc = a;
                    }
                    default -> {
                        eval.vmDp = dp;
                        eval.vmOp = op;
                        eval.vmLp = lp;
                        eval.vmPc = pc;
                        eval.vmVSlots = vSlots;
                        eval.vmVSlotsPrivate = vSlotsPrivate;
                        eval.vmBoundLayout = boundLayout;
                        eval.vmBoundCompact = boundCompact;
                        depth[ScriptBudget.LEASE_SLOT] = lease;
                        lease = -1;
                        boolean returned = executeCold(eval, ctx, vars, budget, depth, savedD0, savedD2, fns,
                                inst, a, b, dpBase, opBase, tempBase, lpBase, mode);
                        lease = depth[ScriptBudget.LEASE_SLOT];
                        dp = eval.vmDp;
                        op = eval.vmOp;
                        lp = eval.vmLp;
                        pc = eval.vmPc;
                        if (eval.vmBoundLayout != boundLayout) {
                            boundLayout = eval.vmBoundLayout;
                            boundCompact = eval.vmBoundCompact;
                            vSlots = eval.vmVSlots;
                            vSlotsPrivate = eval.vmVSlotsPrivate;
                            varTags = vars.tags; varNums = vars.numbers; varObjs = vars.objects;
                        } else if (eval.vmVSlots != vSlots) {
                            vSlots = eval.vmVSlots;
                            vSlotsPrivate = eval.vmVSlotsPrivate;
                        }
                        if (dStack != eval.dStack) dStack = eval.dStack;
                        if (oStack != eval.oStack) { oStack = eval.oStack; ovNumStack = eval.ovNumStack; }
                        if (tempTags != eval.tempTags) { tempTags = eval.tempTags; tempNums = eval.tempNums; tempObjs = eval.tempObjs; }
                        if (loopStack != eval.loopStack) loopStack = eval.loopStack;
                        if (returned) {
                            return mode == MODE_NUM ? (eval.retObj == null ? eval.retNum : eval.retObj.number()) : 0.0;
                        }
                    }
                }
            }
            if (vSlotsPrivate && varNames.length > 0 && vars.layoutToken == boundLayout) {
                this.cachedBinding = new SlotBinding(boundLayout, vSlots);
            }
            if (mode == MODE_NUM) {
                return dStack[--dp];
            }
            if (mode == MODE_VAL) {
                int idx = --op;
                eval.retObj = oStack[idx];
                eval.retNum = ovNumStack[idx];
                oStack[idx] = null;
                return 0.0;
            }
            return 0.0;
        } finally {
            if (lease >= 0) depth[ScriptBudget.LEASE_SLOT] = lease;
            depth[0] = savedD0;
            depth[2] = savedD2;
            MolangValue[] curO = eval.oStack;
            while (op > opBase) curO[--op] = null;
            if (useFlatTemps && tempSlotCount > 0) {
                MolangValue[] curTO = eval.tempObjs;
                byte[] curTT = eval.tempTags;
                for (int i = tempBase, end = tempBase + tempSlotCount; i < end; i++) {
                    curTO[i] = null;
                    curTT[i] = 0;
                }
            }
        }
    }

    private static void throwNonFinite() {
        throw new MolangException(MolangException.Reason.NON_FINITE, "Non-finite script value");
    }

    private boolean executeCold(MolangProgram.Evaluation eval, MolangContext ctx, VarStore vars, ScriptBudget budget,
                                int[] depth, int savedD0, int savedD2, MolangProgram[] fns,
                                byte inst, int a, int b, int dpBase, int opBase, int tempBase, int lpBase, int mode) {
        double[] dStack = eval.dStack;
        MolangValue[] oStack = eval.oStack;
        double[] ovNumStack = eval.ovNumStack;
        byte[] tempTags = eval.tempTags;
        double[] tempNums = eval.tempNums;
        MolangValue[] tempObjs = eval.tempObjs;
        long[] loopStack = eval.loopStack;
        int dp = eval.vmDp;
        int op = eval.vmOp;
        int lp = eval.vmLp;
        int pc = eval.vmPc;
        int[] vSlots = eval.vmVSlots;
        boolean vSlotsPrivate = eval.vmVSlotsPrivate;
        Object boundLayout = eval.vmBoundLayout;
        Object boundCompact = eval.vmBoundCompact;
        boolean returned = false;
        switch (inst) {
            case OP_PUSH_VAL -> oStack[op++] = vConsts[a];
            case OP_PUSH_MISSING -> oStack[op++] = MolangValue.Missing.INSTANCE;
            case OP_DUP_VAL -> {
                oStack[op] = oStack[op - 1];
                ovNumStack[op] = ovNumStack[op - 1];
                op++;
            }
            case OP_EQ_VAL, OP_NE_VAL -> {
                int ri = --op;
                int li = --op;
                boolean res = unboxedEqual(oStack[li], ovNumStack[li], oStack[ri], ovNumStack[ri]);
                if (inst == OP_NE_VAL) res = !res;
                oStack[li] = null;
                oStack[ri] = null;
                if (a == 0) dStack[dp++] = res ? 1.0 : 0.0;
                else oStack[op++] = MolangValue.bool(res);
            }
            case OP_NOT_VAL -> {
                int idx = --op;
                MolangValue mv = oStack[idx];
                boolean res = !(mv == null ? ovNumStack[idx] != 0.0 : mv.truth());
                oStack[idx] = null;
                if (a == 0) dStack[dp++] = res ? 1.0 : 0.0;
                else oStack[op++] = MolangValue.bool(res);
            }
            case OP_BOOL_NUM_TO_VAL -> oStack[op++] = MolangValue.bool(dStack[--dp] != 0.0);
            case OP_BOOL_VAL -> {
                int idx = op - 1;
                MolangValue mv = oStack[idx];
                boolean t = mv == null ? ovNumStack[idx] != 0.0 : mv.truth();
                oStack[idx] = MolangValue.bool(t);
            }
            case OP_MATH3 -> {
                double z = dStack[--dp];
                double y = dStack[--dp];
                double x = dStack[dp - 1];
                dStack[dp - 1] = a >= M3_ROLL
                        ? MolangContext.finite(ctx.roll(x, y, z, a == M3_ROLLI))
                        : execMath3Pure(a, x, y, z);
            }
            case OP_LOAD_VAR2_VAL -> {
                int pSlot = vSlots[a >>> 16];
                int fSlot = vSlots[a & 0xFFFF];
                if (fSlot >= 0 && vars.tags[fSlot] == 1 && (pSlot < 0 || vars.tags[pSlot] != 2)) {
                    oStack[op] = null;
                    ovNumStack[op] = vars.numbers[fSlot];
                } else {
                    execLoadVar2ValSlow(vars, pSlot, fSlot, strs[b], oStack, ovNumStack, op);
                }
                op++;
            }
            case OP_STORE_VAR_VAL -> {
                int idx = b == 0 ? --op : op - 1;
                MolangValue mv = oStack[idx];
                int s = vSlots[a];
                if (mv == null && s >= 0 && vars.tags[s] == 1) {
                    vars.numbers[s] = ovNumStack[idx];
                } else {
                    int ns = execStoreVarValSlow(vars, a, mv, ovNumStack[idx], budget);
                    int[] next = syncVarSlots(vars, vSlots, vSlotsPrivate, boundCompact, a, ns);
                    if (next != vSlots) { vSlots = next; vSlotsPrivate = true; }
                    boundCompact = vars.compactToken;
                    boundLayout = vars.layoutToken;
                }
                if (b == 0) oStack[idx] = null;
            }
            case OP_STORE_VAR2_VAL -> {
                int pop = b & 1;
                int idx = pop == 0 ? --op : op - 1;
                MolangValue mv = oStack[idx];
                int pSlot = vSlots[a >>> 16];
                int fSlot = vSlots[a & 0xFFFF];
                if (mv == null && fSlot >= 0 && vars.tags[fSlot] == 1 && (pSlot < 0 || vars.tags[pSlot] != 2)) {
                    vars.numbers[fSlot] = ovNumStack[idx];
                } else {
                    int ns = execStoreVar2ValSlow(vars, a, b >>> 1, mv, ovNumStack[idx], depth, ctx);
                    int[] next = syncVarSlots(vars, vSlots, vSlotsPrivate, boundCompact, a & 0xFFFF, ns);
                    if (next != vSlots) { vSlots = next; vSlotsPrivate = true; }
                    boundCompact = vars.compactToken;
                    boundLayout = vars.layoutToken;
                }
                if (pop == 0) oStack[idx] = null;
            }
            case OP_LOAD_TEMP2_VAL -> {
                execLoadTemp2Val(tempBase, a, strs[b], tempTags, tempNums, tempObjs, oStack, ovNumStack, op);
                op++;
            }
            case OP_STORE_TEMP2_NUM -> {
                double v = (b & 1) == 0 ? dStack[--dp] : dStack[dp - 1];
                execStoreTemp2Num(tempBase, a, strs[b >>> 1], v, tempTags, tempNums, tempObjs, depth, ctx);
            }
            case OP_STORE_TEMP2_VAL -> {
                int pop = b & 1;
                int idx = pop == 0 ? --op : op - 1;
                execStoreTemp2Val(tempBase, a, strs[b >>> 1], oStack[idx], ovNumStack[idx], tempTags, tempNums, tempObjs, depth, ctx);
                if (pop == 0) oStack[idx] = null;
            }
            case OP_LOAD_QUERY_VAL -> {
                pushBoxedOrUnboxed(ctx.query(strs[a]), oStack, ovNumStack, op);
                op++;
            }
            case OP_LOAD_BOUND_NUM -> dStack[dp++] = ctx.boundNumber(strs[a]);
            case OP_LOAD_BOUND_VAL -> {
                pushBoxedOrUnboxed(ctx.boundValue(strs[a]), oStack, ovNumStack, op);
                op++;
            }
            case OP_LOAD_CTX_SIMPLE_VAL -> {
                pushBoxedOrUnboxed(eval.contextVariableSimple(strs[a]), oStack, ovNumStack, op);
                op++;
            }
            case OP_LOAD_CTX_2_VAL -> {
                pushBoxedOrUnboxed(eval.contextVariable2(strs[a], strs[a + 1], strs[a + 2]), oStack, ovNumStack, op);
                op++;
            }
            case OP_STORE_CTX_SIMPLE_VAL -> {
                int idx = b == 0 ? --op : op - 1;
                ctx.contextVariableSimple(strs[a], boxStack(oStack, ovNumStack, idx));
                if (b == 0) oStack[idx] = null;
            }
            case OP_STORE_CTX_2_VAL -> {
                int idx = b == 0 ? --op : op - 1;
                ctx.contextVariable2(strs[a], strs[a + 1], strs[a + 2], boxStack(oStack, ovNumStack, idx), depth);
                if (b == 0) oStack[idx] = null;
            }
            case OP_FIELD_VAL -> {
                int idx = op - 1;
                MolangValue owner = oStack[idx];
                if (owner == null) oStack[idx] = MolangValue.Missing.INSTANCE;
                else pushBoxedOrUnboxed(owner.fieldLowercase(strs[a]), oStack, ovNumStack, idx);
            }
            case OP_FIELD_NUM -> {
                int idx = --op;
                MolangValue owner = oStack[idx];
                oStack[idx] = null;
                dStack[dp++] = owner == null ? 0.0 : owner.fieldLowercaseNumber(strs[a]);
            }
            case OP_JZ_VAL -> {
                int idx = --op;
                MolangValue mv = oStack[idx];
                boolean truth = mv == null ? ovNumStack[idx] != 0.0 : mv.truth();
                oStack[idx] = null;
                if (!truth) pc = a;
            }
            case OP_JNZ_VAL -> {
                int idx = --op;
                MolangValue mv = oStack[idx];
                boolean truth = mv == null ? ovNumStack[idx] != 0.0 : mv.truth();
                oStack[idx] = null;
                if (truth) pc = a;
            }
            case OP_J_NOT_MISSING -> {
                if (oStack[op - 1] != MolangValue.Missing.INSTANCE) pc = a;
            }
            case OP_RETURN_VAL -> {
                int idx = --op;
                eval.retObj = oStack[idx];
                eval.retNum = ovNumStack[idx];
                oStack[idx] = null;
                eval.flow = MolangProgram.Flow.RETURN;
                returned = true;
            }
            case OP_RETURN_NUM -> {
                eval.retObj = null;
                eval.retNum = dStack[--dp];
                eval.flow = MolangProgram.Flow.RETURN;
                returned = true;
            }
            case OP_RETURN_VOID -> {
                eval.retObj = null;
                eval.retNum = 0.0;
                eval.flow = MolangProgram.Flow.RETURN;
                returned = true;
            }
            case OP_LOOP_INIT -> {
                long times = (long) Math.max(0.0, Math.floor(dStack[--dp]));
                loopStack[lp++] = times;
                if (b == MODE_NUM) dStack[dp++] = 0.0;
                else if (b == MODE_VAL) { oStack[op] = null; ovNumStack[op] = 0.0; op++; }
                if (times <= 0L) {
                    lp--;
                    pc = a;
                }
            }
            case OP_LOOP_NEXT -> {
                long rem = loopStack[lp - 1];
                if (rem <= 0L) {
                    lp--;
                    pc = a;
                } else {
                    loopStack[lp - 1] = rem - 1L;
                    int leaseNow = depth[ScriptBudget.LEASE_SLOT];
                    if (leaseNow > 0) depth[ScriptBudget.LEASE_SLOT] = leaseNow - 1;
                    else depth[ScriptBudget.LEASE_SLOT] = budget.consumeBulkSlow(depth, leaseNow, 1);
                    if (b == MODE_NUM) dp--;
                    else if (b == MODE_VAL) oStack[--op] = null;
                }
            }
            case OP_LOOP_BREAK, OP_LOOP_CONTINUE -> {
                int resMode = (b >>> 24) & 3;
                if (inst == OP_LOOP_BREAK) lp = lpBase + ((b >>> 16) & 0xFF) - 1;
                dp = dpBase + ((b >>> 8) & 0xFF);
                int targetOp = opBase + (b & 0xFF);
                while (op > targetOp) oStack[--op] = null;
                if (resMode == MODE_NUM) dStack[dp++] = 0.0;
                else if (resMode == MODE_VAL) { oStack[op] = null; ovNumStack[op] = 0.0; op++; }
                pc = a;
            }
            case OP_FN_GUARD -> {
                if (fns[a] == null) {
                    int skipPc = b & 0xFFFFFF;
                    int resMode = b >>> 24;
                    if (resMode == MODE_VAL) oStack[op++] = MolangValue.Missing.INSTANCE;
                    else if (resMode == MODE_NUM) dStack[dp++] = 0.0;
                    pc = skipPc;
                }
            }
            case OP_CALL_FN -> {
                int argc = b & 0x7F;
                int resMode = (b >>> 7) & 3;
                int argStart = op - argc;
                execCallFn(eval, ctx, budget, depth, savedD0, savedD2, fns, a, argc, b >>> 10, dp, argStart, op, tempBase + tempSlotCount, lp);
                dStack = eval.dStack; oStack = eval.oStack; ovNumStack = eval.ovNumStack;
                op = argStart;
                if (vars.layoutToken != boundLayout) {
                    boundLayout = vars.layoutToken; boundCompact = vars.compactToken;
                    vSlots = resolveVarSlotsFresh(vars); vSlotsPrivate = true;
                }
                eval.flow = MolangProgram.Flow.NONE;
                if (resMode == MODE_VAL) {
                    oStack[op] = eval.retObj;
                    ovNumStack[op] = eval.retNum;
                    op++;
                } else if (resMode == MODE_NUM) {
                    dStack[dp++] = eval.retObj == null ? eval.retNum : eval.retObj.number();
                }
            }
            case OP_Q_POS -> {
                int axis = (int) dStack[--dp];
                double r = execQPos(ctx, strs[a], axis, b, oStack, ovNumStack, op);
                if (b == MODE_NUM) dStack[dp++] = r;
                else if (b == MODE_VAL) op++;
            }
            case OP_PHYSICS1 -> {
                int argc = b & 0xF;
                int resMode = (b >>> 4) & 3;
                double smoothing = argc >= 3 ? dStack[--dp] : 1.0;
                double input = dStack[--dp];
                double r = execPhysics1(ctx, strs[a], input, smoothing, resMode, oStack, ovNumStack, op);
                if (resMode == MODE_NUM) dStack[dp++] = r;
                else if (resMode == MODE_VAL) op++;
            }
            case OP_PHYSICS2 -> {
                int argc = b & 0xF;
                int resMode = (b >>> 4) & 3;
                double cArg = argc >= 5 ? dStack[--dp] : 1.0;
                double bArg = argc >= 4 ? dStack[--dp] : 1.0;
                double aArg = argc >= 3 ? dStack[--dp] : 1.0;
                double input = dStack[--dp];
                double r = execPhysics2(ctx, strs[a], input, aArg, bArg, cArg, resMode, oStack, ovNumStack, op);
                if (resMode == MODE_NUM) dStack[dp++] = r;
                else if (resMode == MODE_VAL) op++;
            }
            case OP_CALL_QUERY -> {
                int argc = b & 0x7F;
                int resMode = (b >>> 7) & 3;
                int argStart = op - argc;
                MolangValue res = execCallQuery(ctx, strs[a], oStack, ovNumStack, argStart, argc, depth, savedD0, savedD2, b >>> 9);
                for (int i = argStart; i < op; i++) oStack[i] = null;
                op = argStart;
                if (resMode == MODE_VAL) { pushBoxedOrUnboxed(res, oStack, ovNumStack, op); op++; }
                else if (resMode == MODE_NUM) dStack[dp++] = res.number();
            }
            case OP_FALLBACK_NUM, OP_FALLBACK_VAL, OP_FALLBACK_VOID -> {
                if (inst == OP_FALLBACK_NUM) {
                    double rv = execFallbackNum(fallbacks[a], eval, depth, savedD0, savedD2, b);
                    if (eval.flow == MolangProgram.Flow.RETURN) {
                        returned = true;
                    } else {
                        dStack[dp++] = rv;
                    }
                } else {
                    MolangValue rv = execFallbackVal(fallbacks[a], eval, depth, savedD0, savedD2, b);
                    if (eval.flow == MolangProgram.Flow.RETURN) {
                        eval.retObj = rv;
                        returned = true;
                    } else if (inst == OP_FALLBACK_VAL) {
                        pushBoxedOrUnboxed(rv, oStack, ovNumStack, op);
                        op++;
                    }
                }
                if (vars.layoutToken != boundLayout) {
                    boundLayout = vars.layoutToken; boundCompact = vars.compactToken;
                    vSlots = resolveVarSlotsFresh(vars); vSlotsPrivate = true;
                }
            }
            default -> throw new AssertionError("Unknown opcode: " + inst);
        }
        eval.vmDp = dp;
        eval.vmOp = op;
        eval.vmLp = lp;
        eval.vmPc = pc;
        eval.vmVSlots = vSlots;
        eval.vmVSlotsPrivate = vSlotsPrivate;
        eval.vmBoundLayout = boundLayout;
        eval.vmBoundCompact = boundCompact;
        return returned;
    }

    private static void pushBoxedOrUnboxed(MolangValue v, MolangValue[] oStack, double[] ovNumStack, int sp) {
        if (v instanceof MolangValue.NumberValue nv) {
            oStack[sp] = null;
            ovNumStack[sp] = nv.value();
        } else {
            oStack[sp] = v;
        }
    }

    private int[] syncVarSlots(VarStore vars, int[] vSlots, boolean vSlotsPrivate, Object boundCompact, int refIdx, int ns) {
        if (vars.compactToken != boundCompact) {
            return resolveVarSlotsFresh(vars);
        }
        if (ns >= 0 && vSlots[refIdx] != ns) {
            int[] out = vSlotsPrivate ? vSlots : vSlots.clone();
            out[refIdx] = ns;
            return out;
        }
        return vSlots;
    }

    private static void execLoadVar2ValSlow(VarStore vars, int pSlot, int fSlot, String field,
                                            MolangValue[] oStack, double[] ovNumStack, int sp) {
        if (pSlot >= 0 && vars.tags[pSlot] == 2 && vars.objects[pSlot] instanceof MolangValue.StructValue owner) {
            pushBoxedOrUnboxed(owner.fieldLowercase(field), oStack, ovNumStack, sp);
        } else if (fSlot >= 0) {
            vars.loadSlotInto(fSlot, oStack, ovNumStack, sp);
        } else {
            oStack[sp] = MolangValue.Missing.INSTANCE;
        }
    }

    private int execStoreVarValSlow(VarStore vars, int refIdx, MolangValue mv, double numVal, ScriptBudget budget) {
        return mv == null
                ? vars.setSimpleNumberSlot(varNames[refIdx], varHashes[refIdx], numVal)
                : vars.setSimpleValueSlot(varNames[refIdx], varHashes[refIdx], mv, budget);
    }

    private int execStoreVar2NumSlow(VarStore vars, int packedRefs, int strIdx, double val, int[] depth, MolangContext ctx) {
        int fRef = packedRefs & 0xFFFF;
        int pRef = packedRefs >>> 16;
        return vars.set2NumberSlot(varNames[fRef], varHashes[fRef], varNames[pRef], varHashes[pRef], strs[strIdx], val, depth, ctx);
    }

    private int execStoreVar2ValSlow(VarStore vars, int packedRefs, int strIdx, MolangValue mv, double numVal, int[] depth, MolangContext ctx) {
        int fRef = packedRefs & 0xFFFF;
        int pRef = packedRefs >>> 16;
        return mv == null
                ? vars.set2NumberSlot(varNames[fRef], varHashes[fRef], varNames[pRef], varHashes[pRef], strs[strIdx], numVal, depth, ctx)
                : vars.set2ValueSlot(varNames[fRef], varHashes[fRef], varNames[pRef], varHashes[pRef], strs[strIdx], mv, depth, ctx);
    }

    private void execCallFn(MolangProgram.Evaluation eval, MolangContext ctx, ScriptBudget budget,
                            int[] depth, int savedD0, int savedD2, MolangProgram[] fns,
                            int fnIdx, int argc, int relDepth, int dp, int argStart, int op, int nextTempBase, int lp) {
        MolangProgram callee = fns[fnIdx];
        if (callee == null) callee = ctx.function(fnNames[fnIdx]);
        depth[0] = savedD0 + relDepth;
        depth[2] = savedD2 + relDepth;
        budget.enterFunction(depth);
        try {
            callee.evaluateFrame(eval, argStart, argc, dp, op, nextTempBase, lp);
        } finally {
            budget.leaveFunction(depth);
            depth[0] = savedD0;
            depth[2] = savedD2;
            MolangValue[] oStack = eval.oStack;
            for (int i = argStart; i < op; i++) oStack[i] = null;
        }
    }

    private static double execMath1(int op, double x) {
        double r = switch (op) {
            case M1_ABS -> Math.abs(x);
            case M1_SIN -> Math.sin(Math.toRadians(x));
            case M1_COS -> Math.cos(Math.toRadians(x));
            case M1_TAN -> Math.tan(Math.toRadians(x));
            case M1_ASIN -> Math.asin(x);
            case M1_ACOS -> Math.acos(x);
            case M1_ATAN -> Math.atan(x);
            case M1_CEIL -> Math.ceil(x);
            case M1_FLOOR -> Math.floor(x);
            case M1_ROUND -> Math.floor(x + 0.5);
            case M1_TRUNC -> x < 0.0 ? Math.ceil(x) : Math.floor(x);
            case M1_SQRT -> Math.sqrt(x);
            case M1_EXP -> Math.exp(x);
            case M1_LN -> Math.log(x);
            case M1_SIGN -> Math.signum(x);
            case M1_HERMITE -> x * x * (3.0 - 2.0 * x);
            case M1_MIN_ANGLE -> MolangProgram.angle(x);
            default -> throw new AssertionError(op);
        };
        return MolangContext.finite(r);
    }

    private static double execMath2Pure(int op, double x, double y) {
        double r = switch (op) {
            case M2_ATAN2 -> Math.atan2(x, y);
            case M2_POW -> y == 2.0 ? x * x : Math.pow(x, y);
            case M2_MIN -> Math.min(x, y);
            case M2_MAX -> Math.max(x, y);
            case M2_MOD -> y == 0.0 ? 0.0 : x % y;
            default -> throw new AssertionError(op);
        };
        return MolangContext.finite(r);
    }

    private static double execMath2Random(int op, double x, double y, MolangContext ctx) {
        return MolangContext.finite(op == M2_RANDOM ? ctx.random(x, y) : ctx.randomInteger(x, y));
    }

    private static double execMath3Pure(int op, double x, double y, double z) {
        double r = switch (op) {
            case M3_CLAMP -> Math.max(y, Math.min(z, x));
            case M3_LERP -> x + (y - x) * z;
            case M3_LERPROTATE -> x + MolangProgram.angle(y - x) * z;
            default -> throw new AssertionError(op);
        };
        return MolangContext.finite(r);
    }

    private static void execLoadTemp2Val(int tempBase, int packed, String child,
                                         byte[] tempTags, double[] tempNums, MolangValue[] tempObjs,
                                         MolangValue[] oStack, double[] ovNumStack, int sp) {
        int pSlot = tempBase + (packed >>> 16);
        int fSlot = tempBase + (packed & 0xFFFF);
        if (tempTags[pSlot] == 2 && tempObjs[pSlot] instanceof MolangValue.StructValue owner) {
            pushBoxedOrUnboxed(owner.fieldLowercase(child), oStack, ovNumStack, sp);
            return;
        }
        byte tag = tempTags[fSlot];
        if (tag == 1) {
            oStack[sp] = null;
            ovNumStack[sp] = tempNums[fSlot];
        } else {
            oStack[sp] = tag == 2 ? tempObjs[fSlot] : MolangValue.Missing.INSTANCE;
        }
    }

    private void execStoreTempVal(int tempBase, int slotRel, MolangValue mv, double numVal,
                                  byte[] tempTags, double[] tempNums, MolangValue[] tempObjs, ScriptBudget budget) {
        int slot = tempBase + slotRel;
        if (mv == null) {
            tempTags[slot] = 1;
            tempNums[slot] = numVal;
            tempObjs[slot] = null;
        } else if (mv instanceof MolangValue.NumberValue nv) {
            tempTags[slot] = 1;
            tempNums[slot] = nv.value();
            tempObjs[slot] = null;
        } else if (mv == MolangValue.Missing.INSTANCE) {
            tempTags[slot] = 0;
            tempObjs[slot] = null;
        } else {
            if (mv instanceof MolangValue.StructValue && tempChildrenByParent != null) {
                int[] kids = tempChildrenByParent[slotRel];
                if (kids != null) {
                    for (int kid : kids) {
                        int ks = tempBase + kid;
                        if (tempTags[ks] != 0) {
                            budget.step();
                            tempTags[ks] = 0;
                            tempObjs[ks] = null;
                        }
                    }
                }
            }
            tempTags[slot] = 2;
            tempObjs[slot] = mv;
        }
    }

    private static void execStoreTemp2Num(int tempBase, int packed, String child, double v,
                                          byte[] tempTags, double[] tempNums, MolangValue[] tempObjs,
                                          int[] depth, MolangContext ctx) {
        int pSlot = tempBase + (packed >>> 16);
        int fSlot = tempBase + (packed & 0xFFFF);
        if (tempTags[pSlot] == 2 && tempObjs[pSlot] instanceof MolangValue.StructValue owner) {
            tempObjs[pSlot] = ctx.propertySingle(owner, child, MolangValue.number(v), depth);
        } else {
            tempTags[fSlot] = 1;
            tempNums[fSlot] = v;
            tempObjs[fSlot] = null;
        }
    }

    private static void execStoreTemp2Val(int tempBase, int packed, String child, MolangValue mv, double numVal,
                                          byte[] tempTags, double[] tempNums, MolangValue[] tempObjs,
                                          int[] depth, MolangContext ctx) {
        int pSlot = tempBase + (packed >>> 16);
        int fSlot = tempBase + (packed & 0xFFFF);
        if (tempTags[pSlot] == 2 && tempObjs[pSlot] instanceof MolangValue.StructValue owner) {
            tempObjs[pSlot] = ctx.propertySingle(owner, child, mv == null ? MolangValue.number(numVal) : mv, depth);
        } else if (mv == null) {
            tempTags[fSlot] = 1;
            tempNums[fSlot] = numVal;
            tempObjs[fSlot] = null;
        } else if (mv instanceof MolangValue.NumberValue nv) {
            tempTags[fSlot] = 1;
            tempNums[fSlot] = nv.value();
            tempObjs[fSlot] = null;
        } else if (mv == MolangValue.Missing.INSTANCE) {
            tempTags[fSlot] = 0;
            tempObjs[fSlot] = null;
        } else {
            tempTags[fSlot] = 2;
            tempObjs[fSlot] = mv;
        }
    }

    private static double execQPos(MolangContext ctx, String binding, int axis, int resMode,
                                   MolangValue[] oStack, double[] ovNumStack, int sp) {
        MolangValue suppressed = ctx.suppressedEffect(binding);
        double r = suppressed != null ? suppressed.number() : ctx.queryPositionAxisNumber(binding, axis);
        if (resMode == MODE_VAL) {
            if (suppressed != null) oStack[sp] = suppressed;
            else if (axis < 0 || axis > 2) oStack[sp] = MolangValue.Missing.INSTANCE;
            else { oStack[sp] = null; ovNumStack[sp] = r; }
        }
        return r;
    }

    private static double execPhysics1(MolangContext ctx, String key, double input, double smoothing, int resMode,
                                       MolangValue[] oStack, double[] ovNumStack, int sp) {
        MolangValue suppressed = ctx.suppressedEffect("ysm.first_order");
        double r = suppressed != null ? suppressed.number() : ctx.callFirstOrder(key, input, smoothing);
        if (resMode == MODE_VAL) {
            if (suppressed != null) oStack[sp] = suppressed;
            else { oStack[sp] = null; ovNumStack[sp] = r; }
        }
        return r;
    }

    private static double execPhysics2(MolangContext ctx, String key, double input, double aArg, double bArg, double cArg,
                                       int resMode, MolangValue[] oStack, double[] ovNumStack, int sp) {
        MolangValue suppressed = ctx.suppressedEffect("ysm.second_order");
        double r = suppressed != null ? suppressed.number() : ctx.callSecondOrder(key, input, aArg, bArg, cArg);
        if (resMode == MODE_VAL) {
            if (suppressed != null) oStack[sp] = suppressed;
            else { oStack[sp] = null; ovNumStack[sp] = r; }
        }
        return r;
    }

    private static MolangValue execCallQuery(MolangContext ctx, String binding, MolangValue[] oStack, double[] ovNumStack,
                                             int argStart, int argc, int[] depth, int savedD0, int savedD2, int relDepth) {
        MolangValue suppressed = ctx.suppressedEffect(binding);
        if (suppressed != null) return suppressed;
        if (argc == 1) {
            MolangValue arg0 = boxStack(oStack, ovNumStack, argStart);
            depth[0] = savedD0 + relDepth;
            depth[2] = savedD2 + relDepth;
            try {
                return ctx.call1(binding, arg0);
            } finally {
                depth[0] = savedD0;
                depth[2] = savedD2;
            }
        }
        List<MolangValue> callArgs;
        if (argc == 0) callArgs = List.of();
        else if (argc == 2) callArgs = List.of(boxStack(oStack, ovNumStack, argStart), boxStack(oStack, ovNumStack, argStart + 1));
        else if (argc == 3) callArgs = List.of(boxStack(oStack, ovNumStack, argStart), boxStack(oStack, ovNumStack, argStart + 1), boxStack(oStack, ovNumStack, argStart + 2));
        else {
            ArrayList<MolangValue> list = new ArrayList<>(argc);
            for (int i = 0; i < argc; i++) list.add(boxStack(oStack, ovNumStack, argStart + i));
            callArgs = list;
        }
        depth[0] = savedD0 + relDepth;
        depth[2] = savedD2 + relDepth;
        try {
            return ctx.call(binding, callArgs);
        } finally {
            depth[0] = savedD0;
            depth[2] = savedD2;
        }
    }

    private static double execFallbackNum(MolangProgram.Node node, MolangProgram.Evaluation eval,
                                          int[] depth, int savedD0, int savedD2, int relDepth) {
        depth[0] = savedD0 + relDepth;
        depth[2] = savedD2 + relDepth;
        try { return node.run(eval); }
        finally { depth[0] = savedD0; depth[2] = savedD2; }
    }

    private static MolangValue execFallbackVal(MolangProgram.Node node, MolangProgram.Evaluation eval,
                                               int[] depth, int savedD0, int savedD2, int relDepth) {
        depth[0] = savedD0 + relDepth;
        depth[2] = savedD2 + relDepth;
        try { return node.runNullable(eval); }
        finally { depth[0] = savedD0; depth[2] = savedD2; }
    }

    private static MolangValue boxStack(MolangValue[] oStack, double[] ovNumStack, int idx) {
        MolangValue mv = oStack[idx];
        return mv != null ? mv : MolangValue.number(ovNumStack[idx]);
    }

    private static boolean unboxedEqual(MolangValue lObj, double lNum, MolangValue rObj, double rNum) {
        if (lObj == null) {
            return lNum == (rObj == null ? rNum : rObj.number());
        }
        if (rObj == null) {
            return lObj.number() == rNum;
        }
        return lObj instanceof MolangValue.NumberValue || rObj instanceof MolangValue.NumberValue
                ? lObj.number() == rObj.number()
                : lObj.equals(rObj);
    }

    private static final class Compiler {
        private byte[] ops = new byte[32];
        private int[] opA = new int[32];
        private int[] opB = new int[32];
        private int size;

        private final List<Double> dConsts = new ArrayList<>();
        private final List<MolangValue> vConsts = new ArrayList<>();
        private final List<String> strs = new ArrayList<>();
        private final List<String> varNames = new ArrayList<>();
        private final List<Integer> varHashes = new ArrayList<>();
        private final Map<String, Integer> varRefMap = new HashMap<>();
        private final List<String> fnNames = new ArrayList<>();
        private final Map<String, Integer> fnRefMap = new HashMap<>();
        private final List<MolangProgram.Node> fallbacks = new ArrayList<>();

        private final int maxTreeDepth;
        private boolean useFlatTemps = true;
        private final Map<String, Integer> tempSlots = new HashMap<>();
        private final Map<Integer, List<Integer>> parentToChildren = new HashMap<>();
        private final boolean batchMode;
        private final List<Integer> batchReturnPatches = new ArrayList<>();
        private boolean batchStmtTouchedTemps;

        private int curBlockPc = -1;
        private int curBlockSteps = 0;

        private int curDStack = 0;
        private int maxDStack = 4;
        private int curOStack = 0;
        private int maxOStack = 4;

        private static final class LoopFrame {
            final int loopDepth;
            final int mode;
            final int baseDp;
            final int baseOp;
            final int continueTarget;
            final List<Integer> breakPatches = new ArrayList<>();
            LoopFrame(int loopDepth, int mode, int baseDp, int baseOp, int continueTarget) {
                this.loopDepth = loopDepth;
                this.mode = mode;
                this.baseDp = baseDp;
                this.baseOp = baseOp;
                this.continueTarget = continueTarget;
            }
        }
        private final List<LoopFrame> loops = new ArrayList<>();

        Compiler(MolangProgram.Node root) {
            this.maxTreeDepth = root.height;
            this.batchMode = false;
            scanTemps(root);
            if (tempSlots.size() > 4096) useFlatTemps = false;
        }

        Compiler(List<MolangProgram> batch) {
            int maxH = 1;
            this.batchMode = true;
            for (int i = 0, n = batch.size(); i < n; i++) {
                MolangProgram.Node r = batch.get(i).root;
                if (r.height > maxH) maxH = r.height;
                scanTemps(r);
            }
            this.maxTreeDepth = maxH;
            if (tempSlots.size() > 4096) useFlatTemps = false;
        }

        void beginBatchStatement() {
            batchReturnPatches.clear();
            batchStmtTouchedTemps = false;
        }

        void endBatchStatement(boolean hasNext) {
            closeBlock();
            int afterPc = size;
            for (int patchPc : batchReturnPatches) opA[patchPc] = afterPc;
            batchReturnPatches.clear();
            if (hasNext && (batchStmtTouchedTemps || !useFlatTemps)) {
                emitRaw(OP_CLEAR_TEMPS, 0, 0);
            }
        }

        private void scanTemps(MolangProgram.Node n) {
            if (n == null || !useFlatTemps) return;
            switch (n.kind) {
                case MolangProgram.K_TEMP_SIMPLE, MolangProgram.K_ASSIGN_TEMP_SIMPLE -> tempSlot(n.s1);
                case MolangProgram.K_TEMP_2, MolangProgram.K_ASSIGN_TEMP_2 -> {
                    int p = tempSlot(n.s2);
                    int f = tempSlot(n.s1);
                    List<Integer> kids = parentToChildren.computeIfAbsent(p, k -> new ArrayList<>(4));
                    if (!kids.contains(f)) kids.add(f);
                }
                case MolangProgram.K_OP, MolangProgram.K_NULLABLE -> {
                    // Fallback node might touch t.* via HashMap (e.g. 3-segment t.a.b.c or for_each)
                    useFlatTemps = false;
                    return;
                }
                default -> { }
            }
            scanTemps(n.a);
            scanTemps(n.b);
            scanTemps(n.c);
            if (n.children != null) {
                for (MolangProgram.Node ch : n.children) scanTemps(ch);
            }
        }

        private int tempSlot(String name) {
            Integer existing = tempSlots.get(name);
            if (existing != null) return existing;
            int id = tempSlots.size();
            tempSlots.put(name, id);
            return id;
        }

        private void chargeStep() {
            if (curBlockPc < 0) {
                curBlockPc = emitRaw(OP_STEP_BULK, 0, 0);
                curBlockSteps = 0;
            }
            curBlockSteps++;
        }

        private void closeBlock() {
            if (curBlockPc >= 0) {
                opA[curBlockPc] = curBlockSteps;
                curBlockPc = -1;
                curBlockSteps = 0;
            }
        }

        private int emitRaw(byte op, int a, int b) {
            if (size == ops.length) {
                int next = ops.length * 2;
                ops = Arrays.copyOf(ops, next);
                opA = Arrays.copyOf(opA, next);
                opB = Arrays.copyOf(opB, next);
            }
            int idx = size++;
            ops[idx] = op;
            opA[idx] = a;
            opB[idx] = b;
            return idx;
        }

        private int addDouble(double v) {
            int idx = dConsts.size();
            dConsts.add(v);
            return idx;
        }

        private int addVal(MolangValue v) {
            int idx = vConsts.size();
            vConsts.add(v);
            return idx;
        }

        private int addStr(String s) {
            int idx = strs.size();
            strs.add(SmallFieldMap.internField(s));
            return idx;
        }

        private int addStr3(String full, String parent, String child) {
            int idx = strs.size();
            strs.add(full);
            strs.add(parent);
            strs.add(child);
            return idx;
        }

        private int varRef(String name) {
            Integer existing = varRefMap.get(name);
            if (existing != null) return existing;
            int id = varNames.size();
            varNames.add(name);
            varHashes.add(VarStore.mixHash(name));
            varRefMap.put(name, id);
            return id;
        }

        private int fnRef(String name) {
            Integer existing = fnRefMap.get(name);
            if (existing != null) return existing;
            int id = fnNames.size();
            fnNames.add(name);
            fnRefMap.put(name, id);
            return id;
        }

        private int addFallback(MolangProgram.Node n) {
            int idx = fallbacks.size();
            fallbacks.add(n);
            return idx;
        }

        private void pushD(int n) {
            curDStack += n;
            if (curDStack > maxDStack) maxDStack = curDStack;
        }

        private void pushO(int n) {
            curOStack += n;
            if (curOStack > maxOStack) maxOStack = curOStack;
        }

        private void emitNode(MolangProgram.Node n, int mode, int relDepth) {
            switch (n.kind) {
                case MolangProgram.K_LITERAL -> {
                    chargeStep();
                    if (mode == MODE_NUM) {
                        emitRaw(OP_PUSH_NUM, addDouble(n.num), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_PUSH_NUM_AS_VAL, addDouble(n.num), 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_TEXT -> {
                    chargeStep();
                    if (mode == MODE_NUM) {
                        emitRaw(OP_PUSH_NUM, addDouble(1.0), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_PUSH_VAL, addVal(n.seed), 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_VAR_SIMPLE -> {
                    chargeStep();
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_VAR_NUM, varRef(n.s1), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_VAR_VAL, varRef(n.s1), 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_VAR_2 -> {
                    chargeStep();
                    int packed = (varRef(n.s2) << 16) | varRef(n.s1);
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_VAR2_NUM, packed, addStr(n.s3));
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_VAR2_VAL, packed, addStr(n.s3));
                        pushO(1);
                    }
                }
                case MolangProgram.K_TEMP_SIMPLE -> {
                    if (!useFlatTemps) { emitFallback(n, mode, relDepth); return; }
                    chargeStep();
                    int slot = tempSlot(n.s1);
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_TEMP_NUM, slot, 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_TEMP_VAL, slot, 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_TEMP_2 -> {
                    if (!useFlatTemps) { emitFallback(n, mode, relDepth); return; }
                    chargeStep();
                    int packed = (tempSlot(n.s2) << 16) | tempSlot(n.s1);
                    int childIdx = addStr(n.s3);
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_TEMP2_NUM, packed, childIdx);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_TEMP2_VAL, packed, childIdx);
                        pushO(1);
                    }
                }
                case MolangProgram.K_QUERY -> {
                    chargeStep();
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_QUERY_NUM, addStr(n.s1), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_QUERY_VAL, addStr(n.s1), 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_BOUND -> {
                    chargeStep();
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_BOUND_NUM, addStr(n.s1), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_BOUND_VAL, addStr(n.s1), 0);
                        pushO(1);
                    }
                }
                case MolangProgram.K_CTX_SIMPLE -> {
                    chargeStep();
                    if (mode != MODE_VOID) {
                        emitRaw(OP_LOAD_CTX_SIMPLE_VAL, addStr(n.s1), 0);
                        pushO(1);
                        if (mode == MODE_NUM) {
                            emitRaw(OP_VAL_TO_NUM, 0, 0);
                            curOStack--;
                            pushD(1);
                        }
                    }
                }
                case MolangProgram.K_CTX_2 -> {
                    chargeStep();
                    if (mode != MODE_VOID) {
                        emitRaw(OP_LOAD_CTX_2_VAL, addStr3(n.s1, n.s2, n.s3), 0);
                        pushO(1);
                        if (mode == MODE_NUM) {
                            emitRaw(OP_VAL_TO_NUM, 0, 0);
                            curOStack--;
                            pushD(1);
                        }
                    }
                }
                case MolangProgram.K_ARG -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    if (mode == MODE_NUM) {
                        emitRaw(OP_LOAD_ARG_NUM, 0, 0);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_LOAD_ARG_VAL, 0, 0);
                        curDStack--;
                        pushO(1);
                    } else {
                        emitRaw(OP_POP_NUM, 0, 0);
                        curDStack--;
                    }
                }
                case MolangProgram.K_ADD, MolangProgram.K_SUB, MolangProgram.K_MUL,
                        MolangProgram.K_DIV, MolangProgram.K_MOD -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitNode(n.b, MODE_NUM, relDepth + 1);
                    byte op = switch (n.kind) {
                        case MolangProgram.K_ADD -> OP_ADD;
                        case MolangProgram.K_SUB -> OP_SUB;
                        case MolangProgram.K_MUL -> OP_MUL;
                        case MolangProgram.K_DIV -> OP_DIV;
                        default -> OP_MOD;
                    };
                    emitRaw(op, 0, 0);
                    curDStack--;
                    convertFromNum(mode);
                }
                case MolangProgram.K_NEG -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitRaw(OP_NEG, 0, 0);
                    convertFromNum(mode);
                }
                case MolangProgram.K_POS -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitRaw(OP_FINITE, 0, 0);
                    convertFromNum(mode);
                }
                case MolangProgram.K_LT, MolangProgram.K_LE, MolangProgram.K_GT, MolangProgram.K_GE -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitNode(n.b, MODE_NUM, relDepth + 1);
                    byte op = switch (n.kind) {
                        case MolangProgram.K_LT -> OP_LT_NUM;
                        case MolangProgram.K_LE -> OP_LE_NUM;
                        case MolangProgram.K_GT -> OP_GT_NUM;
                        default -> OP_GE_NUM;
                    };
                    emitRaw(op, 0, 0);
                    curDStack--;
                    if (mode == MODE_VAL) {
                        emitRaw(OP_BOOL_NUM_TO_VAL, 0, 0);
                        curDStack--;
                        pushO(1);
                    } else if (mode == MODE_VOID) {
                        emitRaw(OP_POP_NUM, 0, 0);
                        curDStack--;
                    }
                }
                case MolangProgram.K_EQ, MolangProgram.K_NE -> {
                    chargeStep();
                    if (n.a.alwaysNumeric || n.b.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        emitNode(n.b, MODE_NUM, relDepth + 1);
                        emitRaw(n.kind == MolangProgram.K_EQ ? OP_EQ_NUM : OP_NE_NUM, 0, 0);
                        curDStack--;
                        if (mode == MODE_VAL) {
                            emitRaw(OP_BOOL_NUM_TO_VAL, 0, 0);
                            curDStack--;
                            pushO(1);
                        } else if (mode == MODE_VOID) {
                            emitRaw(OP_POP_NUM, 0, 0);
                            curDStack--;
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        emitNode(n.b, MODE_VAL, relDepth + 1);
                        if (mode == MODE_VAL) {
                            emitRaw(n.kind == MolangProgram.K_EQ ? OP_EQ_VAL : OP_NE_VAL, 1, 0);
                            curOStack--;
                        } else {
                            emitRaw(n.kind == MolangProgram.K_EQ ? OP_EQ_VAL : OP_NE_VAL, 0, 0);
                            curOStack -= 2;
                            pushD(1);
                            if (mode == MODE_VOID) {
                                emitRaw(OP_POP_NUM, 0, 0);
                                curDStack--;
                            }
                        }
                    }
                }
                case MolangProgram.K_NOT -> {
                    chargeStep();
                    if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        emitRaw(OP_NOT_NUM, 0, 0);
                        if (mode == MODE_VAL) {
                            emitRaw(OP_BOOL_NUM_TO_VAL, 0, 0);
                            curDStack--;
                            pushO(1);
                        } else if (mode == MODE_VOID) {
                            emitRaw(OP_POP_NUM, 0, 0);
                            curDStack--;
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        if (mode == MODE_VAL) {
                            emitRaw(OP_NOT_VAL, 1, 0);
                        } else {
                            emitRaw(OP_NOT_VAL, 0, 0);
                            curOStack--;
                            pushD(1);
                            if (mode == MODE_VOID) {
                                emitRaw(OP_POP_NUM, 0, 0);
                                curDStack--;
                            }
                        }
                    }
                }
                case MolangProgram.K_AND -> {
                    chargeStep();
                    emitLogical(n, true, mode, relDepth);
                }
                case MolangProgram.K_OR -> {
                    chargeStep();
                    emitLogical(n, false, mode, relDepth);
                }
                case MolangProgram.K_COALESCE -> {
                    chargeStep();
                    emitNode(n.a, MODE_VAL, relDepth + 1);
                    closeBlock();
                    int jNotMissing = emitRaw(OP_J_NOT_MISSING, 0, 0);
                    emitRaw(OP_POP_VAL, 0, 0);
                    curOStack--;
                    emitNode(n.b, MODE_VAL, relDepth + 1);
                    closeBlock();
                    opA[jNotMissing] = size;
                    if (mode == MODE_NUM) {
                        emitRaw(OP_VAL_TO_NUM, 0, 0);
                        curOStack--;
                        pushD(1);
                    } else if (mode == MODE_VOID) {
                        emitRaw(OP_POP_VAL, 0, 0);
                        curOStack--;
                    }
                }
                case MolangProgram.K_TERNARY -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    closeBlock();
                    int jz = emitRaw(OP_JZ_NUM, 0, 0);
                    curDStack--;
                    emitNode(n.b, mode, relDepth + 1);
                    closeBlock();
                    int jmpEnd = emitRaw(OP_JMP, 0, 0);
                    opA[jz] = size;
                    if (mode == MODE_NUM) curDStack--;
                    else if (mode == MODE_VAL) curOStack--;
                    if (n.c != null) {
                        emitNode(n.c, mode, relDepth + 1);
                    } else if (mode == MODE_NUM) {
                        emitRaw(OP_PUSH_NUM, addDouble(0.0), 0);
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_PUSH_MISSING, 0, 0);
                        pushO(1);
                    }
                    closeBlock();
                    opA[jmpEnd] = size;
                }
                case MolangProgram.K_MATH1 -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitRaw(OP_MATH1, n.mathOp, 0);
                    convertFromNum(mode);
                }
                case MolangProgram.K_MATH2 -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitNode(n.b, MODE_NUM, relDepth + 1);
                    if (n.mathOp >= M2_RANDOM) closeBlock();
                    emitRaw(OP_MATH2, n.mathOp, 0);
                    curDStack--;
                    convertFromNum(mode);
                }
                case MolangProgram.K_MATH3 -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    emitNode(n.b, MODE_NUM, relDepth + 1);
                    emitNode(n.c, MODE_NUM, relDepth + 1);
                    if (n.mathOp >= M3_ROLL) closeBlock();
                    emitRaw(OP_MATH3, n.mathOp, 0);
                    curDStack -= 2;
                    convertFromNum(mode);
                }
                case MolangProgram.K_ASSIGN_VAR_SIMPLE -> {
                    chargeStep();
                    int vIdx = varRef(n.s1);
                    if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_VAR_NUM, vIdx, 0);
                            curDStack--;
                        } else {
                            emitRaw(OP_STORE_VAR_NUM, vIdx, 1);
                            convertFromNum(mode);
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_VAR_VAL, vIdx, 0);
                            curOStack--;
                        } else {
                            emitRaw(OP_STORE_VAR_VAL, vIdx, 1);
                            if (mode == MODE_NUM) {
                                emitRaw(OP_VAL_TO_NUM, 0, 0);
                                curOStack--;
                                pushD(1);
                            }
                        }
                    }
                }
                case MolangProgram.K_ASSIGN_VAR_2 -> {
                    chargeStep();
                    int packed = (varRef(n.s2) << 16) | varRef(n.s1);
                    int childIdx = addStr(n.s3);
                    if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_VAR2_NUM, packed, childIdx << 1);
                            curDStack--;
                        } else {
                            emitRaw(OP_STORE_VAR2_NUM, packed, (childIdx << 1) | 1);
                            convertFromNum(mode);
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_VAR2_VAL, packed, childIdx << 1);
                            curOStack--;
                        } else {
                            emitRaw(OP_STORE_VAR2_VAL, packed, (childIdx << 1) | 1);
                            if (mode == MODE_NUM) {
                                emitRaw(OP_VAL_TO_NUM, 0, 0);
                                curOStack--;
                                pushD(1);
                            }
                        }
                    }
                }
                case MolangProgram.K_ASSIGN_TEMP_SIMPLE -> {
                    batchStmtTouchedTemps = true;
                    if (!useFlatTemps) { emitFallback(n, mode, relDepth); return; }
                    chargeStep();
                    int slot = tempSlot(n.s1);
                    if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_TEMP_NUM, slot, 0);
                            curDStack--;
                        } else {
                            emitRaw(OP_STORE_TEMP_NUM, slot, 1);
                            convertFromNum(mode);
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_TEMP_VAL, slot, 0);
                            curOStack--;
                        } else {
                            emitRaw(OP_STORE_TEMP_VAL, slot, 1);
                            if (mode == MODE_NUM) {
                                emitRaw(OP_VAL_TO_NUM, 0, 0);
                                curOStack--;
                                pushD(1);
                            }
                        }
                    }
                }
                case MolangProgram.K_ASSIGN_TEMP_2 -> {
                    batchStmtTouchedTemps = true;
                    if (!useFlatTemps) { emitFallback(n, mode, relDepth); return; }
                    chargeStep();
                    int packed = (tempSlot(n.s2) << 16) | tempSlot(n.s1);
                    int childIdx = addStr(n.s3);
                    if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_TEMP2_NUM, packed, childIdx << 1);
                            curDStack--;
                        } else {
                            emitRaw(OP_STORE_TEMP2_NUM, packed, (childIdx << 1) | 1);
                            convertFromNum(mode);
                        }
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        closeBlock();
                        if (mode == MODE_VOID) {
                            emitRaw(OP_STORE_TEMP2_VAL, packed, childIdx << 1);
                            curOStack--;
                        } else {
                            emitRaw(OP_STORE_TEMP2_VAL, packed, (childIdx << 1) | 1);
                            if (mode == MODE_NUM) {
                                emitRaw(OP_VAL_TO_NUM, 0, 0);
                                curOStack--;
                                pushD(1);
                            }
                        }
                    }
                }
                case MolangProgram.K_ASSIGN_CTX_SIMPLE -> {
                    chargeStep();
                    int sIdx = addStr(n.s1);
                    emitNode(n.a, MODE_VAL, relDepth + 1);
                    closeBlock();
                    if (mode == MODE_VOID) {
                        emitRaw(OP_STORE_CTX_SIMPLE_VAL, sIdx, 0);
                        curOStack--;
                    } else {
                        emitRaw(OP_STORE_CTX_SIMPLE_VAL, sIdx, 1);
                        if (mode == MODE_NUM) {
                            emitRaw(OP_VAL_TO_NUM, 0, 0);
                            curOStack--;
                            pushD(1);
                        }
                    }
                }
                case MolangProgram.K_ASSIGN_CTX_2 -> {
                    chargeStep();
                    int sIdx = addStr3(n.s1, n.s2, n.s3);
                    emitNode(n.a, MODE_VAL, relDepth + 1);
                    closeBlock();
                    if (mode == MODE_VOID) {
                        emitRaw(OP_STORE_CTX_2_VAL, sIdx, 0);
                        curOStack--;
                    } else {
                        emitRaw(OP_STORE_CTX_2_VAL, sIdx, 1);
                        if (mode == MODE_NUM) {
                            emitRaw(OP_VAL_TO_NUM, 0, 0);
                            curOStack--;
                            pushD(1);
                        }
                    }
                }
                case MolangProgram.K_FIELD -> {
                    chargeStep();
                    emitNode(n.a, MODE_VAL, relDepth + 1);
                    if (mode == MODE_NUM) {
                        emitRaw(OP_FIELD_NUM, addStr(n.s1), 0);
                        curOStack--;
                        pushD(1);
                    } else if (mode == MODE_VAL) {
                        emitRaw(OP_FIELD_VAL, addStr(n.s1), 0);
                    } else {
                        emitRaw(OP_POP_VAL, 0, 0);
                        curOStack--;
                    }
                }
                case MolangProgram.K_SEQ -> {
                    chargeStep();
                    MolangProgram.Node[] stmts = n.children;
                    if (stmts.length == 0) {
                        if (mode == MODE_NUM) {
                            emitRaw(OP_PUSH_NUM, addDouble(n.seed.number()), 0);
                            pushD(1);
                        } else if (mode == MODE_VAL) {
                            if (n.seed == MolangValue.Missing.INSTANCE) emitRaw(OP_PUSH_MISSING, 0, 0);
                            else emitRaw(OP_PUSH_VAL, addVal(n.seed), 0);
                            pushO(1);
                        }
                        return;
                    }
                    for (int i = 0; i < stmts.length - 1; i++) {
                        emitNode(stmts[i], MODE_VOID, relDepth + 1);
                    }
                    emitNode(stmts[stmts.length - 1], mode, relDepth + 1);
                }
                case MolangProgram.K_RETURN -> {
                    chargeStep();
                    if (batchMode) {
                        emitNode(n.a, MODE_VOID, relDepth + 1);
                        closeBlock();
                        batchReturnPatches.add(emitRaw(OP_BATCH_NEXT, 0, 0));
                    } else if (n.a.alwaysNumeric) {
                        emitNode(n.a, MODE_NUM, relDepth + 1);
                        closeBlock();
                        emitRaw(OP_RETURN_NUM, 0, 0);
                        curDStack--;
                    } else {
                        emitNode(n.a, MODE_VAL, relDepth + 1);
                        closeBlock();
                        emitRaw(OP_RETURN_VAL, 0, 0);
                        curOStack--;
                    }
                    // Keep abstract stack depth balanced for any unreachable code after return
                    if (mode == MODE_NUM) pushD(1);
                    else if (mode == MODE_VAL) pushO(1);
                }
                case MolangProgram.K_LOOP -> {
                    chargeStep();
                    emitNode(n.a, MODE_NUM, relDepth + 1);
                    closeBlock();
                    int initPc = emitRaw(OP_LOOP_INIT, 0, mode);
                    curDStack--;
                    if (mode == MODE_NUM) pushD(1);
                    else if (mode == MODE_VAL) pushO(1);
                    int headPc = size;
                    int nextPc = emitRaw(OP_LOOP_NEXT, 0, mode);
                    if (mode == MODE_NUM) curDStack--;
                    else if (mode == MODE_VAL) curOStack--;
                    LoopFrame frame = new LoopFrame(loops.size() + 1, mode, curDStack, curOStack, headPc);
                    loops.add(frame);
                    emitNode(n.b, mode, relDepth + 1);
                    closeBlock();
                    emitRaw(OP_JMP, headPc, 0);
                    int afterPc = size;
                    opA[initPc] = afterPc;
                    opA[nextPc] = afterPc;
                    for (int bp : frame.breakPatches) opA[bp] = afterPc;
                    loops.remove(loops.size() - 1);
                }
                case MolangProgram.K_BREAK -> {
                    chargeStep();
                    closeBlock();
                    LoopFrame lf = loops.get(loops.size() - 1);
                    int packed = (lf.mode << 24) | ((lf.loopDepth & 0xFF) << 16) | ((lf.baseDp & 0xFF) << 8) | (lf.baseOp & 0xFF);
                    int bp = emitRaw(OP_LOOP_BREAK, 0, packed);
                    lf.breakPatches.add(bp);
                    if (mode == MODE_NUM) pushD(1);
                    else if (mode == MODE_VAL) pushO(1);
                }
                case MolangProgram.K_CONTINUE -> {
                    chargeStep();
                    closeBlock();
                    LoopFrame lf = loops.get(loops.size() - 1);
                    int packed = (lf.mode << 24) | ((lf.baseDp & 0xFF) << 8) | (lf.baseOp & 0xFF);
                    emitRaw(OP_LOOP_CONTINUE, lf.continueTarget, packed);
                    if (mode == MODE_NUM) pushD(1);
                    else if (mode == MODE_VAL) pushO(1);
                }
                case MolangProgram.K_CALL_FN -> {
                    chargeStep();
                    int fnIdx = fnRef(n.s1);
                    int guardPc = -1;
                    if (n.flag) {
                        closeBlock();
                        guardPc = emitRaw(OP_FN_GUARD, fnIdx, mode << 24);
                    }
                    MolangProgram.Node[] args = n.children;
                    for (MolangProgram.Node arg : args) {
                        emitNode(arg, MODE_VAL, relDepth + 1);
                    }
                    closeBlock();
                    int packed = ((relDepth + 1) << 10) | ((n.flag ? 1 : 0) << 9) | (mode << 7) | args.length;
                    emitRaw(OP_CALL_FN, fnIdx, packed);
                    curOStack -= args.length;
                    if (mode == MODE_VAL) pushO(1);
                    else if (mode == MODE_NUM) pushD(1);
                    if (guardPc >= 0) {
                        opB[guardPc] = (mode << 24) | size;
                    }
                }
                case MolangProgram.K_CALL_QUERY -> emitQueryCall(n, mode, relDepth);
                default -> emitFallback(n, mode, relDepth);
            }
        }

        private void emitQueryCall(MolangProgram.Node n, int mode, int relDepth) {
            String binding = n.s1;
            MolangProgram.Node[] args = n.children;
            if ((binding.equals("query.position") || binding.equals("query.position_delta")) && args.length == 1) {
                chargeStep();
                emitNode(args[0], MODE_NUM, relDepth + 1);
                closeBlock();
                emitRaw(OP_Q_POS, addStr(binding), mode);
                curDStack--;
                if (mode == MODE_NUM) pushD(1);
                else if (mode == MODE_VAL) pushO(1);
                return;
            }
            if ((binding.equals("ysm.first_order") || binding.equals("ysm.second_order"))
                    && args.length >= 2 && args[0].kind == MolangProgram.K_TEXT) {
                String key = ((MolangValue.TextValue) args[0].seed).value();
                if (!key.isEmpty()) {
                    int used = Math.min(args.length, binding.equals("ysm.first_order") ? 3 : 5);
                    chargeStep();
                    chargeStep(); // arg[0] literal key charges 1 step in the AST!
                    for (int i = 1; i < used; i++) {
                        emitNode(args[i], MODE_NUM, relDepth + 1);
                    }
                    closeBlock();
                    byte op = binding.equals("ysm.first_order") ? OP_PHYSICS1 : OP_PHYSICS2;
                    emitRaw(op, addStr(key), (mode << 4) | used);
                    curDStack -= (used - 1);
                    if (mode == MODE_NUM) pushD(1);
                    else if (mode == MODE_VAL) pushO(1);
                    return;
                }
            }
            if (MolangContext.isSuppressibleCall(binding)
                    || binding.equals("ysm.first_order") || binding.equals("ysm.second_order")) {
                emitFallback(n, mode, relDepth);
                return;
            }
            chargeStep();
            for (MolangProgram.Node arg : args) {
                emitNode(arg, MODE_VAL, relDepth + 1);
            }
            closeBlock();
            int packed = ((relDepth + 1) << 9) | (mode << 7) | args.length;
            emitRaw(OP_CALL_QUERY, addStr(binding), packed);
            curOStack -= args.length;
            if (mode == MODE_VAL) pushO(1);
            else if (mode == MODE_NUM) pushD(1);
        }

        private void emitLogical(MolangProgram.Node n, boolean isAnd, int mode, int relDepth) {
            if (n.a.alwaysNumeric) {
                emitNode(n.a, MODE_NUM, relDepth + 1);
                closeBlock();
                int jShort = emitRaw(isAnd ? OP_JZ_NUM : OP_JNZ_NUM, 0, 0);
                curDStack--;
                emitLogicalRhs(n.b, mode, relDepth);
                closeBlock();
                int jEnd = emitRaw(OP_JMP, 0, 0);
                opA[jShort] = size;
                if (mode == MODE_NUM) curDStack--;
                else if (mode == MODE_VAL) curOStack--;
                emitBoolConst(isAnd ? false : true, mode);
                closeBlock();
                opA[jEnd] = size;
            } else {
                emitNode(n.a, MODE_VAL, relDepth + 1);
                closeBlock();
                int jShort = emitRaw(isAnd ? OP_JZ_VAL : OP_JNZ_VAL, 0, 0);
                curOStack--;
                emitLogicalRhs(n.b, mode, relDepth);
                closeBlock();
                int jEnd = emitRaw(OP_JMP, 0, 0);
                opA[jShort] = size;
                if (mode == MODE_NUM) curDStack--;
                else if (mode == MODE_VAL) curOStack--;
                emitBoolConst(isAnd ? false : true, mode);
                closeBlock();
                opA[jEnd] = size;
            }
        }

        private void emitLogicalRhs(MolangProgram.Node rhs, int mode, int relDepth) {
            if (rhs.alwaysNumeric) {
                emitNode(rhs, MODE_NUM, relDepth + 1);
                if (mode == MODE_NUM) {
                    // Normalize to 0.0 / 1.0
                    emitRaw(OP_NOT_NUM, 0, 0);
                    emitRaw(OP_NOT_NUM, 0, 0);
                } else if (mode == MODE_VAL) {
                    emitRaw(OP_BOOL_NUM_TO_VAL, 0, 0);
                    curDStack--;
                    pushO(1);
                } else {
                    emitRaw(OP_POP_NUM, 0, 0);
                    curDStack--;
                }
            } else {
                emitNode(rhs, MODE_VAL, relDepth + 1);
                if (mode == MODE_VAL) {
                    emitRaw(OP_BOOL_VAL, 0, 0);
                } else if (mode == MODE_NUM) {
                    emitRaw(OP_BOOL_VAL, 0, 0);
                    emitRaw(OP_VAL_TO_NUM, 0, 0);
                    curOStack--;
                    pushD(1);
                } else {
                    emitRaw(OP_POP_VAL, 0, 0);
                    curOStack--;
                }
            }
        }

        private void emitBoolConst(boolean val, int mode) {
            if (mode == MODE_NUM) {
                emitRaw(OP_PUSH_NUM, addDouble(val ? 1.0 : 0.0), 0);
                pushD(1);
            } else if (mode == MODE_VAL) {
                emitRaw(OP_PUSH_VAL, addVal(MolangValue.bool(val)), 0);
                pushO(1);
            }
        }

        private void convertFromNum(int mode) {
            if (mode == MODE_VAL) {
                emitRaw(OP_NUM_TO_VAL, 0, 0);
                curDStack--;
                pushO(1);
            } else if (mode == MODE_VOID) {
                emitRaw(OP_POP_NUM, 0, 0);
                curDStack--;
            }
        }

        private void emitFallback(MolangProgram.Node n, int mode, int relDepth) {
            closeBlock();
            int idx = addFallback(n);
            if (mode == MODE_NUM) {
                emitRaw(OP_FALLBACK_NUM, idx, relDepth);
                pushD(1);
            } else if (mode == MODE_VAL) {
                emitRaw(OP_FALLBACK_VAL, idx, relDepth);
                pushO(1);
            } else {
                emitRaw(OP_FALLBACK_VOID, idx, relDepth);
            }
        }

        MolangBytecode finish() {
            double[] dArr = new double[dConsts.size()];
            for (int i = 0; i < dArr.length; i++) dArr[i] = dConsts.get(i);
            MolangValue[] vArr = vConsts.toArray(MolangValue[]::new);
            String[] sArr = strs.toArray(String[]::new);
            String[] vnArr = varNames.toArray(String[]::new);
            int[] vhArr = new int[varHashes.size()];
            for (int i = 0; i < vhArr.length; i++) vhArr[i] = varHashes.get(i);
            String[] fnArr = fnNames.toArray(String[]::new);
            MolangProgram.Node[] fArr = fallbacks.toArray(MolangProgram.Node[]::new);

            int slotCount = useFlatTemps ? tempSlots.size() : 0;
            int[][] kids = null;
            if (useFlatTemps && !parentToChildren.isEmpty()) {
                kids = new int[slotCount][];
                for (var entry : parentToChildren.entrySet()) {
                    List<Integer> list = entry.getValue();
                    int[] arr = new int[list.size()];
                    for (int i = 0; i < arr.length; i++) arr[i] = list.get(i);
                    kids[entry.getKey()] = arr;
                }
            }
            return new MolangBytecode(
                    Arrays.copyOf(ops, size), Arrays.copyOf(opA, size), Arrays.copyOf(opB, size),
                    dArr, vArr, sArr, vnArr, vhArr, fnArr, fArr,
                    maxTreeDepth, maxDStack, maxOStack, slotCount, useFlatTemps, kids);
        }
    }
}
