package dev.spm.core.format.figura;

import dev.spm.core.lua.LuaException;
import dev.spm.core.lua.LuaFunction;
import dev.spm.core.lua.LuaTable;
import dev.spm.core.lua.LuaUserdata;
import dev.spm.core.lua.LuaValue;
import dev.spm.core.lua.LuaValues;
import dev.spm.core.lua.LuaVm;
import java.util.Arrays;
import java.util.Locale;

/** Figura-compatible {@code vec}, {@code vectors}, and {@code matrices} (2x2 / 3x3 / 4x4) Lua bindings. */
final class FiguraVectorApi {
    static final class Vec {
        double x, y, z, w;
        final int dims;

        Vec(int dims, double x, double y, double z, double w) {
            this.dims = dims;
            this.x = x;
            this.y = y;
            this.z = z;
            this.w = w;
        }

        Vec copy() { return new Vec(dims, x, y, z, w); }

        double getComp(int idx) {
            return switch (idx) {
                case 0 -> x;
                case 1 -> y;
                case 2 -> z;
                default -> w;
            };
        }

        void setComp(int idx, double v) {
            switch (idx) {
                case 0 -> x = v;
                case 1 -> y = v;
                case 2 -> z = v;
                case 3 -> w = v;
                default -> {}
            }
        }
    }

    /** Column-major square matrix supporting 2x2, 3x3, and 4x4 layouts. */
    static final class Mat {
        final int size;
        final double[] m;

        Mat(int size) {
            this.size = size;
            this.m = new double[size * size];
            reset();
        }

        void reset() {
            Arrays.fill(m, 0.0);
            for (int i = 0; i < size; i++) m[i * size + i] = 1.0;
        }

        Mat copy() {
            Mat c = new Mat(size);
            System.arraycopy(m, 0, c.m, 0, m.length);
            return c;
        }

