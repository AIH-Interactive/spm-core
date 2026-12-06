package dev.spm.core.scene;

import dev.spm.core.api.ModelDocument.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded executable animation_controllers graph; unknown runtime fields fail explicitly.
 * An explicit blend_via_shortest_path selects outgoing state duration and Euler-axis blending;
 * without that field, Core retains its incoming duration and quaternion interpolation behavior.
 * A state's blend declaration is either the scalar {@code blend_transition} (seconds) or the
 * {@code blend_transitions} point curve ({@code time_seconds -> outgoing_weight}); a curve of two or
 * more points governs the transition, matching YSM's segmented beginning transition.
 */
public final class PoseControllerDefinition {
    final ControllerDefinition graph;
    final Map<String,List<String>> sounds;
    final PoseAnimationLibrary library;
    final Map<String,Boolean> outgoingRotation;
    private PoseControllerDefinition(ControllerDefinition graph,Map<String,List<String>> sounds,PoseAnimationLibrary library,Map<String,Boolean> outgoingRotation) {
        this.graph=graph; this.sounds=Map.copyOf(sounds); this.library=library; this.outgoingRotation=Map.copyOf(outgoingRotation);
    }
    public static PoseControllerDefinition decode(JsonObject source,String name,PoseAnimationLibrary library,ScriptBudget budget) {
        return decode(source,name,library,Map.of(),budget);
    }
    /** Aliases resolve local controller animation names to clips, without consulting host registries. */
    public static PoseControllerDefinition decode(JsonObject source,String name,PoseAnimationLibrary library,Map<String,String> aliases,ScriptBudget budget) {
        Objects.requireNonNull(library); Objects.requireNonNull(aliases); Objects.requireNonNull(budget).step();
        JsonObject controllers=object(source.values().get("animation_controllers"));
        if (controllers.values().size()>1024) throw fail(MolangException.Reason.CAPACITY,"At most 1024 controllers");
        JsonObject controller=object(controllers.values().get(Objects.requireNonNull(name)));
        fields(controller,Set.of("initial_state","states"));
        String initial=controller.values().containsKey("initial_state")?text(controller.values().get("initial_state")):"default";
        JsonObject declarations=object(controller.values().get("states"));
        if(declarations.values().isEmpty() || declarations.values().size()>1024) throw fail(MolangException.Reason.CAPACITY,"Controller requires 1..1024 states");
        Decoder decoder=new Decoder(budget);
        Map<String,ControllerDefinition.State> states=new LinkedHashMap<>();
        Map<String,AnimationClip> descriptors=new LinkedHashMap<>();
        Map<String,List<String>> sounds=new LinkedHashMap<>();
        Map<String,Boolean> outgoingRotation=new LinkedHashMap<>();
        for(var declaration:declarations.values().entrySet()) {
            budget.step(); validName(declaration.getKey());
            JsonObject state=object(declaration.getValue());
            fields(state,Set.of("animations","transitions","on_entry","on_exit","blend_transition","blend_transitions","sound_effects","blend_via_shortest_path"));
            JsonValue shortest=state.values().get("blend_via_shortest_path");
            if (shortest!=null) {
                if (!(shortest instanceof JsonBoolean bool)) throw fail(MolangException.Reason.SYNTAX,"blend_via_shortest_path must be boolean");
                outgoingRotation.put(declaration.getKey(),bool.value());
            }
            List<ControllerDefinition.ClipBinding> clips=new ArrayList<>();
            for(JsonValue binding:array(state.values().get("animations"),64)) {
                budget.step();
                String clipName; MolangProgram weight;
                if(binding instanceof JsonString string) { clipName=string.value(); weight=decoder.program(new JsonNumber(1.0)); }
                else {
                    JsonObject pair=object(binding);
                    if(pair.values().size()!=1) throw fail(MolangException.Reason.SYNTAX,"Animation binding needs one name/weight pair");
                    var entry=pair.values().entrySet().iterator().next(); clipName=entry.getKey(); weight=decoder.program(entry.getValue());
                }
                clipName=aliases.getOrDefault(clipName,clipName);
                // Authored models routinely carry blank clip slots ("" in the animations array) as
                // "no clip here" placeholders. Rejecting one dropped the whole controller and every
                // state in it, so an empty slot is skipped instead of failing the state.
                if(clipName.isBlank()) continue;
                validName(clipName);
                var clip=library.clip(clipName);
                descriptors.putIfAbsent(clipName,new AnimationClip(clipName,Math.max(0.000001,Math.min(1_000_000,clip.duration())),clip.loop()==PoseAnimationLibrary.Loop.LOOP,Map.of(),List.of()));
                clips.add(new ControllerDefinition.ClipBinding(clipName,weight));
            }
            List<ControllerDefinition.Transition> transitions=new ArrayList<>();
            for(JsonValue value:array(state.values().get("transitions"),128)) {
                budget.step(); JsonObject pair=object(value);
                if(pair.values().size()!=1) throw fail(MolangException.Reason.SYNTAX,"Transition needs one target/condition pair");
                var entry=pair.values().entrySet().iterator().next();
                // Blank transition targets are authored "do nothing" placeholders; skipping the
                // edge keeps the rest of the state machine instead of discarding the controller.
                if(entry.getKey().isBlank()) continue;
                validName(entry.getKey());
                transitions.add(new ControllerDefinition.Transition(entry.getKey(),decoder.program(entry.getValue())));
            }
            List<String> stateSounds=new ArrayList<>();
            for(JsonValue value:array(state.values().get("sound_effects"),128)) {
                budget.step(); String sound;
                if(value instanceof JsonString string) sound=string.value();
                else { JsonObject effect=object(value); fields(effect,Set.of("effect")); sound=text(effect.values().get("effect")); }
                // Empty sound entries survive in real exports ({"effect": ""}); they are silent
                // placeholders, not corruption, so they must not fail the whole controller.
                if(sound.isBlank()) continue;
                validName(sound); stateSounds.add(sound);
            }
            sounds.put(declaration.getKey(),List.copyOf(stateSounds));
            double blend=0; List<ControllerDefinition.BlendPoint> curve=List.of();
            JsonValue declaredCurve=state.values().get("blend_transitions");
            JsonValue declaredScalar=state.values().get("blend_transition");
            if(declaredCurve!=null) curve=curve(declaredCurve);
            if(declaredScalar!=null) {
                if(declaredScalar instanceof JsonNumber) blend=numeric(declaredScalar);
                // Historical projection and hand-authored JSON both spell a point curve with the
                // scalar field name; accept it there too, but never let it shadow blend_transitions.
                else if(declaredScalar instanceof JsonObject && declaredCurve==null) curve=curve(declaredScalar);
                else throw fail(MolangException.Reason.SYNTAX,"blend_transition must be a number of seconds or a time/weight object");
            }
            states.put(declaration.getKey(),new ControllerDefinition.State(clips,transitions,decoder.scripts(state.values().get("on_entry")),decoder.scripts(state.values().get("on_exit")),blend,curve));
        }
        budget.checkCancelled();
        return new PoseControllerDefinition(new ControllerDefinition(initial,descriptors,states),sounds,library,outgoingRotation);
    }
    public String initialState() { return graph.initialState(); }
    private static final class Decoder {
        final ScriptBudget budget; int characters;
        Decoder(ScriptBudget budget) { this.budget=budget; }
        List<MolangProgram> scripts(JsonValue value) {
            List<MolangProgram> result=new ArrayList<>();
            for(JsonValue instruction:array(value,128)) { budget.step(); result.add(program(instruction)); }
            return List.copyOf(result);
        }
        MolangProgram program(JsonValue value) {
            // A double carries at most ~17 significant decimal digits, so the old
            // "precision > 65536" guard can no longer be reached and is replaced by the real
            // guarantee: the value was already verified exact when the JSON was parsed.
            String source=value instanceof JsonNumber number?number.value()>=0&&number.value()==Math.rint(number.value())
                    ? Long.toString((long)number.value())
                    : java.math.BigDecimal.valueOf(((JsonNumber)value).value()).stripTrailingZeros().toPlainString()
                    :value instanceof JsonBoolean bool?(bool.value()?"1":"0"):text(value);
            if(source.length()>65536 || characters>4_194_304-source.length()) throw fail(MolangException.Reason.CAPACITY,"Controller expression capacity exceeded");
            characters+=source.length(); for(int i=0;i<source.length();i+=16) budget.step();
            return MolangProgram.compile(source);
        }
    }
    private static List<JsonValue> array(JsonValue value,int limit) {
        if(value==null) return List.of();
        if(!(value instanceof JsonArray result)) throw fail(MolangException.Reason.SYNTAX,"Expected controller array");
        if(result.values().size()>limit) throw fail(MolangException.Reason.CAPACITY,"Controller array capacity exceeded");
        return result.values();
    }
    private static JsonObject object(JsonValue value) {
        if(!(value instanceof JsonObject result)) throw fail(MolangException.Reason.SYNTAX,"Expected controller object"); return result;
    }
    private static String text(JsonValue value) {
        if(!(value instanceof JsonString result)) throw fail(MolangException.Reason.SYNTAX,"Expected controller string"); return result.value();
    }
    private static double numeric(JsonValue value) {
        if(!(value instanceof JsonNumber result)) throw fail(MolangException.Reason.SYNTAX,"blend_transition must be a number of seconds");
        return MolangContext.finite(result.value());
    }
    /**
     * Parses a {@code blend_transitions} point curve: JSON object of {@code time_seconds -> weight}.
     * Keys are the transition times in seconds that YSM multiplies by 20 for ticks, values are the
     * outgoing state's weight. Values outside 0..1 and times outside 0..60 are clamped into the
     * executable range rather than dropped, because a slightly out-of-range authored curve still
     * describes a usable transition while a rejected one discards the whole controller.
     */
    private static List<ControllerDefinition.BlendPoint> curve(JsonValue value) {
        if(value==null) return List.of();
        if(!(value instanceof JsonObject object)) throw fail(MolangException.Reason.SYNTAX,"blend_transitions must be a time/weight object");
        if(object.values().size()>64) throw fail(MolangException.Reason.CAPACITY,"At most 64 blend curve points");
        var points=new java.util.TreeMap<Double,Double>();
        for(var entry:object.values().entrySet()) {
            double time;
            try { time=Double.parseDouble(entry.getKey().trim()); }
            catch(NumberFormatException error) { throw fail(MolangException.Reason.SYNTAX,"Blend curve key must be numeric seconds: "+entry.getKey()); }
            if(!Double.isFinite(time)) throw fail(MolangException.Reason.SYNTAX,"Blend curve time must be finite");
            if(!(entry.getValue() instanceof JsonNumber weight)) throw fail(MolangException.Reason.SYNTAX,"Blend curve weight must be numeric");
            double clampedTime=Math.min(60,Math.max(0,time));
            double clampedWeight=Math.min(1,Math.max(0,MolangContext.finite(weight.value())));
            points.putIfAbsent(clampedTime,clampedWeight);
        }
        var result=new ArrayList<ControllerDefinition.BlendPoint>(points.size());
        points.forEach((time,weight)->result.add(new ControllerDefinition.BlendPoint(time,weight)));
        return List.copyOf(result);
    }
    private static void fields(JsonObject value,Set<String> allowed) {
        for(String key:value.values().keySet()) if(!allowed.contains(key)) throw fail(MolangException.Reason.UNSUPPORTED,"Unsupported executable controller field: "+key);
    }
    private static void validName(String name) {
        if(name.isBlank() || name.length()>1024) throw fail(MolangException.Reason.SYNTAX,"Invalid controller identifier");
    }
    private static MolangException fail(MolangException.Reason reason,String message) { return new MolangException(reason,message); }
}
