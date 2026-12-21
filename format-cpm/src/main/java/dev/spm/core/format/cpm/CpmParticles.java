package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.util.*;
import java.util.function.ToDoubleFunction;

/** Per-instance logical tick scheduler. Hosts own all particle rendering and registry lookups. */
public final class CpmParticles implements AutoCloseable {
    public record Vector(double x,double y,double z) {}
    public record Spawn(String effect,String parent,Vector position,Vector velocity,double speed,int lifetime) {}
    private record Emitter(String name,String parent,String effect,JsonObject data) {}
    private final List<Emitter> emitters=new ArrayList<>();
    private final ModelAsset.Lease lease;
    private final ResourceBudget.Reservation credits;
    private double[] fractions;
    private boolean started,closed;
    private long last;

    public CpmParticles(ModelAsset asset,ResourceBudget budget) {
        lease=asset.acquire();
        try {
            var doc=lease.document();
            boolean legacy=doc.sourceFormat().equals("cpm-legacy");
            if (!legacy && !doc.sourceFormat().equals("cpm-remake")) throw new IllegalArgumentException("Expected CPM");
            var root=doc.metadata();
            if (!legacy) collect("none",root.get("particles"));
            if (root.get(legacy?"bones":"$spm.boneEmitters") instanceof JsonArray bones)
                for (var value:bones.values()) if (value instanceof JsonObject bone)
                    collect(text(bone,"id","none"),bone.get("particles"));
            fractions=new double[emitters.size()];
            credits=budget.reserve(1024L+512L*emitters.size()+256L*Math.min(1024,emitters.size()*32));
        } catch (RuntimeException|Error e) {lease.close();throw e;}
    }
    private static String text(JsonObject obj,String key,String fallback) {
        return obj.get(key) instanceof JsonString s?s.value():fallback;
    }
    private void collect(String parent,JsonValue data) {
        if (data instanceof JsonArray entries) {
            int i=0;
            for(var value:entries.values()) if (value instanceof JsonObject obj)
                add(parent,text(obj,"name","particle_"+i++),obj);
        } else if (data instanceof JsonObject entries) {
            entries.values().forEach((key,value)->{if(value instanceof JsonObject obj) add(parent,key,obj);});
        }
    }
    private void add(String parent,String name,JsonObject obj) {
        String effect=text(obj,"particle",text(obj,"effect",text(obj,"type",text(obj,"texture",""))));
        if (effect.isBlank()) return;
        if (emitters.size()>=1024) throw new IllegalArgumentException("Emitter limit");
        emitters.add(new Emitter(name,text(obj,"parent",parent),effect,obj));
    }
    private static double scalar(JsonValue value,double fallback,ToDoubleFunction<String> vars) {
        if (value instanceof JsonNumber number) return number.value();
        if (value instanceof JsonString expression)
            return ScalarExpression.finite(ScalarExpression.compile(expression.value()).eval(vars));
        return fallback;
    }
    private static JsonValue field(JsonObject obj,String primary,String alternate) {
        return obj.containsKey(primary)?obj.get(primary):obj.get(alternate);
    }
    private static Vector vector(JsonValue value,ToDoubleFunction<String> vars) {
        double[] xyz=new double[3];
        if(value instanceof JsonArray a)
            for(int i=0;i<Math.min(3,a.values().size());i++) xyz[i]=scalar(a.values().get(i),0,vars);
        return new Vector(xyz[0],xyz[1],xyz[2]);
    }

    /** Call once after a successful pose. Pass Remake frame densities as overrides. */
    public synchronized List<Spawn> tick(long tick,Map<String,Double> inputs,Map<String,Double> overrides,
                                         CancellationToken token) {
        if (closed) throw new IllegalStateException("Closed particle session");
        token.check();
        if (started && tick<last) throw new IllegalArgumentException("Time went backwards");
        if (started && tick==last) return List.of();
        double[] next=fractions.clone();
        var events=new ArrayList<Spawn>();
        ToDoubleFunction<String> vars=key->inputs.getOrDefault(key,0d);
        for(int i=0;i<emitters.size();i++) {
            token.check();
            Emitter emitter=emitters.get(i);
            var data=emitter.data;
            double rate=overrides.containsKey(emitter.name)?overrides.get(emitter.name)
                    :scalar(field(data,"rate","density"),0,vars);
            double total=next[i]+Math.max(0,ScalarExpression.finite(rate));
            next[i]=total-Math.floor(total);
            int count=Math.min(32,(int)total);
            if (count==0 || events.size()>=1024) continue;
            var pos=vector(field(data,"position","pos"),vars);
            var velocity=vector(field(data,"velocity","direction"),vars);
            double speed=scalar(data.get("speed"),0,vars);
            int life=(int)Math.max(1,Math.min(120000,Math.round(scalar(field(data,"lifetime","lifeSpan"),20,vars))));
            for(int j=0;j<count && events.size()<1024;j++)
                events.add(new Spawn(emitter.effect,emitter.parent,pos,velocity,speed,life));
        }
        var result=List.copyOf(events);
        token.check();
        fractions=next;
        last=tick;
        started=true;
        return result;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        emitters.clear();
        fractions=null;
        lease.close();
        credits.close();
    }
}
