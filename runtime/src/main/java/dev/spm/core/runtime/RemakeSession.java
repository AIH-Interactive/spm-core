package dev.spm.core.runtime;

import dev.spm.core.api.*;
import dev.spm.core.js.JsProgram;
import java.util.*;

/** One script instance per model. The host supplies authorised source and read-only entity inputs. */
public final class RemakeSession implements AutoCloseable {
    private enum Receiver implements JsProgram.Handle { ENTITY, MODEL }
    private record Bone(int index) implements JsProgram.Handle {}
    private record Particle(String id) implements JsProgram.Handle {}
    public record Frame(BonePose pose,String texture,Map<String,Double> densities) {
        public Frame { densities=Map.copyOf(densities); }
    }

    private final ModelAsset.Lease lease;
    private final ResourceBudget.Reservation credits;
    private final Map<String,Bone> names=new HashMap<>();
    private JsProgram program;
    private Map<String,Object> globals;
    private Frame frame;
    private long lastTick,lastSample;
    private boolean closed;

    public RemakeSession(ModelAsset asset,String source,ResourceBudget budget) {
        lease=asset.acquire();
        try {
            var doc=lease.document();
            if (!doc.sourceFormat().equals("cpm-remake")) throw new IllegalArgumentException("Expected Remake");
            int n=doc.skeleton().boneCount();
            credits=budget.reserve(4096L+n*1024L+source.length()*96L);
            try {
                program=new JsProgram(source);
                for (int i=0;i<n;i++) {
                    String name=doc.skeleton().names().get(i);
                    names.put(name,new Bone(i));
                    names.putIfAbsent(name.substring(name.indexOf('/')+1),new Bone(i));
                }
                frame=new Frame(doc.bindPose(),"",Map.of());
            } catch (RuntimeException|Error e) {credits.close();throw e;}
        } catch (RuntimeException|Error e) {lease.close();throw e;}
    }

    /** The sample identifier must change whenever the interpolated host input changes. */
    public synchronized Frame sample(long tick,long sample,Map<String,Double> inputs,CancellationToken token) {
        if (closed) throw new IllegalStateException("Session closed");
        token.check();
        if (globals!=null && tick<lastTick) throw new IllegalArgumentException("Time went backwards");
        if (globals!=null && tick==lastTick && sample==lastSample) return frame;
        var draft=new Draft(frame,inputs,lease.document().skeleton());
        var calls=new ArrayList<String>();
        if (globals==null) calls.add("init");
        if (globals==null || tick!=lastTick) calls.add("tick");
        calls.add("update");
        var updated=program.evaluate(globals,draft,List.of(Receiver.ENTITY,Receiver.MODEL),calls,token);
        var next=draft.finish();
        token.check();
        globals=updated;
        frame=next;
        lastTick=tick;
        lastSample=sample;
        return next;
    }

