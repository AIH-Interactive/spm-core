package dev.spm.core.scene;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Owner-confined filters; the frame clock advances before scripts supply the next inputs. */
final class MolangPhysics {
    private Map<String, Filter> filters;
    private double lastSeconds;
    private boolean hasClock;

    // A checkpoint shares the ordered filter table until either owner writes.
    // advance() already builds a private table for its transactional commit.
    private boolean shared;

    MolangPhysics copy() {
        var result = new MolangPhysics();
        result.restoreFrom(this);
        return result;
    }

    void restoreFrom(MolangPhysics snapshot) {
        filters = snapshot.filters;
        if (filters != null) snapshot.shared = true;
        shared = filters != null;
        lastSeconds = snapshot.lastSeconds;
        hasClock = snapshot.hasClock;
    }

    private void detach() {
        if (!shared) return;
        var next = new LinkedHashMap<String, Filter>(Math.max(8, filters.size() * 2));
        filters.forEach((key, value) -> next.put(key, value.copy()));
        filters = next;
        shared = false;
    }

    void advance(double seconds, ScriptBudget budget) {
        budget.step(); finite(seconds);
        if (seconds < 0 || (hasClock && seconds < lastSeconds))
            throw invalid("Physics time must be nonnegative and monotonic");
        if (hasClock && seconds == lastSeconds) return;
        if (hasClock && lastSeconds > 0 && filters != null && !filters.isEmpty()) {
            double elapsed = finite(seconds - lastSeconds);
            // Commit a complete step only after every filter and budget check succeeds.
            var next = new LinkedHashMap<String, Filter>(Math.max(8, filters.size() * 2));
            for (var entry : filters.entrySet()) {
                budget.step();
                var filter = entry.getValue().copy();
                filter.advance(elapsed, budget);
                next.put(entry.getKey(), filter);
            }
            filters = next;
            shared = false;
        }
        lastSeconds = seconds;
        hasClock = true;
    }

    double first(String key, double input, double response, ScriptBudget budget) {
        return call(key, input, response, 0, 0, false, budget);
    }

    double second(String key, double input, double frequency, double damping,
                  double response, ScriptBudget budget) {
        return second(-1, key, input, frequency, damping, response, budget);
    }

    double second(int boneScope, String key, double input, double frequency, double damping,
                  double response, ScriptBudget budget) {
        String scopedKey = (boneScope >= 0 && key != null && !key.isEmpty()) ? (boneScope + "\0" + key) : key;
        return call(scopedKey, input, frequency, damping, response, true, budget);
    }

    private double call(String key, double input, double a, double b, double c,
                        boolean second, ScriptBudget budget) {
        budget.step(); Objects.requireNonNull(key);
        if (key.length() > 65_536)
            throw new MolangException(MolangException.Reason.CAPACITY, "Physics key too long");
        if (key.isEmpty()) return 0;
        finite(input); finite(a); finite(b); finite(c);
        var old = filters == null ? null : filters.get(key);
        boolean type = old == null ? second : old.second;
        if (!type && a <= 0) throw invalid("Physics response must be positive");
        if (old == null) {
            if (filters == null) filters = new LinkedHashMap<>(8);
            if (filters.size() >= 4096)
                throw new MolangException(MolangException.Reason.CAPACITY, "Physics filter capacity exhausted");
            detach();
            old = new Filter(type);
            filters.put(key, old);
            old.set(input, a, b, c);
            return input;
        }
        // Replaying an identical input needs no private copy of the checkpoint table.
        if (shared && Double.compare(old.input, input) == 0 && Double.compare(old.a, a) == 0
                && Double.compare(old.b, b) == 0 && Double.compare(old.c, c) == 0) {
            return finite(old.position);
        }
        if (shared) {
            detach();
            old = filters.get(key);
        }
        old.set(input, a, b, c);
        return finite(old.position);
    }

    private static double finite(double value) {
        if (!Double.isFinite(value)) throw invalid("Non-finite physics value");
        return value;
    }

    private static MolangException invalid(String message) {
        return new MolangException(MolangException.Reason.NON_FINITE, message);
    }

    private static final class Filter {
        final boolean second;
        double input, a, b, c, previousInput, position, velocity;
        Filter(boolean second) { this.second = second; }
        void set(double input, double a, double b, double c) {
            this.input = input; this.a = a; this.b = b; this.c = c;
        }
        Filter copy() {
            var result = new Filter(second);
            result.set(input, a, b, c);
            result.previousInput = previousInput;
            result.position = position;
            result.velocity = velocity;
            return result;
        }
        void advance(double elapsed, ScriptBudget budget) {
            if (!second) {
                budget.step();
                double step = Math.min(elapsed, a);
                double fraction = finite(step / a);
                position = finite((1 - fraction) * position + fraction * input);
                return;
            }
            double frequency = Math.max(0,Math.min(5, a));
            // The reference's zero-frequency update runs zero substeps; retain y/v and
            // remember the latest input without constructing non-finite coefficients.
            if(frequency==0) { previousInput=input; return; }
            double damping = Math.max(0, Math.min(1, b));
            double angular = 2 * Math.PI * frequency;
            double k1 = finite(2 * damping / angular);
            double k2 = finite(1 / (angular * angular));
            double k3 = finite(c * damping / angular);
            double derivative = finite((input - previousInput) / elapsed);
            double maximumStep = finite(Math.sqrt(4 * k2 + k1 * k1) - k1);
            if (maximumStep <= 0) throw invalid("Physics stable step is not representable");
            double count = Math.ceil(elapsed / maximumStep);
            if (!Double.isFinite(count) || count > Integer.MAX_VALUE)
                throw new MolangException(MolangException.Reason.STEPS, "Physics substep budget exceeded");
            int steps = Math.max(1, (int) count);
            double dt = finite(elapsed / steps);
            for (int i = 0; i < steps; i++) {
                budget.step();
                position = finite(position + dt * velocity);
                velocity = finite(velocity + dt * (k3 * derivative + input - position - k1 * velocity) / k2);
            }
            previousInput = input;
        }
    }
}
