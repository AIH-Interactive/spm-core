package dev.spm.core.scene;

import java.util.Map;

/** Owner-private complete script candidate. Copies isolate failed frames from committed frames. */
final class MolangState {
    final VarStore varStore;
    final MolangPhysics physics;
    private volatile Map<String, MolangValue> cachedVariables;

    MolangState() {
        this.varStore = VarStore.EMPTY;
        this.physics = new MolangPhysics();
        this.cachedVariables = Map.of();
    }

    MolangState(VarStore varStore, MolangPhysics physics) {
        this.varStore = varStore.freezeCopy();
        this.physics = physics.copy();
    }

    MolangState(Map<String, MolangValue> variables, MolangPhysics physics) {
        Map<String, MolangValue> copy = Map.copyOf(variables);
        this.varStore = VarStore.fromFrozenTypedMap(copy);
        this.physics = physics.copy();
        this.cachedVariables = copy;
    }

    Map<String, MolangValue> variables() {
        Map<String, MolangValue> map = this.cachedVariables;
        if (map == null) {
            map = this.varStore.toTypedMap();
            this.cachedVariables = map;
        }
        return map;
    }

    Map<String, Double> numericView() {
        return this.varStore.asFrozenNumericView();
    }
}
