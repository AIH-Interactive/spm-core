package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import java.util.*;
import java.util.function.DoubleSupplier;
import java.util.function.ToDoubleFunction;

/** Per-instance Legacy expression state. Call once per logical tick, then resample with the same tick. */
public final class LegacySession implements AutoCloseable {
    private final ModelAsset.Lease lease;
    private final ResourceBudget.Reservation reservation;
    private final DoubleSupplier suppliedRandom;
    private final Map<String,ScalarExpression.Node> variables = new LinkedHashMap<>();
    private final Map<String,ScalarExpression.Node> updates = new LinkedHashMap<>();
    private final Set<String> flags = new HashSet<>();
    private final Map<String,ScalarExpression.Node> compiled = new HashMap<>();
    private Map<String,Double> current = new LinkedHashMap<>(), previous;
    private Map<String,Double> variablesNow = Map.of();
    private record Selector(ScalarExpression.Node expression,String directory) {}
    private final Map<Integer,Selector> selectors=new LinkedHashMap<>();
    private Map<Integer,Optional<ResourceKey>> textures=Map.of();
    private long last;
    private boolean started,closed;
    private Map<Integer,Spring> springs = Map.of();
    private record Spring(double position,double velocity) {
        Spring advance(double target,double[] params,int axis) {
            double force=(target-position)*(params[0]+params[1])/16;
            double drag=Math.max(0,Math.min(1,params[2]));
            double v=(velocity+force-(axis==1?params[4]/20:0))*drag;
            return new Spring(ScalarExpression.finite(position+v/20),v);
        }
    }

    public LegacySession(ModelAsset asset,ResourceBudget budget) {
        this(asset,budget,null);
    }

    /**
     * Creates a session whose {@code random()} calls read from the supplied source. A {@code null}
     * source keeps the deterministic per-tick stream. The source is not called during construction;
     * one advancing tick calls it in evaluation order, while resampling that tick does not advance it.
     */
    public LegacySession(ModelAsset asset,ResourceBudget budget,DoubleSupplier random) {
        suppliedRandom=random;
        lease=asset.acquire();
        try {
            var doc=lease.document();
            if (!doc.sourceFormat().equals("cpm-legacy")) throw new IllegalArgumentException("Expected Legacy");
            var root=doc.metadata();
            long credits=1024L+512L*doc.skeleton().boneCount();
            for (String field : List.of("variables","tickVars","bones"))
                credits=Math.addExact(credits,estimate(root.get(field)));
            reservation=budget.reserve(credits);
            try {
                if (root.get("variables") instanceof JsonObject vars)
                    vars.values().forEach((name,value)->variables.put(name,compile(value)));
                if (root.get("tickVars") instanceof JsonObject ticks) {
                    for (var item : ticks.values().entrySet()) {
                        String key=item.getKey();
                        if (!(item.getValue() instanceof JsonArray a) || a.values().size()!=3 ||
                                !(a.values().get(0) instanceof JsonString type))
                            throw new IllegalArgumentException("Invalid tick variable "+key);
                        if (type.value().equalsIgnoreCase("bool") || type.value().equalsIgnoreCase("boolean"))
                            flags.add(key);
                        double initial=compile(a.values().get(1)).eval(k->current.getOrDefault(k,0d));
                        current.put(key,normalize(key,initial));
                        updates.put(key,compile(a.values().get(2)));
                    }
                }
                previous=current;
                var definitions=((JsonArray)root.get("bones")).values();
                String[] keys=new String[doc.skeleton().boneCount()];
                for (int index:doc.skeleton().evaluationOrder()) {
                    if (index>=definitions.size()) continue;
                    var bone=(JsonObject)definitions.get(index);
                    if (bone.get("texture") instanceof JsonString name) keys[index]=name.value();
                    else {
                        int parent=doc.skeleton().parent(index);
                        if (bone.containsKey("scale")) parent=doc.skeleton().parent(parent);
                        if (parent>=0) keys[index]=keys[parent];
                    }
                }
                for (var mesh:doc.meshes()) {
                    if (mesh.faces().isEmpty()) continue;
                    String key=keys[mesh.faces().get(0).boneIndex()];
                    if (key==null || !key.startsWith("if(")) continue;
                    var resources=doc.materials().get(mesh.materialIndex()).resources();
                    String path=resources.isEmpty()?"":resources.get(0).path();
                    selectors.put(mesh.materialIndex(),new Selector(compiled.computeIfAbsent(key,ScalarExpression::compile),
                            path.substring(0,path.lastIndexOf('/')+1)));
                }
            } catch (RuntimeException | Error e) { reservation.close(); throw e; }
        } catch (RuntimeException | Error e) { lease.close(); throw e; }
    }

    private static long estimate(JsonValue value) {
        long bytes=128;
        if (value instanceof JsonString s) bytes+=64L*s.value().length();
        if (value instanceof JsonArray a) for(var item:a.values()) bytes=Math.addExact(bytes,estimate(item));
        if (value instanceof JsonObject obj) for(var item:obj.values().values()) bytes=Math.addExact(bytes,estimate(item));
        return bytes;
    }