    private static double arg(List<Object> args,int i) {
        if (i<args.size()) {
            Object value=args.get(i);
            if (value instanceof Boolean b) return b?1:0;
            if (value instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        }
        throw new IllegalArgumentException("Expected finite argument "+i);
    }
    private static String text(List<Object> args) {
        if (args.isEmpty() || !(args.get(0) instanceof String s) || s.isBlank())
            throw new IllegalArgumentException("Expected nonempty string");
        return s;
    }

    private final class Draft implements JsProgram.Host {
        final Map<String,Double> inputs,densities;
        final Skeleton rig;
        final float[] r,t,s;
        final int[] glow,colors;
        final boolean[] hidden,children;
        String texture;

        Draft(Frame frame,Map<String,Double> inputs,Skeleton rig) {
            this.inputs=Map.copyOf(inputs);
            this.rig=rig;
            var pose=frame.pose();
            r=pose.rotations();t=pose.translations();s=pose.scales();
            hidden=pose.ownHidden();children=pose.childrenHidden();
            glow=pose.glow();colors=pose.colorsRgba();
            texture=frame.texture();
            densities=new HashMap<>(frame.densities());
        }
        Frame finish() {return new Frame(new BonePose(r,t,s,hidden,children,glow,colors),texture,densities);}

        @Override public Object call(JsProgram.Handle receiver,String method,List<Object> args) {
            if (receiver==Receiver.ENTITY) {
                if (!method.startsWith("get") && !method.startsWith("is"))
                    throw new IllegalArgumentException("Unknown entity method");
                String key=method;
                if (!args.isEmpty()) key+="."+(args.get(0) instanceof String ? text(args):Integer.toString((int)arg(args,0)));
                if (!inputs.containsKey(key)) throw new IllegalArgumentException("Missing entity input "+key);
                double value=inputs.get(key);
                if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid query value");
                if (method.startsWith("is")) return value!=0;
                return value;
            }
            if (receiver==Receiver.MODEL) return switch(method) {
                case "getBone" -> names.get(text(args));
                case "setTexture" -> {texture=new ResourceKey(text(args)).path();yield null;}
                case "getParticle" -> new Particle(text(args));
                case "isFirstPerson" -> inputs.getOrDefault("isFirstPerson",0d)!=0;
                default -> throw new IllegalArgumentException("Unknown model method "+method);
            };
            if (receiver instanceof Particle p) {
                if (method.equals("getDensity")) return densities.getOrDefault(p.id(),0d);
                if (method.equals("setDensity")) {
                    double value=arg(args,0);
                    if (value<0 || value>10000 || densities.size()>=256 && !densities.containsKey(p.id()))
                        throw new IllegalArgumentException("Particle density limit");
                    densities.put(p.id(),value);
                    return null;
                }
                throw new IllegalArgumentException("Unknown particle method");
            }
            int i=((Bone)receiver).index();
            switch(method) {
                case "isVisible": return !hidden[i];
                case "setVisible": hidden[i]=arg(args,0)==0;return null;
                case "setEmissive": glow[i]=arg(args,0)!=0?15:255;return null;
                case "setColor":
                    if (args.size()!=3 && args.size()!=4) throw new IllegalArgumentException("Expected RGB or RGBA");
                    for (int c=0;c<args.size();c++) color(i,c,arg(args,c));
                    return null;
                case "setAlpha": color(i,3,arg(args,0));return null;
                default: break;
            }
            boolean get=method.startsWith("get"), add=method.startsWith("add");
            if (!get && !add && !method.startsWith("set")) throw new IllegalArgumentException(method);
            String field=method.substring(3);
            if (field.startsWith("Color") && field.length()==6 && !add) {
                int c="RGBA".indexOf(field.charAt(5));
                if (c<0) throw new IllegalArgumentException(method);
                if (get) return ((colors[i]>>>(8*c))&255)/255d;
                color(i,c,arg(args,0));
                return null;
            }
            int axis=field.isEmpty()?-1:"XYZ".indexOf(field.charAt(field.length()-1));
            if (axis>=0) field=field.substring(0,field.length()-1);
            if (get && axis<0) throw new IllegalArgumentException(method);
            for (int j=0;j<3;j++) {
                if (axis>=0 && axis!=j) continue;
                int k=i*3+j;
                double sign=j==2?1:-1;
                double value=get?0:arg(args,axis>=0?0:j);
                switch(field) {
                    case "Rotation" -> {
                        if (get) return sign*Math.toDegrees(r[k]);
                        r[k]=(float)((add?r[k]:0)+sign*Math.toRadians(value));
                    }
                    case "Position" -> {
                        double rest=rig.pivot(i,j)-(rig.parent(i)<0?0:rig.pivot(rig.parent(i),j));
                        double unit=j==0?-16:16;
                        if (get) return (rest+t[k])*unit;
                        t[k]=(float)((add?t[k]:-rest)+value/unit);
                    }
                    case "Scale" -> {
                        if (get) return (double)s[k];
                        s[k]=(float)((add?s[k]:0)+value);
                    }
                    default -> throw new IllegalArgumentException(method);
                }
            }
            return null;
        }
        private void color(int i,int c,double value) {
            int shift=8*c;
            int component=(int)Math.round(255*Math.max(0,Math.min(1,value)));
            colors[i]=(colors[i]&~(255<<shift))|(component<<shift);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        frame=null;
        globals=null;
        program=null;
        names.clear();
        lease.close();
        credits.close();
    }
}
