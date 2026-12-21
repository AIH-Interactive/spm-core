package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.util.*;

/** Immutable authored bindings. Reading these never loads script bytes or creates a session. */
public record CpmDefinition(Series series, List<Part> parts, Set<Integer> leftArm,
                            Set<Integer> rightArm, Set<Integer> background, List<String> unresolvedRoots) {
    public enum Series { LEGACY, REMAKE, MODERN }
    public record Part(String name, boolean doubleSided) {
        public Part { Objects.requireNonNull(name); }
    }

    public record Attachment(String bone,String slot) {
        public Attachment { Objects.requireNonNull(bone);Objects.requireNonNull(slot); }
    }

    /** Source order is significant. A slot may have several binding points. */
    public static List<Attachment> attachments(ModelDocument doc) {
        var bindings=new ArrayList<Attachment>();
        var root=doc.metadata();
        if (doc.sourceFormat().equals("cpm-legacy") && root.get("bones") instanceof JsonArray bones) {
            for (int i=0;i<bones.values().size();i++) {
                if (bones.values().get(i) instanceof JsonObject bone && bone.get("attached") instanceof JsonArray slots)
                    for (var value:slots.values()) if (value instanceof JsonString slot)
                        bindings.add(new Attachment(doc.skeleton().names().get(i),slot.value()));
            }
        } else if (doc.sourceFormat().equals("cpm-remake")) {
            if (root.get("addons") instanceof JsonObject addons) addons.values().forEach((bone,value)->{
                if (value instanceof JsonString slot) bindings.add(new Attachment(bone,slot.value()));
            });
            if (root.get("skeleton") instanceof JsonObject rig && rig.get("attachments") instanceof JsonObject slots)
                slots.values().forEach((slot,value)->{
                    if (value instanceof JsonArray bones) for(var node:bones.values()) if (node instanceof JsonString name)
                        bindings.add(new Attachment(name.value(),slot));
                });
        }
        return List.copyOf(bindings);
    }

    public CpmDefinition {
        Objects.requireNonNull(series);
        parts = List.copyOf(parts);
        leftArm = Set.copyOf(leftArm);
        rightArm = Set.copyOf(rightArm);
        background = Set.copyOf(background);
        unresolvedRoots = List.copyOf(unresolvedRoots);
    }

    public static CpmDefinition from(ModelDocument doc) {
        var series = switch (doc.sourceFormat()) {
            case "cpm-legacy" -> Series.LEGACY;
            case "cpm-remake" -> Series.REMAKE;
            case "cpm-modern" -> Series.MODERN;
            default -> throw new IllegalArgumentException("Expected a CPM document");
        };
        var root = doc.metadata();
        var parts = new ArrayList<Part>();
        if (series==Series.REMAKE && root.get("parts") instanceof JsonArray entries) {
            for (var entry : entries.values()) {
                if (!(entry instanceof JsonObject part) || !(part.get("name") instanceof JsonString name))
                    throw new IllegalArgumentException("Invalid authored part");
                parts.add(new Part(name.value(),part.get("double_face") instanceof JsonBoolean b && b.value()));
            }
        }
        var missing = new LinkedHashSet<String>();
        boolean legacy = series==Series.LEGACY;
        var bindings = !legacy && root.get("skeleton") instanceof JsonObject s ? s : root;
        var left = subtree(doc.skeleton(),bindings.get(legacy ? "fpLeft":"left_arm"),missing);
        var right = subtree(doc.skeleton(),bindings.get(legacy ? "fpRight":"right_arm"),missing);
        if (series==Series.REMAKE) {
            if (!bindings.containsKey("left_arm") && doc.skeleton().names().contains("left_arm"))
                left=subtree(doc.skeleton(),new JsonString("left_arm"),missing);
            if (!bindings.containsKey("right_arm") && doc.skeleton().names().contains("right_arm"))
                right=subtree(doc.skeleton(),new JsonString("right_arm"),missing);
        }
        var back = legacy ? subtree(doc.skeleton(),root.get("fpList"),missing) : Set.<Integer>of();
        return new CpmDefinition(series,parts,left,right,back,List.copyOf(missing));
    }

    private static Set<Integer> subtree(Skeleton rig,JsonValue value,Set<String> missing) {
        if (value==null) return Set.of();
        var names = new LinkedHashSet<String>();
        for (var item : value instanceof JsonArray a ? a.values() : List.of(value)) {
            if (!(item instanceof JsonString s)) throw new IllegalArgumentException("Invalid arm root");
            names.add(s.value());
        }
        var result = new LinkedHashSet<Integer>();
        var found = new HashSet<String>();
        for (int index : rig.evaluationOrder()) {
            String name=rig.names().get(index);
            String local=name.substring(name.indexOf('/')+1);
            if (names.contains(name)) found.add(name);
            if (names.contains(local)) found.add(local);
            if (names.contains(name) || names.contains(local) || result.contains(rig.parent(index))) result.add(index);
        }
        names.removeAll(found);
        missing.addAll(names);
        return result;
    }
}