        void setFrom(Mat other) {
            if (other.size != size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix dimension mismatch");
            System.arraycopy(other.m, 0, m, 0, m.length);
        }

        /** In-place left-multiply: {@code this = other * this} (Figura Mat.multiply) or right-multiply. */
        void mulRight(Mat o) {
            if (o.size != size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix dimension mismatch");
            double[] r = new double[size * size];
            for (int c = 0; c < size; c++) {
                for (int row = 0; row < size; row++) {
                    double s = 0.0;
                    for (int k = 0; k < size; k++) s += m[k * size + row] * o.m[c * size + k];
                    r[c * size + row] = s;
                }
            }
            System.arraycopy(r, 0, m, 0, m.length);
        }

        void mulLeft(Mat o) {
            if (o.size != size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix dimension mismatch");
            double[] r = new double[size * size];
            for (int c = 0; c < size; c++) {
                for (int row = 0; row < size; row++) {
                    double s = 0.0;
                    for (int k = 0; k < size; k++) s += o.m[k * size + row] * m[c * size + k];
                    r[c * size + row] = s;
                }
            }
            System.arraycopy(r, 0, m, 0, m.length);
        }

        void transposeInPlace() {
            for (int c = 0; c < size; c++) {
                for (int r = c + 1; r < size; r++) {
                    double tmp = m[c * size + r];
                    m[c * size + r] = m[r * size + c];
                    m[r * size + c] = tmp;
                }
            }
        }

        double determinant() {
            if (size == 2) {
                return m[0] * m[3] - m[2] * m[1];
            }
            if (size == 3) {
                double a = m[0], b = m[3], c = m[6];
                double d = m[1], e = m[4], f = m[7];
                double g = m[2], h = m[5], i = m[8];
                return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
            }
            // 4x4 cofactor expansion along row 0
            double det = 0.0;
            for (int col = 0; col < 4; col++) {
                double sign = (col % 2 == 0) ? 1.0 : -1.0;
                det += sign * m[col * 4] * minor3(0, col);
            }
            return det;
        }

        private double minor3(int skipRow, int skipCol) {
            double[] sub = new double[9];
            int idx = 0;
            for (int c = 0; c < 4; c++) {
                if (c == skipCol) continue;
                for (int r = 0; r < 4; r++) {
                    if (r == skipRow) continue;
                    sub[idx++] = m[c * 4 + r];
                }
            }
            double a = sub[0], b = sub[3], c = sub[6];
            double d = sub[1], e = sub[4], f = sub[7];
            double g = sub[2], h = sub[5], i = sub[8];
            return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        }

        void invertInPlace() {
            double det = determinant();
            if (Math.abs(det) < 1e-12 || !Double.isFinite(det)) {
                throw new LuaException(LuaException.Reason.RUNTIME, "matrix is singular and cannot be inverted");
            }
            double[] inv = new double[size * size];
            if (size == 2) {
                inv[0] = m[3] / det; inv[1] = -m[1] / det;
                inv[2] = -m[2] / det; inv[3] = m[0] / det;
            } else if (size == 3) {
                double a = m[0], b = m[3], c = m[6];
                double d = m[1], e = m[4], f = m[7];
                double g = m[2], h = m[5], i = m[8];
                inv[0] = (e * i - f * h) / det; inv[3] = (c * h - b * i) / det; inv[6] = (b * f - c * e) / det;
                inv[1] = (f * g - d * i) / det; inv[4] = (a * i - c * g) / det; inv[7] = (c * d - a * f) / det;
                inv[2] = (d * h - e * g) / det; inv[5] = (b * g - a * h) / det; inv[8] = (a * e - b * d) / det;
            } else {
                for (int r = 0; r < 4; r++) {
                    for (int c = 0; c < 4; c++) {
                        double sign = ((r + c) % 2 == 0) ? 1.0 : -1.0;
                        // Adjugate transpose: inv[r * 4 + c] is col=r, row=c
                        inv[r * 4 + c] = sign * minor3(r, c) / det;
                    }
                }
            }
            System.arraycopy(inv, 0, m, 0, inv.length);
        }

        Vec apply(Vec v, boolean isDir) {
            double x = v.x, y = v.y, z = v.dims >= 3 ? v.z : 0.0, w = v.dims >= 4 ? v.w : (isDir ? 0.0 : 1.0);
            if (size == 2) {
                return new Vec(2, m[0] * x + m[2] * y, m[1] * x + m[3] * y, 0, 0);
            }
            if (size == 3) {
                double zIn = v.dims == 2 ? (isDir ? 0.0 : 1.0) : z;
                double rx = m[0] * x + m[3] * y + m[6] * zIn;
                double ry = m[1] * x + m[4] * y + m[7] * zIn;
                double rz = m[2] * x + m[5] * y + m[8] * zIn;
                return v.dims == 2 ? new Vec(2, rx, ry, 0, 0) : new Vec(3, rx, ry, rz, 0);
            }
            double rx = m[0] * x + m[4] * y + m[8] * z + m[12] * w;
            double ry = m[1] * x + m[5] * y + m[9] * z + m[13] * w;
            double rz = m[2] * x + m[6] * y + m[10] * z + m[14] * w;
            double rw = m[3] * x + m[7] * y + m[11] * z + m[15] * w;
            return v.dims >= 4 ? new Vec(4, rx, ry, rz, rw) : new Vec(3, rx, ry, rz, 0);
        }

        Mat augmented() {
            if (size >= 4) return copy();
            Mat res = new Mat(size + 1);
            for (int c = 0; c < size; c++) {
                for (int r = 0; r < size; r++) {
                    res.m[c * (size + 1) + r] = m[c * size + r];
                }
            }
            return res;
        }

        Mat deaugmented() {
            if (size <= 2) return copy();
            Mat res = new Mat(size - 1);
            for (int c = 0; c < size - 1; c++) {
                for (int r = 0; r < size - 1; r++) {
                    res.m[c * (size - 1) + r] = m[c * size + r];
                }
            }
            return res;
        }
    }

    private FiguraVectorApi() {}

    static void install(LuaVm vm, LuaTable globals) {
        LuaTable vecMeta = buildVecMetatable(vm);
        LuaTable matMeta = buildMatMetatable(vm, vecMeta);

        LuaFunction vecFn = LuaFunction.nativeFn("vec", (v, a) -> LuaValues.single(newUserVec(vecMeta, a)));
        globals.rawSet("vec", vecFn);

        LuaTable vectors = new LuaTable(vm.budget());
        vectors.rawSet("vec", vecFn);
        vectors.rawSet("vec2", LuaFunction.nativeFn("vectors.vec2", (v, a) -> LuaValues.single(
                new LuaUserdata(new Vec(2, d(a, 0), d(a, 1), 0, 0), vecMeta))));
        vectors.rawSet("vec3", LuaFunction.nativeFn("vectors.vec3", (v, a) -> LuaValues.single(
                new LuaUserdata(new Vec(3, d(a, 0), d(a, 1), d(a, 2), 0), vecMeta))));
        vectors.rawSet("vec4", LuaFunction.nativeFn("vectors.vec4", (v, a) -> LuaValues.single(
                new LuaUserdata(new Vec(4, d(a, 0), d(a, 1), d(a, 2), d(a, 3)), vecMeta))));
        vectors.rawSet("hexToRGB", LuaFunction.nativeFn("vectors.hexToRGB", (v, a) -> {
            String s = LuaValues.arg(a, 0).asString().trim();
            if (s.startsWith("#")) s = s.substring(1);
            int rgb = (int) Long.parseLong(s, 16);
            double r = ((rgb >> 16) & 0xFF) / 255.0;
            double g = ((rgb >> 8) & 0xFF) / 255.0;
            double b = (rgb & 0xFF) / 255.0;
            return LuaValues.single(new LuaUserdata(new Vec(3, r, g, b, 0), vecMeta));
        }));
        vectors.rawSet("rgbToInt", LuaFunction.nativeFn("vectors.rgbToInt", (v, a) -> {
            Vec c = extractVec3(a, 0);
            int r = clampByte(c.x * 255.0), g = clampByte(c.y * 255.0), b = clampByte(c.z * 255.0);
            return LuaValues.single(LuaValue.of((double) ((r << 16) | (g << 8) | b)));
        }));
        vectors.rawSet("intToRGB", LuaFunction.nativeFn("vectors.intToRGB", (v, a) -> {
            int rgb = (int) LuaValues.arg(a, 0).asDouble();
            return LuaValues.single(new LuaUserdata(new Vec(3,
                    ((rgb >> 16) & 0xFF) / 255.0,
                    ((rgb >> 8) & 0xFF) / 255.0,
                    (rgb & 0xFF) / 255.0, 0), vecMeta));
        }));
        vectors.rawSet("rgbToHex", LuaFunction.nativeFn("vectors.rgbToHex", (v, a) -> {
            Vec c = extractVec3(a, 0);
            int r = clampByte(c.x * 255.0), g = clampByte(c.y * 255.0), b = clampByte(c.z * 255.0);
            return LuaValues.single(LuaValue.of(String.format(Locale.ROOT, "%02X%02X%02X", r, g, b)));
        }));
        vectors.rawSet("hsvToRGB", LuaFunction.nativeFn("vectors.hsvToRGB", (v, a) -> {
            Vec hsv = extractVec3(a, 0);
            double h = ((hsv.x % 1.0) + 1.0) % 1.0;
            double s = Math.max(0.0, Math.min(1.0, hsv.y));
            double val = Math.max(0.0, Math.min(1.0, hsv.z));
            double r, g, b;
            int sector = (int) Math.floor(h * 6.0);
            double f = h * 6.0 - sector;
            double p = val * (1.0 - s);
            double q = val * (1.0 - f * s);
            double t = val * (1.0 - (1.0 - f) * s);
            switch (sector % 6) {
                case 0 -> { r = val; g = t; b = p; }
                case 1 -> { r = q; g = val; b = p; }
                case 2 -> { r = p; g = val; b = t; }
                case 3 -> { r = p; g = q; b = val; }
                case 4 -> { r = t; g = p; b = val; }
                default -> { r = val; g = p; b = q; }
            }
            return LuaValues.single(new LuaUserdata(new Vec(3, r, g, b, 0), vecMeta));
        }));
        vectors.rawSet("rgbToHSV", LuaFunction.nativeFn("vectors.rgbToHSV", (v, a) -> {
            Vec rgb = extractVec3(a, 0);
            double r = rgb.x, g = rgb.y, b = rgb.z;
            double max = Math.max(r, Math.max(g, b));
            double min = Math.min(r, Math.min(g, b));
            double delta = max - min;
            double h = 0.0;
            if (delta > 1e-12) {
                if (max == r) h = (((g - b) / delta) % 6.0) / 6.0;
                else if (max == g) h = (((b - r) / delta) + 2.0) / 6.0;
                else h = (((r - g) / delta) + 4.0) / 6.0;
                if (h < 0.0) h += 1.0;
            }
            double s = max <= 1e-12 ? 0.0 : delta / max;
            return LuaValues.single(new LuaUserdata(new Vec(3, h, s, max, 0), vecMeta));
        }));
        vectors.rawSet("rotateAroundAxis", LuaFunction.nativeFn("vectors.rotateAroundAxis", (v, a) -> {
            double deg = LuaValues.arg(a, 0).asDouble();
            Vec vec = asVec(a, 1);
            Vec axis = asVec(a, 2);
            double len = Math.sqrt(axis.x * axis.x + axis.y * axis.y + axis.z * axis.z);
            if (len < 1e-12) return LuaValues.single(new LuaUserdata(vec.copy(), vecMeta));
            double kx = axis.x / len, ky = axis.y / len, kz = axis.z / len;
            double rad = Math.toRadians(deg);
            double cos = Math.cos(rad), sin = Math.sin(rad);
            double dot = kx * vec.x + ky * vec.y + kz * vec.z;
            double cx = ky * vec.z - kz * vec.y;
            double cy = kz * vec.x - kx * vec.z;
            double cz = kx * vec.y - ky * vec.x;
            double rx = vec.x * cos + cx * sin + kx * dot * (1.0 - cos);
            double ry = vec.y * cos + cy * sin + ky * dot * (1.0 - cos);
            double rz = vec.z * cos + cz * sin + kz * dot * (1.0 - cos);
            return LuaValues.single(new LuaUserdata(new Vec(3, rx, ry, rz, 0), vecMeta));
        }));
        vectors.rawSet("angleToDir", LuaFunction.nativeFn("vectors.angleToDir", (v, a) -> {
            double pitchDeg, yawDeg;
            if (a.length >= 1 && a[0] instanceof LuaUserdata ud && ud.value() instanceof Vec pv) {
                pitchDeg = pv.x;
                yawDeg = pv.y;
            } else {
                pitchDeg = d(a, 0);
                yawDeg = d(a, 1);
            }
            double p = Math.toRadians(pitchDeg);
            double y = Math.toRadians(yawDeg);
            double cp = Math.cos(p);
            double dx = -Math.sin(y) * cp;
            double dy = -Math.sin(p);
            double dz = Math.cos(y) * cp;
            return LuaValues.single(new LuaUserdata(new Vec(3, dx, dy, dz, 0), vecMeta));
        }));
        globals.rawSet("vectors", vectors);

        LuaTable matrices = new LuaTable(vm.budget());
        matrices.rawSet("mat2", LuaFunction.nativeFn("matrices.mat2", (v, a) ->
                LuaValues.single(new LuaUserdata(constructMat(2, a), matMeta))));
        matrices.rawSet("mat3", LuaFunction.nativeFn("matrices.mat3", (v, a) ->
                LuaValues.single(new LuaUserdata(constructMat(3, a), matMeta))));
        matrices.rawSet("mat4", LuaFunction.nativeFn("matrices.mat4", (v, a) ->
                LuaValues.single(new LuaUserdata(constructMat(4, a), matMeta))));
        matrices.rawSet("translate3", LuaFunction.nativeFn("matrices.translate3", (v, a) -> {
            Mat m = new Mat(3);
            Vec tr = extractVec2(a, 0);
            m.m[6] = tr.x; m.m[7] = tr.y;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("translate4", LuaFunction.nativeFn("matrices.translate4", (v, a) -> {
            Mat m = new Mat(4);
            Vec tr = extractVec3(a, 0);
            m.m[12] = tr.x; m.m[13] = tr.y; m.m[14] = tr.z;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("scale2", LuaFunction.nativeFn("matrices.scale2", (v, a) -> {
            Mat m = new Mat(2);
            Vec sc = a.length == 1 && LuaValues.arg(a, 0) instanceof LuaValue.Num n
                    ? new Vec(2, n.value(), n.value(), 0, 0) : extractVec2(a, 0);
            m.m[0] = sc.x; m.m[3] = sc.y;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("scale3", LuaFunction.nativeFn("matrices.scale3", (v, a) -> {
            Mat m = new Mat(3);
            Vec sc = a.length == 1 && LuaValues.arg(a, 0) instanceof LuaValue.Num n
                    ? new Vec(3, n.value(), n.value(), n.value(), 0) : extractVec3(a, 0);
            m.m[0] = sc.x; m.m[4] = sc.y; m.m[8] = sc.z;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("scale4", LuaFunction.nativeFn("matrices.scale4", (v, a) -> {
            Mat m = new Mat(4);
            Vec sc = a.length == 1 && LuaValues.arg(a, 0) instanceof LuaValue.Num n
                    ? new Vec(3, n.value(), n.value(), n.value(), 0) : extractVec3(a, 0);
            m.m[0] = sc.x; m.m[5] = sc.y; m.m[10] = sc.z;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("rotation2", LuaFunction.nativeFn("matrices.rotation2", (v, a) -> {
            Mat m = new Mat(2);
            double rad = Math.toRadians(d(a, 0));
            double c = Math.cos(rad), s = Math.sin(rad);
            m.m[0] = c; m.m[1] = s; m.m[2] = -s; m.m[3] = c;
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("xRotation3", LuaFunction.nativeFn("matrices.xRotation3", (v, a) ->
                LuaValues.single(new LuaUserdata(rotX(3, d(a, 0)), matMeta))));
        matrices.rawSet("yRotation3", LuaFunction.nativeFn("matrices.yRotation3", (v, a) ->
                LuaValues.single(new LuaUserdata(rotY(3, d(a, 0)), matMeta))));
        matrices.rawSet("zRotation3", LuaFunction.nativeFn("matrices.zRotation3", (v, a) ->
                LuaValues.single(new LuaUserdata(rotZ(3, d(a, 0)), matMeta))));
        matrices.rawSet("rotation3", LuaFunction.nativeFn("matrices.rotation3", (v, a) -> {
            Vec r = extractVec3(a, 0);
            return LuaValues.single(new LuaUserdata(eulerZYX(3, r.x, r.y, r.z), matMeta));
        }));
        matrices.rawSet("xRotation4", LuaFunction.nativeFn("matrices.xRotation4", (v, a) ->
                LuaValues.single(new LuaUserdata(rotX(4, d(a, 0)), matMeta))));
        matrices.rawSet("yRotation4", LuaFunction.nativeFn("matrices.yRotation4", (v, a) ->
                LuaValues.single(new LuaUserdata(rotY(4, d(a, 0)), matMeta))));
        matrices.rawSet("zRotation4", LuaFunction.nativeFn("matrices.zRotation4", (v, a) ->
                LuaValues.single(new LuaUserdata(rotZ(4, d(a, 0)), matMeta))));
        matrices.rawSet("rotation4", LuaFunction.nativeFn("matrices.rotation4", (v, a) -> {
            Vec r = extractVec3(a, 0);
            return LuaValues.single(new LuaUserdata(eulerZYX(4, r.x, r.y, r.z), matMeta));
        }));
        matrices.rawSet("composeEulerXYZ", LuaFunction.nativeFn("matrices.composeEulerXYZ", (v, a) -> {
            Vec r = extractVec3(a, 0);
            Mat m = rotZ(4, r.z);
            m.mulRight(rotY(4, r.y));
            m.mulRight(rotX(4, r.x));
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("compose4", LuaFunction.nativeFn("matrices.compose4", (v, a) -> {
            Vec pos = a.length >= 1 && a[0] != LuaValue.NIL ? extractVec3(a, 0) : new Vec(3, 0, 0, 0, 0);
            Mat rot;
            if (a.length >= 2 && a[1] instanceof LuaUserdata ud && ud.value() instanceof Vec rv && rv.dims == 4) {
                rot = fromQuaternion4(rv.x, rv.y, rv.z, rv.w);
            } else if (a.length >= 2 && a[1] != LuaValue.NIL) {
                Vec rv = extractVec3(a, 1);
                rot = eulerZYX(4, rv.x, rv.y, rv.z);
            } else {
                rot = new Mat(4);
            }
            Vec sc = a.length >= 3 && a[2] != LuaValue.NIL
                    ? (a[2] instanceof LuaValue.Num n ? new Vec(3, n.value(), n.value(), n.value(), 0) : extractVec3(a, 2))
                    : new Vec(3, 1, 1, 1, 0);
            Mat m = new Mat(4);
            m.m[12] = pos.x; m.m[13] = pos.y; m.m[14] = pos.z;
            m.mulRight(rot);
            Mat s = new Mat(4); s.m[0] = sc.x; s.m[5] = sc.y; s.m[10] = sc.z;
            m.mulRight(s);
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        matrices.rawSet("sample4", LuaFunction.nativeFn("matrices.sample4", (v, a) -> {
            // sample4(keyframesTable, time): interpolates {time -> {pos=vec3, rot=vec3, scale=vec3}} or list of {time, pos, rot, scale}
            LuaTable keys = LuaValues.arg(a, 0).asTable();
            double time = d(a, 1);
            int n = keys.rawLen();
            if (n <= 0) return LuaValues.single(new LuaUserdata(new Mat(4), matMeta));
            LuaTable left = null, right = null;
            double lt = Double.NEGATIVE_INFINITY, rt = Double.POSITIVE_INFINITY;
            for (int i = 1; i <= n; i++) {
                v.budget().step();
                LuaValue elem = keys.rawGet(i);
                if (!(elem instanceof LuaTable kt)) continue;
                LuaValue tv = kt.rawGet("time");
                double ktTime = tv == LuaValue.NIL ? kt.rawGet(1).asDouble() : tv.asDouble();
                if (ktTime <= time && ktTime >= lt) { lt = ktTime; left = kt; }
                if (ktTime >= time && ktTime <= rt) { rt = ktTime; right = kt; }
            }
            if (left == null) left = right;
            if (right == null) right = left;
            if (left == null) return LuaValues.single(new LuaUserdata(new Mat(4), matMeta));
            double alpha = (right == left || rt == lt) ? 0.0 : (time - lt) / (rt - lt);
            Vec lp = readTableVec(left, "pos", 0), rp = readTableVec(right, "pos", 0);
            Vec lr = readTableVec(left, "rot", 0), rr = readTableVec(right, "rot", 0);
            Vec ls = readTableVec(left, "scale", 1), rs = readTableVec(right, "scale", 1);
            Mat m = new Mat(4);
            m.m[12] = lp.x + (rp.x - lp.x) * alpha;
            m.m[13] = lp.y + (rp.y - lp.y) * alpha;
            m.m[14] = lp.z + (rp.z - lp.z) * alpha;
            m.mulRight(eulerZYX(4,
                    lr.x + (rr.x - lr.x) * alpha,
                    lr.y + (rr.y - lr.y) * alpha,
                    lr.z + (rr.z - lr.z) * alpha));
            Mat s = new Mat(4);
            s.m[0] = ls.x + (rs.x - ls.x) * alpha;
            s.m[5] = ls.y + (rs.y - ls.y) * alpha;
            s.m[10] = ls.z + (rs.z - ls.z) * alpha;
            m.mulRight(s);
            return LuaValues.single(new LuaUserdata(m, matMeta));
        }));
        globals.rawSet("matrices", matrices);
    }

    private static Vec readTableVec(LuaTable tbl, String key, double def) {
        LuaValue v = tbl.rawGet(key);
        if (v instanceof LuaUserdata ud && ud.value() instanceof Vec vec) return vec;
        return new Vec(3, def, def, def, 0);
    }

    private static Mat constructMat(int size, LuaValue[] args) {
        Mat mat = new Mat(size);
        if (args.length == 0) return mat;
        if (args.length >= size && args[0] instanceof LuaUserdata ud && ud.value() instanceof Vec) {
            for (int c = 0; c < size; c++) {
                Vec col = asVec(args, c);
                for (int r = 0; r < size; r++) {
                    mat.m[c * size + r] = col.getComp(r);
                }
            }
            return mat;
        }
        return mat;
    }

    private static Mat rotX(int size, double deg) {
        Mat m = new Mat(size);
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad), s = Math.sin(rad);
        m.m[size + 1] = c; m.m[size + 2] = s; m.m[2 * size + 1] = -s; m.m[2 * size + 2] = c;
        return m;
    }

    private static Mat rotY(int size, double deg) {
        Mat m = new Mat(size);
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad), s = Math.sin(rad);
        m.m[0] = c; m.m[2] = -s; m.m[2 * size] = s; m.m[2 * size + 2] = c;
        return m;
    }

    private static Mat rotZ(int size, double deg) {
        Mat m = new Mat(size);
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad), s = Math.sin(rad);
        m.m[0] = c; m.m[1] = s; m.m[size] = -s; m.m[size + 1] = c;
        return m;
    }

    private static Mat eulerZYX(int size, double rxDeg, double ryDeg, double rzDeg) {
        Mat m = rotZ(size, rzDeg);
        m.mulRight(rotY(size, ryDeg));
        m.mulRight(rotX(size, rxDeg));
        return m;
    }

    private static Mat fromQuaternion4(double x, double y, double z, double w) {
        double len = Math.sqrt(x * x + y * y + z * z + w * w);
        Mat m = new Mat(4);
        if (len < 1e-12) return m;
        x /= len; y /= len; z /= len; w /= len;
        m.m[0] = 1 - 2 * (y * y + z * z); m.m[4] = 2 * (x * y - z * w);     m.m[8] = 2 * (x * z + y * w);
        m.m[1] = 2 * (x * y + z * w);     m.m[5] = 1 - 2 * (x * x + z * z); m.m[9] = 2 * (y * z - x * w);
        m.m[2] = 2 * (x * z - y * w);     m.m[6] = 2 * (y * z + x * w);     m.m[10] = 1 - 2 * (x * x + y * y);
        return m;
    }

    static Vec extractVec2(LuaValue[] args, int startIdx) {
        LuaValue first = LuaValues.arg(args, startIdx);
        if (first instanceof LuaUserdata ud && ud.value() instanceof Vec v) return v;
        return new Vec(2, d(args, startIdx), d(args, startIdx + 1), 0, 0);
    }

    static Vec extractVec3(LuaValue[] args, int startIdx) {
        LuaValue first = LuaValues.arg(args, startIdx);
        if (first instanceof LuaUserdata ud && ud.value() instanceof Vec v) return v;
        return new Vec(3, d(args, startIdx), d(args, startIdx + 1), d(args, startIdx + 2), 0);
    }

    private static LuaUserdata newUserVec(LuaTable meta, LuaValue[] args) {
        if (args.length <= 2) return new LuaUserdata(new Vec(2, d(args, 0), d(args, 1), 0, 0), meta);
        if (args.length == 3) return new LuaUserdata(new Vec(3, d(args, 0), d(args, 1), d(args, 2), 0), meta);
        return new LuaUserdata(new Vec(4, d(args, 0), d(args, 1), d(args, 2), d(args, 3)), meta);
    }

    private static LuaTable buildVecMetatable(LuaVm vm) {
        LuaTable methods = new LuaTable(vm.budget());
        LuaTable mt = new LuaTable(vm.budget());

        methods.rawSet("copy", LuaFunction.nativeFn("vec:copy", (v, a) ->
                LuaValues.single(new LuaUserdata(asVec(a, 0).copy(), mt))));
        methods.rawSet("reset", LuaFunction.nativeFn("vec:reset", (v, a) -> {
            Vec u = asVec(a, 0);
            u.x = 0; u.y = 0; u.z = 0; u.w = 0;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("lengthSquared", LuaFunction.nativeFn("vec:lengthSquared", (v, a) -> {
            Vec u = asVec(a, 0);
            return LuaValues.single(LuaValue.of(lenSq(u)));
        }));
        methods.rawSet("length", LuaFunction.nativeFn("vec:length", (v, a) ->
                LuaValues.single(LuaValue.of(Math.sqrt(lenSq(asVec(a, 0)))))));
        methods.rawSet("normalize", LuaFunction.nativeFn("vec:normalize", (v, a) -> {
            Vec u = asVec(a, 0);
            double len = Math.sqrt(lenSq(u));
            if (len > 0) { u.x /= len; u.y /= len; u.z /= len; u.w /= len; }
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("normalized", LuaFunction.nativeFn("vec:normalized", (v, a) -> {
            Vec u = asVec(a, 0).copy();
            double len = Math.sqrt(lenSq(u));
            if (len > 0) { u.x /= len; u.y /= len; u.z /= len; u.w /= len; }
            return LuaValues.single(new LuaUserdata(u, mt));
        }));
        methods.rawSet("clampLength", LuaFunction.nativeFn("vec:clampLength", (v, a) -> {
            Vec u = asVec(a, 0);
            clampVecLength(u, LuaValues.arg(a, 1), LuaValues.arg(a, 2));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("clamped", LuaFunction.nativeFn("vec:clamped", (v, a) -> {
            Vec u = asVec(a, 0).copy();
            clampVecLength(u, LuaValues.arg(a, 1), LuaValues.arg(a, 2));
            return LuaValues.single(new LuaUserdata(u, mt));
        }));
        methods.rawSet("dot", LuaFunction.nativeFn("vec:dot", (v, a) -> {
            Vec u = asVec(a, 0), w = asVec(a, 1);
            return LuaValues.single(LuaValue.of(u.x * w.x + u.y * w.y + u.z * w.z + u.w * w.w));
        }));
        methods.rawSet("cross", LuaFunction.nativeFn("vec:cross", (v, a) -> {
            Vec u = asVec(a, 0), w = extractVec3(a, 1);
            double cx = u.y * w.z - u.z * w.y, cy = u.z * w.x - u.x * w.z, cz = u.x * w.y - u.y * w.x;
            u.x = cx; u.y = cy; u.z = cz;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("crossed", LuaFunction.nativeFn("vec:crossed", (v, a) -> {
            Vec u = asVec(a, 0), w = extractVec3(a, 1);
            return LuaValues.single(new LuaUserdata(new Vec(3,
                    u.y * w.z - u.z * w.y, u.z * w.x - u.x * w.z, u.x * w.y - u.y * w.x, 0), mt));
        }));
        methods.rawSet("lerp", LuaFunction.nativeFn("vec:lerp", (v, a) -> {
            Vec u = asVec(a, 0), w = asVec(a, 1);
            double t = a[2].asDouble();
            return LuaValues.single(new LuaUserdata(new Vec(u.dims,
                    u.x + (w.x - u.x) * t, u.y + (w.y - u.y) * t,
                    u.z + (w.z - u.z) * t, u.w + (w.w - u.w) * t), mt));
        }));
        methods.rawSet("set", LuaFunction.nativeFn("vec:set", (v, a) -> {
            Vec u = asVec(a, 0);
            Vec s = extractLike(u.dims, a, 1);
            u.x = s.x; u.y = s.y; if (u.dims >= 3) u.z = s.z; if (u.dims >= 4) u.w = s.w;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("add", LuaFunction.nativeFn("vec:add", (v, a) -> {
            Vec u = asVec(a, 0);
            Vec s = extractLike(u.dims, a, 1);
            u.x += s.x; u.y += s.y; if (u.dims >= 3) u.z += s.z; if (u.dims >= 4) u.w += s.w;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("sub", LuaFunction.nativeFn("vec:sub", (v, a) -> {
            Vec u = asVec(a, 0);
            Vec s = extractLike(u.dims, a, 1);
            u.x -= s.x; u.y -= s.y; if (u.dims >= 3) u.z -= s.z; if (u.dims >= 4) u.w -= s.w;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("offset", LuaFunction.nativeFn("vec:offset", (v, a) -> {
            Vec u = asVec(a, 0);
            double off = d(a, 1);
            u.x += off; u.y += off; if (u.dims >= 3) u.z += off; if (u.dims >= 4) u.w += off;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("mul", LuaFunction.nativeFn("vec:mul", (v, a) -> {
            Vec u = asVec(a, 0);
            if (a.length == 2 && a[1] instanceof LuaValue.Num n) {
                double s = n.value();
                u.x *= s; u.y *= s; if (u.dims >= 3) u.z *= s; if (u.dims >= 4) u.w *= s;
            } else {
                Vec s = extractLike(u.dims, a, 1);
                u.x *= s.x; u.y *= s.y; if (u.dims >= 3) u.z *= s.z; if (u.dims >= 4) u.w *= s.w;
            }
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("div", LuaFunction.nativeFn("vec:div", (v, a) -> {
            Vec u = asVec(a, 0);
            if (a.length == 2 && a[1] instanceof LuaValue.Num n) {
                double s = n.value();
                u.x /= s; u.y /= s; if (u.dims >= 3) u.z /= s; if (u.dims >= 4) u.w /= s;
            } else {
                Vec s = extractLike(u.dims, a, 1);
                u.x /= s.x; u.y /= s.y; if (u.dims >= 3) u.z /= s.z; if (u.dims >= 4) u.w /= s.w;
            }
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("reduce", LuaFunction.nativeFn("vec:reduce", (v, a) -> {
            Vec u = asVec(a, 0);
            Vec s = extractLike(u.dims, a, 1);
            u.x = s.x == 0 ? 0 : ((u.x % s.x) + s.x) % s.x;
            u.y = s.y == 0 ? 0 : ((u.y % s.y) + s.y) % s.y;
            if (u.dims >= 3) u.z = s.z == 0 ? 0 : ((u.z % s.z) + s.z) % s.z;
            if (u.dims >= 4) u.w = s.w == 0 ? 0 : ((u.w % s.w) + s.w) % s.w;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("scale", LuaFunction.nativeFn("vec:scale", (v, a) -> {
            Vec u = asVec(a, 0);
            double s = a[1].asDouble();
            u.x *= s; u.y *= s; if (u.dims >= 3) u.z *= s; if (u.dims >= 4) u.w *= s;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("floor", LuaFunction.nativeFn("vec:floor", (v, a) -> {
            Vec u = asVec(a, 0);
            u.x = Math.floor(u.x); u.y = Math.floor(u.y);
            if (u.dims >= 3) u.z = Math.floor(u.z);
            if (u.dims >= 4) u.w = Math.floor(u.w);
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("ceil", LuaFunction.nativeFn("vec:ceil", (v, a) -> {
            Vec u = asVec(a, 0);
            u.x = Math.ceil(u.x); u.y = Math.ceil(u.y);
            if (u.dims >= 3) u.z = Math.ceil(u.z);
            if (u.dims >= 4) u.w = Math.ceil(u.w);
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("applyFunc", LuaFunction.nativeFn("vec:applyFunc", (v, a) -> {
            Vec u = asVec(a, 0);
            LuaValue fn = LuaValues.arg(a, 1);
            for (int i = 0; i < u.dims; i++) {
                v.budget().step();
                LuaValue res = LuaValues.first(v.invoke(fn, LuaValue.of(u.getComp(i)), LuaValue.of((long) (i + 1))));
                u.setComp(i, res.asDouble());
            }
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("augmented", LuaFunction.nativeFn("vec:augmented", (v, a) -> {
            Vec u = asVec(a, 0);
            double extra = LuaValues.arg(a, 1) == LuaValue.NIL ? 1.0 : a[1].asDouble();
            if (u.dims == 2) return LuaValues.single(new LuaUserdata(new Vec(3, u.x, u.y, extra, 0), mt));
            if (u.dims == 3) return LuaValues.single(new LuaUserdata(new Vec(4, u.x, u.y, u.z, extra), mt));
            return LuaValues.single(new LuaUserdata(u.copy(), mt));
        }));
        methods.rawSet("transform", LuaFunction.nativeFn("vec:transform", (v, a) -> {
            Vec u = asVec(a, 0);
            Mat mat = asMat(a, 1);
            Vec r = mat.apply(u, false);
            u.x = r.x; u.y = r.y; if (u.dims >= 3) u.z = r.z; if (u.dims >= 4) u.w = r.w;
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("unpack", LuaFunction.nativeFn("vec:unpack", (v, a) -> {
            Vec u = asVec(a, 0);
            LuaValue[] out = new LuaValue[u.dims];
            for (int i = 0; i < u.dims; i++) out[i] = LuaValue.of(u.getComp(i));
            return out;
        }));
        methods.rawSet("toRad", LuaFunction.nativeFn("vec:toRad", (v, a) -> {
            Vec u = asVec(a, 0);
            return LuaValues.single(new LuaUserdata(new Vec(u.dims,
                    Math.toRadians(u.x), Math.toRadians(u.y), Math.toRadians(u.z), Math.toRadians(u.w)), mt));
        }));
        methods.rawSet("toDeg", LuaFunction.nativeFn("vec:toDeg", (v, a) -> {
            Vec u = asVec(a, 0);
            return LuaValues.single(new LuaUserdata(new Vec(u.dims,
                    Math.toDegrees(u.x), Math.toDegrees(u.y), Math.toDegrees(u.z), Math.toDegrees(u.w)), mt));
        }));
        methods.rawSet("toString", LuaFunction.nativeFn("vec:toString", (v, a) ->
                LuaValues.single(LuaValue.of(formatVec(asVec(a, 0))))));

        mt.rawSet("__index", LuaFunction.nativeFn("vec.__index", (v, a) -> {
            Vec u = asVec(a, 0);
            if (a[1] instanceof LuaValue.Num n) {
                int idx = (int) n.value() - 1;
                return LuaValues.single(idx >= 0 && idx < u.dims ? LuaValue.of(u.getComp(idx)) : LuaValue.NIL);
            }
            String k = a[1].asString();
            LuaValue method = methods.rawGet(k);
            if (method != LuaValue.NIL) return LuaValues.single(method);
            if (k.length() == 1) {
                int ci = compIndex(k.charAt(0));
                return LuaValues.single(ci >= 0 && ci < u.dims ? LuaValue.of(u.getComp(ci)) : LuaValue.NIL);
            }
            if (k.length() >= 2 && k.length() <= 4 && isSwizzle(k)) {
                double[] c = new double[4];
                for (int i = 0; i < k.length(); i++) {
                    char ch = k.charAt(i);
                    int ci = compIndex(ch);
                    c[i] = ci >= 0 ? u.getComp(ci) : 0.0;
                }
                return LuaValues.single(new LuaUserdata(new Vec(k.length(), c[0], c[1], c[2], c[3]), mt));
            }
            return LuaValues.single(LuaValue.NIL);
        }));
        mt.rawSet("__newindex", LuaFunction.nativeFn("vec.__newindex", (v, a) -> {
            Vec u = asVec(a, 0);
            if (a[1] instanceof LuaValue.Num n) {
                int idx = (int) n.value() - 1;
                if (idx >= 0 && idx < u.dims) u.setComp(idx, a[2].asDouble());
                return LuaValues.empty();
            }
            String k = a[1].asString();
            if (k.length() == 1) {
                int ci = compIndex(k.charAt(0));
                if (ci >= 0 && ci < u.dims) u.setComp(ci, a[2].asDouble());
            }
            return LuaValues.empty();
        }));
        mt.rawSet("__add", LuaFunction.nativeFn("vec.__add", (v, a) -> binVec(a[0], a[1], mt, Double::sum)));
        mt.rawSet("__sub", LuaFunction.nativeFn("vec.__sub", (v, a) -> binVec(a[0], a[1], mt, (x, y) -> x - y)));
        mt.rawSet("__mul", LuaFunction.nativeFn("vec.__mul", (v, a) -> binVec(a[0], a[1], mt, (x, y) -> x * y)));
        mt.rawSet("__div", LuaFunction.nativeFn("vec.__div", (v, a) -> binVec(a[0], a[1], mt, (x, y) -> x / y)));
        mt.rawSet("__unm", LuaFunction.nativeFn("vec.__unm", (v, a) -> {
            Vec u = asVec(a, 0);
            return LuaValues.single(new LuaUserdata(new Vec(u.dims, -u.x, -u.y, -u.z, -u.w), mt));
        }));
        mt.rawSet("__tostring", LuaFunction.nativeFn("vec.__tostring", (v, a) ->
                LuaValues.single(LuaValue.of(formatVec(asVec(a, 0))))));
        mt.rawSet("__eq", LuaFunction.nativeFn("vec.__eq", (v, a) -> {
            Vec u = asVec(a, 0), w = asVec(a, 1);
            return LuaValues.single(LuaValue.of(u.dims == w.dims && u.x == w.x && u.y == w.y && u.z == w.z && u.w == w.w));
        }));
        return mt;
    }

    private static LuaTable buildMatMetatable(LuaVm vm, LuaTable vecMeta) {
        LuaTable methods = new LuaTable(vm.budget());
        LuaTable mt = new LuaTable(vm.budget());

        methods.rawSet("copy", LuaFunction.nativeFn("mat:copy", (v, a) ->
                LuaValues.single(new LuaUserdata(asMat(a, 0).copy(), mt))));
        methods.rawSet("reset", LuaFunction.nativeFn("mat:reset", (v, a) -> {
            asMat(a, 0).reset();
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("set", LuaFunction.nativeFn("mat:set", (v, a) -> {
            asMat(a, 0).setFrom(asMat(a, 1));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("getColumn", LuaFunction.nativeFn("mat:getColumn", (v, a) -> {
            Mat m = asMat(a, 0);
            int c = (int) LuaValues.arg(a, 1).asDouble() - 1;
            if (c < 0 || c >= m.size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix column out of bounds");
            double[] vals = new double[4];
            for (int r = 0; r < m.size; r++) vals[r] = m.m[c * m.size + r];
            return LuaValues.single(new LuaUserdata(new Vec(m.size, vals[0], vals[1], vals[2], vals[3]), vecMeta));
        }));
        methods.rawSet("getRow", LuaFunction.nativeFn("mat:getRow", (v, a) -> {
            Mat m = asMat(a, 0);
            int r = (int) LuaValues.arg(a, 1).asDouble() - 1;
            if (r < 0 || r >= m.size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix row out of bounds");
            double[] vals = new double[4];
            for (int c = 0; c < m.size; c++) vals[c] = m.m[c * m.size + r];
            return LuaValues.single(new LuaUserdata(new Vec(m.size, vals[0], vals[1], vals[2], vals[3]), vecMeta));
        }));
        methods.rawSet("multiply", LuaFunction.nativeFn("mat:multiply", (v, a) -> {
            asMat(a, 0).mulLeft(asMat(a, 1));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("rightMultiply", LuaFunction.nativeFn("mat:rightMultiply", (v, a) -> {
            asMat(a, 0).mulRight(asMat(a, 1));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("add", LuaFunction.nativeFn("mat:add", (v, a) -> {
            Mat m = asMat(a, 0), o = asMat(a, 1);
            if (m.size != o.size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix dimension mismatch");
            for (int i = 0; i < m.m.length; i++) m.m[i] += o.m[i];
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("sub", LuaFunction.nativeFn("mat:sub", (v, a) -> {
            Mat m = asMat(a, 0), o = asMat(a, 1);
            if (m.size != o.size) throw new LuaException(LuaException.Reason.RUNTIME, "matrix dimension mismatch");
            for (int i = 0; i < m.m.length; i++) m.m[i] -= o.m[i];
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("transpose", LuaFunction.nativeFn("mat:transpose", (v, a) -> {
            asMat(a, 0).transposeInPlace();
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("transposed", LuaFunction.nativeFn("mat:transposed", (v, a) -> {
            Mat c = asMat(a, 0).copy();
            c.transposeInPlace();
            return LuaValues.single(new LuaUserdata(c, mt));
        }));
        methods.rawSet("invert", LuaFunction.nativeFn("mat:invert", (v, a) -> {
            asMat(a, 0).invertInPlace();
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("inverted", LuaFunction.nativeFn("mat:inverted", (v, a) -> {
            Mat c = asMat(a, 0).copy();
            c.invertInPlace();
            return LuaValues.single(new LuaUserdata(c, mt));
        }));
        methods.rawSet("det", LuaFunction.nativeFn("mat:det", (v, a) ->
                LuaValues.single(LuaValue.of(asMat(a, 0).determinant()))));
        methods.rawSet("translate", LuaFunction.nativeFn("mat:translate", (v, a) -> {
            Mat m = asMat(a, 0).copy();
            if (m.size == 4) {
                Vec tr = extractVec3(a, 1);
                Mat t = new Mat(4); t.m[12] = tr.x; t.m[13] = tr.y; t.m[14] = tr.z;
                m.mulRight(t);
            } else if (m.size == 3) {
                Vec tr = extractVec2(a, 1);
                Mat t = new Mat(3); t.m[6] = tr.x; t.m[7] = tr.y;
                m.mulRight(t);
            }
            return LuaValues.single(new LuaUserdata(m, mt));
        }));
        methods.rawSet("scale", LuaFunction.nativeFn("mat:scale", (v, a) -> {
            Mat m = asMat(a, 0).copy();
            Mat s = new Mat(m.size);
            if (a.length == 2 && a[1] instanceof LuaValue.Num n) {
                double val = n.value();
                int lim = m.size == 4 ? 3 : m.size;
                for (int i = 0; i < lim; i++) s.m[i * m.size + i] = val;
            } else if (m.size == 2) {
                Vec sc = extractVec2(a, 1);
                s.m[0] = sc.x; s.m[3] = sc.y;
            } else {
                Vec sc = extractVec3(a, 1);
                s.m[0] = sc.x; s.m[m.size + 1] = sc.y; s.m[2 * m.size + 2] = sc.z;
            }
            m.mulRight(s);
            return LuaValues.single(new LuaUserdata(m, mt));
        }));
        methods.rawSet("rotateX", LuaFunction.nativeFn("mat:rotateX", (v, a) -> {
            Mat m = asMat(a, 0);
            if (m.size >= 3) m.mulRight(rotX(m.size, d(a, 1)));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("rotateY", LuaFunction.nativeFn("mat:rotateY", (v, a) -> {
            Mat m = asMat(a, 0);
            if (m.size >= 3) m.mulRight(rotY(m.size, d(a, 1)));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("rotateZ", LuaFunction.nativeFn("mat:rotateZ", (v, a) -> {
            Mat m = asMat(a, 0);
            if (m.size >= 3) m.mulRight(rotZ(m.size, d(a, 1)));
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("rotate", LuaFunction.nativeFn("mat:rotate", (v, a) -> {
            Mat m = asMat(a, 0);
            if (m.size == 2) {
                Mat r = new Mat(2);
                double rad = Math.toRadians(d(a, 1));
                double c = Math.cos(rad), s = Math.sin(rad);
                r.m[0] = c; r.m[1] = s; r.m[2] = -s; r.m[3] = c;
                m.mulRight(r);
            } else {
                Vec rv = extractVec3(a, 1);
                m.mulRight(eulerZYX(m.size, rv.x, rv.y, rv.z));
            }
            return LuaValues.single(a[0]);
        }));
        methods.rawSet("apply", LuaFunction.nativeFn("mat:apply", (v, a) -> {
            Mat m = asMat(a, 0);
            Vec vec = extractLike(Math.min(4, m.size), a, 1);
            return LuaValues.single(new LuaUserdata(m.apply(vec, false), vecMeta));
        }));
        methods.rawSet("applyDir", LuaFunction.nativeFn("mat:applyDir", (v, a) -> {
            Mat m = asMat(a, 0);
            Vec vec = extractLike(Math.min(3, m.size), a, 1);
            return LuaValues.single(new LuaUserdata(m.apply(vec, true), vecMeta));
        }));
        methods.rawSet("augmented", LuaFunction.nativeFn("mat:augmented", (v, a) ->
                LuaValues.single(new LuaUserdata(asMat(a, 0).augmented(), mt))));
        methods.rawSet("deaugmented", LuaFunction.nativeFn("mat:deaugmented", (v, a) ->
                LuaValues.single(new LuaUserdata(asMat(a, 0).deaugmented(), mt))));

        mt.rawSet("__index", methods);
        mt.rawSet("__mul", LuaFunction.nativeFn("mat.__mul", (v, a) -> {
            Mat left = asMat(a, 0);
            if (a[1] instanceof LuaUserdata ud && ud.value() instanceof Vec vec) {
                return LuaValues.single(new LuaUserdata(left.apply(vec, false), vecMeta));
            }
            Mat right = asMat(a, 1);
            Mat copy = left.copy();
            copy.mulRight(right);
            return LuaValues.single(new LuaUserdata(copy, mt));
        }));
        return mt;
    }

    private static double lenSq(Vec u) {
        return u.x * u.x + u.y * u.y + (u.dims >= 3 ? u.z * u.z : 0) + (u.dims >= 4 ? u.w * u.w : 0);
    }

    private static void clampVecLength(Vec u, LuaValue minVal, LuaValue maxVal) {
        double len = Math.sqrt(lenSq(u));
        if (len <= 1e-12) return;
        double target = len;
        if (minVal != LuaValue.NIL) target = Math.max(target, minVal.asDouble());
        if (maxVal != LuaValue.NIL) target = Math.min(target, maxVal.asDouble());
        double factor = target / len;
        u.x *= factor; u.y *= factor; if (u.dims >= 3) u.z *= factor; if (u.dims >= 4) u.w *= factor;
    }

    private static Vec extractLike(int dims, LuaValue[] args, int startIdx) {
        LuaValue first = LuaValues.arg(args, startIdx);
        if (first instanceof LuaUserdata ud && ud.value() instanceof Vec ov) return ov;
        return new Vec(dims, d(args, startIdx), d(args, startIdx + 1), d(args, startIdx + 2), d(args, startIdx + 3));
    }

    private static String formatVec(Vec u) {
        return "{" + LuaValues.formatNumber(u.x) + ", " + LuaValues.formatNumber(u.y)
                + (u.dims >= 3 ? ", " + LuaValues.formatNumber(u.z) : "")
                + (u.dims >= 4 ? ", " + LuaValues.formatNumber(u.w) : "") + "}";
    }

    @FunctionalInterface private interface ScalarOp { double apply(double a, double b); }

    private static LuaValue[] binVec(LuaValue lhs, LuaValue rhs, LuaTable mt, ScalarOp op) {
        if (lhs instanceof LuaUserdata l && l.value() instanceof Vec v1
                && rhs instanceof LuaUserdata r && r.value() instanceof Vec v2) {
            return LuaValues.single(new LuaUserdata(new Vec(Math.max(v1.dims, v2.dims),
                    op.apply(v1.x, v2.x), op.apply(v1.y, v2.y),
                    op.apply(v1.z, v2.z), op.apply(v1.w, v2.w)), mt));
        }
        if (lhs instanceof LuaUserdata l && l.value() instanceof Vec v1) {
            double s = rhs.asDouble();
            return LuaValues.single(new LuaUserdata(new Vec(v1.dims,
                    op.apply(v1.x, s), op.apply(v1.y, s), op.apply(v1.z, s), op.apply(v1.w, s)), mt));
        }
        if (rhs instanceof LuaUserdata r && r.value() instanceof Vec v2) {
            double s = lhs.asDouble();
            return LuaValues.single(new LuaUserdata(new Vec(v2.dims,
                    op.apply(s, v2.x), op.apply(s, v2.y), op.apply(s, v2.z), op.apply(s, v2.w)), mt));
        }
        throw new LuaException(LuaException.Reason.RUNTIME, "invalid vector arithmetic operands");
    }

    static Vec asVec(LuaValue[] a, int i) {
        LuaValue v = LuaValues.arg(a, i);
        if (v instanceof LuaUserdata ud && ud.value() instanceof Vec vec) return vec;
        throw new LuaException(LuaException.Reason.RUNTIME, "expected vector value");
    }

    static Mat asMat(LuaValue[] a, int i) {
        LuaValue v = LuaValues.arg(a, i);
        if (v instanceof LuaUserdata ud && ud.value() instanceof Mat mat) return mat;
        throw new LuaException(LuaException.Reason.RUNTIME, "expected matrix value");
    }

    private static int compIndex(char c) {
        return switch (c) {
            case 'x', 'r' -> 0;
            case 'y', 'g' -> 1;
            case 'z', 'b' -> 2;
            case 'w', 'a' -> 3;
            default -> -1;
        };
    }

    private static boolean isSwizzle(String k) {
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (c != '_' && compIndex(c) < 0) return false;
        }
        return true;
    }

    private static double d(LuaValue[] a, int i) {
        LuaValue v = LuaValues.arg(a, i);
        return v == LuaValue.NIL ? 0.0 : v.asDouble();
    }

    private static int clampByte(double v) {
        return Math.max(0, Math.min(255, (int) Math.round(v)));
    }
}