    private double normalize(String name,double value) { return flags.contains(name)?(value!=0?1:0):value; }
    private ScalarExpression.Node compile(JsonValue value) {
        if (value instanceof JsonNumber n) return ctx->n.value();
        if (value instanceof JsonBoolean b) return ctx->b.value()?1:0;
        if (value instanceof JsonString s) return compiled.computeIfAbsent(s.value(),ScalarExpression::compile);
        throw new IllegalArgumentException("Expected scalar expression");
    }

    private double channel(JsonValue value,double fallback,ToDoubleFunction<String> env) {
        return value==null?fallback:compile(value).eval(env);
    }
    private double axis(JsonObject obj,String key,int axis,double fallback,ToDoubleFunction<String> env) {
        if (obj.get(key)==null) return fallback;
        if (!(obj.get(key) instanceof JsonArray a) || a.values().size()!=3)
            throw new IllegalArgumentException("Expected 3 components for "+key);
        return channel(a.values().get(axis),fallback,env);
    }
    private static int rgba(double channel) { return (int)Math.round(Math.max(0,Math.min(1,channel))*255); }

    /** Selected resources by material. Empty values denote the host player skin. */
    public synchronized Map<Integer,Optional<ResourceKey>> textureOverrides() { return textures; }

    public synchronized BonePose sample(long tick,double partial,Map<String,Double> inputs,CancellationToken token) {
        if (closed) throw new IllegalStateException("Closed Legacy session");
        if (!Double.isFinite(partial) || partial<0 || partial>1 || (started && tick<last))
            throw new IllegalArgumentException("Invalid sample time");
        token.check();
        boolean advance=!started || tick!=last;
        var old=advance?current:previous;
        var next=new LinkedHashMap<>(current);
        var nextSprings=new HashMap<>(springs);
        var env=new HashMap<String,Double>(inputs);
        DoubleSupplier draw = suppliedRandom != null ? suppliedRandom
                : ((DoubleSupplier) new SplittableRandom(tick)::nextDouble);
        ToDoubleFunction<String> get=name->{
            if (name.equals("$random")) return draw.getAsDouble();
            Double value=env.get(name);
            // An unregistered namespaced item must not match an empty inventory slot.
            if (value==null && name.startsWith("item.") && name.indexOf(':')>=0)
                return name.equals("item.minecraft:air")?0:-1;
            int dot=name.indexOf('.');
            if (value==null && dot>=0) value=env.get(name.substring(dot+1));
            if (value==null) value=env.get("tvl."+name);
            return value==null?0:value;
        };
        current.forEach((k,v)->{
            env.put(k,v);
            env.put("tvl."+k,previous.get(k));
            env.put("tvc."+k,v);
            env.put("tvp."+k,v);
            env.put("tv."+k,v);
        });
        Map<String,Double> variableValues = advance ? new LinkedHashMap<>() : variablesNow;
        if (advance) variables.forEach((key,node)->{ token.check(); double value=node.eval(get); variableValues.put(key,value); env.put(key,value); env.put("var."+key,value); });
        if (advance) updates.forEach((key,node)->{
            token.check();
            double v=normalize(key,node.eval(get));
            next.put(key,v);
            env.put("tvl."+key,current.get(key));
            env.put(key,v);
            env.put("tvc."+key,v);
            env.put("tvp."+key,v);
        });
        next.forEach((key,v)->{
            env.put("tvl."+key,old.get(key));
            env.put("tv."+key,flags.contains(key)?v:old.get(key)+(v-old.get(key))*partial);
        });
        // Variables are evaluated once per advancing tick, before tickVars. Resampling reuses that
        // snapshot, so a random() inside a variable neither advances twice nor changes on re-read.
        if (!advance) variablesNow.forEach((key,value)->{ env.put(key,value); env.put("var."+key,value); });
        var doc=lease.document();
        var skeleton=doc.skeleton();
        var bones=((JsonArray)doc.metadata().get("bones")).values();
        int n=skeleton.boneCount();
        float[] r=new float[n*3],t=new float[n*3],s=new float[n*3];
        int[] glow=new int[n],colors=new int[n];
        boolean[] hidden=new boolean[n];
        // Pass 1: evaluate anchor & scale-wrapper bones so every bone expression can read anchor.*.
        for (int i=bones.size();i<n;i++) {
            token.check();
            String boneName=skeleton.names().get(i);
            if (boneName.startsWith(LegacyTransform.SCALE)) {
                colors[i]=-1;
                glow[i]=255;
                continue;
            }
            String prefix="anchor."+boneName+".";
            var overrides=doc.metadata().get("skeleton") instanceof JsonObject o?o:null;
            String key=overrides!=null && overrides.containsKey(boneName)?boneName:boneName.replace("_overlay","")+"_all";
            for(int j=0;j<3;j++) {
                s[i*3+j]=1;
                r[i*3+j]=(float)get.applyAsDouble(prefix+"rotation."+"xyz".charAt(j));
                t[i*3+j]=(float)get.applyAsDouble(prefix+"position."+"xyz".charAt(j));
                if (overrides!=null && overrides.containsKey(key))
                    t[i*3+j]+=(float)((axis(overrides,key,j,0,get)+(j==1?24:0))/16-skeleton.pivot(i,j));
            }
            // Publish anchor channels in CPM author units for child expressions (e.g. left_arm.ry).
            env.putIfAbsent(boneName+".rx",-Math.toDegrees(r[i*3]));
            env.putIfAbsent(boneName+".ry",-Math.toDegrees(r[i*3+1]));
            env.putIfAbsent(boneName+".rz",Math.toDegrees(r[i*3+2]));
            env.putIfAbsent(boneName+".tx",t[i*3]*16d);
            env.putIfAbsent(boneName+".ty",t[i*3+1]*16d);
            env.putIfAbsent(boneName+".tz",t[i*3+2]*16d);
            env.putIfAbsent(boneName+".sx",1d);
            env.putIfAbsent(boneName+".sy",1d);
            env.putIfAbsent(boneName+".sz",1d);
            env.putIfAbsent(boneName+".visible",1d);
            colors[i]=-1;
            glow[i]=255;
        }
        // Pass 2: evaluate authored bones in declaration order (siblings with scale wrappers stay ordered).
        for (int i=0;i<bones.size();i++) {
            token.check();
            var bone=(JsonObject)bones.get(i);
            String boneName=skeleton.names().get(i);
            int parent=skeleton.parent(i);
            double[] authorPos=new double[3], authorRot=new double[3], authorScale={1,1,1};
            for (int j=0;j<3;j++) {
                double bind=skeleton.pivot(i,j)-(parent<0?0:skeleton.pivot(parent,j));
                authorPos[j]=axis(bone,"position",j,0,get);
                t[i*3+j]=(float)(authorPos[j]/16-bind);
                authorRot[j]=axis(bone,"rotation",j==2?2:1-j,0,get);
                r[i*3+j]=(float)Math.toRadians(authorRot[j]);
                s[i*3+j]=1;
                if (bone.containsKey("scale")) {
                    authorScale[j]=axis(bone,"scale",j,1,get);
                    s[parent*3+j]=(float)authorScale[j];
                }
                colors[i]|=rgba(axis(bone,"color",j,1,get))<<(8*j);
            }
            if (bone.get("physics") instanceof JsonArray physics && !physics.values().isEmpty()) {
                if (physics.values().size()!=5) throw new IllegalArgumentException("Expected five physics channels");
                double[] params=new double[5];
                for(int k=0;k<5;k++) params[k]=channel(physics.values().get(k),0,get);
                for(int j=0;j<3;j++) {
                    int index=3*i+j;
                    var state=springs.getOrDefault(index,new Spring(Math.toDegrees(r[index]),0));
                    if (advance) state=state.advance(Math.toDegrees(r[index]),params,j==2?2:1-j);
                    nextSprings.put(index,state);
                    authorRot[j]=state.position();
                    r[index]=(float)Math.toRadians(authorRot[j]);
                }
            }
            r[i*3]=-r[i*3];
            r[i*3+1]=-r[i*3+1];
            LegacyTransform.rotate(skeleton,i,r,t);
            colors[i]|=rgba(channel(bone.get("alpha"),1,get))<<24;
            hidden[i]=channel(bone.get("visible"),1,get)==0;
            glow[i]=channel(bone.get("emissive"),0,get)!=0?15:255;
            env.put(boneName+".rx",authorRot[0]);
            env.put(boneName+".ry",authorRot[1]);
            env.put(boneName+".rz",authorRot[2]);
            env.put(boneName+".tx",authorPos[0]);
            env.put(boneName+".ty",authorPos[1]);
            env.put(boneName+".tz",authorPos[2]);
            env.put(boneName+".sx",authorScale[0]);
            env.put(boneName+".sy",authorScale[1]);
            env.put(boneName+".sz",authorScale[2]);
            env.put(boneName+".visible",hidden[i]?0d:1d);
        }
        var selected=new LinkedHashMap<Integer,Optional<ResourceKey>>();
        selectors.forEach((index,selector)->{
            token.check();
            String symbol=LegacyTexture.select(doc.metadata(),selector.expression,
                    name->name.startsWith("item.") && !env.containsKey(name)?-1:get.applyAsDouble(name));
            selected.put(index,symbol.equals("tex.skin")?Optional.empty():
                    Optional.of(new ResourceKey(selector.directory+symbol.substring(4)+".png")));
        });
        var frame=new BonePose(r,t,s,hidden,new boolean[n],glow,colors);
        token.check();
        textures=Map.copyOf(selected);
        previous=old;
        current=next;
        springs=nextSprings;
        variablesNow = Map.copyOf(variableValues);
        last=tick;
        started=true;
        return frame;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        selectors.clear();
        textures=Map.of();
        compiled.clear();
        variables.clear();
        updates.clear();
        flags.clear();
        previous=current=Map.of();
        variablesNow=Map.of();
        springs=Map.of();
        lease.close();
        reservation.close();
    }
}
