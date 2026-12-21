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
    private record Item(boolean empty,double id,String name) implements JsProgram.Handle {}
    private record Motion(double strength,double damping,double gravity) {}
    private record Spring(double angle,double speed) {}
    private Map<Integer,Motion> motions=Map.of();
    private Map<Integer,Spring> springs=Map.of();
    private final Map<Long,String> itemNames;
    private static final List<String> SLOTS=List.of("head","body","left_arm","right_arm","left_leg","right_leg",
            "builtin_boots_left_left_leg","builtin_boots_right_right_leg","builtin_cape_body",
            "builtin_chestplate_body_body","builtin_chestplate_left_left_arm","builtin_chestplate_right_right_arm",
            "builtin_elytra_none","builtin_item_left_left_arm","builtin_item_right_right_arm",
            "builtin_leggings_body_body","builtin_leggings_left_left_leg","builtin_leggings_right_right_leg",
            "builtin_helmet_head_head");
    private BonePose slots=BonePose.identity(SLOTS.size());
    private Frame authored,frame;
    private Map<String,ResourceKey> partTextures=Map.of();
    /** Paths relative to the package entry, keyed by the script's part name. */
    public synchronized Map<String,ResourceKey> partTextures() {return partTextures;}

    /** Virtual equipment channels are separate from the geometry rig. */
    public synchronized BonePose equipmentPose() {
        if (closed) throw new IllegalStateException("Closed");
        return slots;
    }
    public static List<String> equipmentNames() {return SLOTS;}
    private long lastTick,lastSample;
    private boolean closed;

    public RemakeSession(ModelAsset asset,String source,ResourceBudget budget) {
        this(asset,source,budget,Map.of());
    }

    public RemakeSession(ModelAsset asset,String source,ResourceBudget budget,Map<Long,String> itemNames) {
        this.itemNames=Map.copyOf(itemNames);
        lease=asset.acquire();
        try {
            var doc=lease.document();
            if (!doc.sourceFormat().equals("cpm-remake")) throw new IllegalArgumentException("Expected Remake");
            int n=doc.skeleton().boneCount();
            credits=budget.reserve(4096L+(n+SLOTS.size())*1024L+source.length()*96L);
            try {
                program=new JsProgram(source);
                for (int i=0;i<n;i++) {
                    String name=doc.skeleton().names().get(i);
                    names.put(name,new Bone(i));
                    names.putIfAbsent(name.substring(name.indexOf('/')+1),new Bone(i));
                }
                for(int i=0;i<SLOTS.size();i++) names.putIfAbsent(SLOTS.get(i),new Bone(n+i));
                authored=frame=new Frame(doc.bindPose(),"",Map.of());
            } catch (RuntimeException|Error e) {credits.close();throw e;}
        } catch (RuntimeException|Error e) {lease.close();throw e;}
    }

    /** The sample identifier must change whenever the interpolated host input changes. */
    public synchronized Frame sample(long tick,long sample,Map<String,Double> inputs,CancellationToken token) {
        if (closed) throw new IllegalStateException("Session closed");
        token.check();
        if (globals!=null && tick<lastTick) throw new IllegalArgumentException("Time went backwards");
        if (globals!=null && tick==lastTick && sample==lastSample) return frame;
        var draft=new Draft(authored,inputs,lease.document().skeleton(),tick);
        var calls=new ArrayList<String>();
        if (globals==null) calls.add("init");
        calls.add("update");
        if (globals==null || tick!=lastTick) calls.add("tick");
        var updated=program.evaluate(globals,draft,List.of(Receiver.ENTITY,Receiver.MODEL),calls,token);
        var raw=draft.finish();
        var next=draft.simulate(tick,token);
        var nextTextures=Map.copyOf(draft.overrides);
        var nextSlots=draft.pose(draft.rig.boneCount(),SLOTS.size());
        token.check();
        partTextures=nextTextures;
        slots=nextSlots;
        authored=raw;
        motions=draft.settings;
        springs=draft.states;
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
        final long tick;
        final Map<String,ResourceKey> overrides=new HashMap<>(partTextures);
        final Map<Integer,Motion> settings=new HashMap<>(motions);
        final Map<Integer,Spring> states=new HashMap<>(springs);

        Draft(Frame frame,Map<String,Double> inputs,Skeleton rig,long tick) {
            this.tick=tick;
            this.inputs=Map.copyOf(inputs);
            this.rig=rig;
            var pose=frame.pose();
            int n=rig.boneCount(),total=n+SLOTS.size();
            r=Arrays.copyOf(pose.rotations(),3*total);
            t=Arrays.copyOf(pose.translations(),3*total);
            s=Arrays.copyOf(pose.scales(),3*total);
            hidden=Arrays.copyOf(pose.ownHidden(),total);
            children=Arrays.copyOf(pose.childrenHidden(),total);
            glow=Arrays.copyOf(pose.glow(),total);
            colors=Arrays.copyOf(pose.colorsRgba(),total);
            System.arraycopy(slots.rotations(),0,r,3*n,3*SLOTS.size());
            System.arraycopy(slots.translations(),0,t,3*n,3*SLOTS.size());
            System.arraycopy(slots.scales(),0,s,3*n,3*SLOTS.size());
            System.arraycopy(slots.ownHidden(),0,hidden,n,SLOTS.size());
            System.arraycopy(slots.glow(),0,glow,n,SLOTS.size());
            System.arraycopy(slots.colorsRgba(),0,colors,n,SLOTS.size());
            texture=frame.texture();
            densities=new HashMap<>(frame.densities());
        }
        BonePose pose(int start,int count) {
            int end=start+count;
            return new BonePose(Arrays.copyOfRange(r,3*start,3*end),Arrays.copyOfRange(t,3*start,3*end),
                    Arrays.copyOfRange(s,3*start,3*end),Arrays.copyOfRange(hidden,start,end),
                    Arrays.copyOfRange(children,start,end),Arrays.copyOfRange(glow,start,end),
                    Arrays.copyOfRange(colors,start,end));
        }
        Frame finish() { return new Frame(pose(0,rig.boneCount()),texture,densities); }

        Frame simulate(long now,CancellationToken token) {
            double dt=globals==null || now-lastTick>5 || now-lastTick<0?.05:(now-lastTick)*.05;
            settings.forEach((index,motion)->{
                token.check();
                for(int j=0;j<3;j++) {
                    int k=index*3+j;
                    double unit=j==2?1:-1;
                    double target=Math.toDegrees(r[k])*unit;
                    Spring prior=states.getOrDefault(k,new Spring(target,0));
                    double acceleration=(target-prior.angle)*motion.strength*1.25-(j==1?motion.gravity:0);
                    double speed=(prior.speed+dt*acceleration)*motion.damping;
                    double angle=prior.angle+speed*dt;
                    if (!Double.isFinite(angle)) throw new IllegalArgumentException("Invalid spring");
                    states.put(k,new Spring(angle,speed));
                    r[k]=(float)(unit*Math.toRadians(angle));
                }
            });
            if (inputs.keySet().stream().noneMatch(key->key.startsWith("anchor."))) return finish();
            for (int i=0;i<rig.boneCount();i++) {
                token.check();
                if (rig.parent(i)>=0) continue;
                String prefix="anchor."+rig.names().get(i)+".";
                for (int axis=0;axis<3;axis++) {
                    String suffix="xyz".substring(axis,axis+1);
                    r[i*3+axis]+=(float)input(prefix+"rotation."+suffix,0);
                    t[i*3+axis]+=(float)input(prefix+"position."+suffix,0);
                }
            }
            return finish();
        }

        private double input(String key,double fallback) {
            double value=inputs.getOrDefault(key,fallback);
            if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid input "+key);
            return value;
        }

        private Object entity(String method,List<Object> args) {
            if (method.equals("getInput")) return input(text(args),0);
            if (method.equals("getPose")) {
                if (input("pose_sleeping",0)!=0) return "sleeping";
                if (input("pose_swimming",0)!=0) return "swimming";
                if (input("pose_fall_flying",0)!=0) return "elytra_flying";
                if (input("is_crouching",0)!=0) return "crouching";
                if (input("pose_spin_attack",0)!=0) return "trident_attacking";
                return "standing";
            }
            String slot=switch(method) {
                case "getMainHandItem" -> "main_hand";
                case "getOffHandItem" -> "off_hand";
                case "getRightHandItem" -> "right_hand";
                case "getLeftHandItem" -> "left_hand";
                case "getHelmetItem" -> "helmet";
                case "getChestplateItem" -> "chestplate";
                case "getLeggingsItem" -> "leggings";
                case "getBootsItem" -> "boots";
                case "getInventoryItem" -> "inventory_"+(int)arg(args,0);
                default -> null;
            };
            if (slot!=null) {
                double id=input(slot+(slot.endsWith("_hand")?"_item_id":"_id"),0);
                return new Item(input(slot+"_empty",1)!=0,id,itemNames.getOrDefault(Math.round(id),"minecraft:air"));
            }
            boolean flag=method.startsWith("is");
            if (!flag && !method.startsWith("get")) throw new IllegalArgumentException("Unknown entity query");
            String name=flag?method:method.substring(3);
            StringBuilder key=new StringBuilder();
            for (int i=0;i<name.length();i++) {
                char ch=name.charAt(i);
                if (i>0 && Character.isUpperCase(ch)) key.append('_');
                key.append(Character.toLowerCase(ch));
            }
            String direct=method;
            if (method.equals("isCustomKeyDown")) {
                int index=args.isEmpty()?0:(int)arg(args,0);
                key=new StringBuilder("custom_key_down_"+index);
                direct+="."+index;
            } else if (!args.isEmpty()) direct+="."+(args.get(0) instanceof String?text(args):(int)arg(args,0));
            double value=input(direct,input(key.toString(),method.equals("getAge")?tick+input("partial",0):method.equals("getScale")?1:0));
            if (flag) return value!=0;
            return value;
        }

        @Override public Object call(JsProgram.Handle receiver,String method,List<Object> args) {
            if (receiver==Receiver.ENTITY) return entity(method,args);
            if (receiver instanceof Item item) return switch(method) {
                case "isEmpty" -> item.empty;
                case "getId" -> item.id;
                case "getItem" -> item.name;
                default -> throw new IllegalArgumentException("Unknown item method");
            };
            if (receiver==Receiver.MODEL) return switch(method) {
                case "getBone" -> names.get(text(args));
                case "setTexture" -> {
                    String value=text(args.size()>1?args.subList(1,2):args);
                    ResourceKey key=new ResourceKey(value.endsWith(".png")?value:value+".png");
                    texture=key.path();
                    if (args.size()>1) {
                        String part=text(args);
                        if (!overrides.containsKey(part) && overrides.size()>=256)
                            throw new IllegalArgumentException("Texture override limit");
                        overrides.put(part,key);
                    }
                    yield null;
                }
                case "getParticle" -> new Particle(text(args));
                case "isFirstPerson" -> input("isFirstPerson",input("is_first_person",0))!=0;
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
                case "physicalize":
                    if (args.size()>=5) {
                        arg(args,3);
                        settings.put(i,new Motion(arg(args,0)+arg(args,1),
                                Math.min(1,Math.max(0,arg(args,2))),arg(args,4)));
                    } else settings.putIfAbsent(i,new Motion(0,0,0));
                    return null;
                case "setScale":
                    for (int j=0;j<3 && (args.size()==1 || j<args.size());j++)
                        s[3*i+j]=(float)arg(args,args.size()==1?0:j);
                    return null;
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
                        double rest=i>=rig.boneCount()?0:rig.pivot(i,j)-(rig.parent(i)<0?0:rig.pivot(rig.parent(i),j));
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
        authored=frame=null;
        partTextures=Map.of();
        slots=null;
        springs=Map.of();
        motions=Map.of();
        globals=null;
        program=null;
        names.clear();
        lease.close();
        credits.close();
    }
}
