package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument.*;
import java.io.IOException;

/** Missing vanilla parents are materialised once, in Core pivot coordinates. */
final class RemakeAnchors {
    private RemakeAnchors() {}
    private static double param(JsonObject params,String key,double fallback) throws IOException {
        return params!=null && params.containsKey(key)?StaticBoxes.number(params.get(key)):fallback;
    }

    static double[] pivot(JsonObject root,String name) throws IOException {
        JsonObject rig=root.get("skeleton") instanceof JsonObject s?s:null;
        String type=rig!=null && rig.get("type") instanceof JsonString t?t.value():"biped";
        JsonObject p=rig!=null && rig.get("param") instanceof JsonObject params?params:null;
        boolean quad=type.equals("quadruped");
        if (name.equals("Root")) return new double[3];
        if (name.equals("body")) return new double[]{0,param(p,"body_pivot_height",quad?11:24),param(p,"body_offset",quad?2:0)};
        if (type.equals("slime")) return null;
        if (name.equals("head")) return new double[]{0,param(p,"head_pivot_height",quad?12:24),param(p,"head_offset",quad?-6:0)};
        // Bedrock JSON uses +X=left, -X=right; BedrockJsonImporter negates X into Core space
        // (-X=left, +X=right). CpmGeometry copies anchor pivots directly into Core space, so match it.
        double side=name.startsWith("left_")?-1:1;
        if (quad) {
            if (!name.matches("(left|right)_(front|back)_leg")) return null;
            double z=param(p,"leg_offset",1)+(name.contains("_front_")?param(p,"body_length",12):0);
            return new double[]{side*param(p,"leg_interval",6)/2,param(p,"leg_length",6),z};
        }
        return switch(name) {
            case "left_arm","right_arm" -> new double[]{side*param(p,"arm_interval",10)/2,
                    param(p,"arm_pivot_height",22),param(p,"arm_offset",0)};
            case "left_leg","right_leg" -> new double[]{side*param(p,"leg_interval",3.8)/2,
                    param(p,"leg_length",12),param(p,"leg_offset",0)};
            default -> null;
        };
    }
}
