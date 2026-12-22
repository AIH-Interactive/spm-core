package dev.spm.core.format.cpm;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import static dev.spm.core.format.cpm.StaticBoxes.vector;

/** Modern local V2 cube stream. Links and locked assets require a separate authorisation path. */
public final class CpmBinaryAdapter extends StaticCpmAdapter {
    private static final List<String> ROOTS=List.of("head","body","left_arm","right_arm","left_leg","right_leg","custom");
    private static final int MAX_BLOCK=16<<20;

    @Override public String formatId() { return "cpm-modern-binary"; }
    @Override public boolean supports(FormatHint hint) { return hint==FormatHint.AUTO; }
    @Override public boolean accepts(FormatHint hint,ResourceKey entry,ByteBuffer prefix) {
        if (!supports(hint)) return false;
        String path=entry.path().toLowerCase(Locale.ROOT);
        return path.endsWith(".cpmmodel") && prefix.hasRemaining() && prefix.get(prefix.position())==83 ||
                path.endsWith(".png") && prefix.remaining()>=8 && prefix.getLong(prefix.position())==SkinPayload.MAGIC;
    }
    @Override public boolean acceptsDocument(ImportRequest req,byte[] bytes,DocumentProbe probe) throws IOException {
        if (!accepts(req.hint(),req.source().entry(),ByteBuffer.wrap(bytes))) return false;
        if (bytes[0]==83) return true;
        if (bytes.length<33 || ByteBuffer.wrap(bytes).getInt(16)!=64) return false;
        var ticket=req.budget().reserve(262144);
        try {
            byte[] data=SkinPayload.extract(bytes,req.cancellation());
            if (data==null) return false;
            var stream=new ModernBlocks(data);
            stream.header();
            int count=0;
            while (true) {
                int type=stream.u8();
                var block=stream.block(MAX_BLOCK);
                if (type==0) {block.end();break;}
                count++;
            }
            stream.check();
            return count>0;
        } catch (IOException invalid) {
            return false;
        } finally {ticket.close();}
    }
    @Override String previewWarning() {
        return "Static local cubes only. Animation, vanilla anchors, tint, special UV modes and additional render effects are not evaluated.";
    }

    private static ModelImportException unsupported(ImportRequest req,String message) {
        return CpmPackage.failure(req.source().entry(),ImportErrorCode.UNSUPPORTED_FEATURE,message,null);
    }

    @Override ModelDocument decode(ImportRequest req,CpmPackage pack,BoundedJson.Quota quota,
                                   ImportTransaction tx) throws IOException {
        var source=req.source();
        try (var snapshot=InputSnapshot.read(req,source.entry(),source.resolver())) {
            byte[] bytes=snapshot.bytes();
            if (bytes.length==0) throw new EOFException();
            quota.charge(4L*bytes.length+4096);
            ModernBlocks stream, overflow=null, enclosing=null;
            String link=null;
            boolean checkedDefinition=false;
            String name="",description="";
            boolean png=bytes[0]!=83;
            if (png) {
                quota.charge(262144);
                var payload=SkinPayload.extract(bytes,req.cancellation());
                if(payload==null) throw new IOException("Missing CPM skin payload");
                stream=new ModernBlocks(payload);
            } else {
                var outer=new ModernBlocks(bytes);
                outer.header();
                name=outer.text();
                description=outer.text();
                stream=outer.block(65536);
                overflow=outer.block(MAX_BLOCK);
                if (overflow.remaining()!=0) link=outer.text();
                outer.block(MAX_BLOCK);
                outer.check();
                outer.end();
            }
            stream.header();
            int width=64,height=64;
            byte[] skin=png?bytes.clone():null;
            var boxes=new StaticBoxes(quota);
            var parts=new ArrayList<Part>();
            var effects=new ArrayList<ModernBlocks>();
            var effectBlocks=new ArrayList<ModernBlocks>();
            boolean found=false;
            var metadata=new LinkedHashMap<String,JsonValue>();
            metadata.put("name",new JsonString(name));
            metadata.put("description",new JsonString(description));
            var types=new ArrayList<JsonValue>();
            while (true) {
                req.cancellation().check();
                if (types.size()>=quota.policy.maxEntries())
                    throw new DecodeLimitException(ImportErrorCode.RESOURCE_LIMIT,"Too many model blocks");
                quota.charge(128);
                int kind=stream.u8();
                var block=stream.block(MAX_BLOCK);
                if (kind==0) {
                    block.end();
                    if (enclosing==null) break;
                    if (checkedDefinition) stream.check();
                    stream.end();
                    stream=enclosing;
                    enclosing=null;
                    continue;
                }
                types.add(new JsonNumber(kind));
                switch(kind) {
                    case 8 -> {
                        byte[] raw=block.copy();
                        effects.add(new ModernBlocks(raw));
                        effectBlocks.add(new ModernBlocks(raw));
                    }
                    case 9 -> throw unsupported(req,"UUID-locked model requires authorised host resolution");
                    case 2,6,20 -> throw unsupported(req,"Template or external package requires host resolution");
                    case 3,4 -> {
                        if (found) throw new IOException("Duplicate definition");
                        enclosing=stream;
                        checkedDefinition=kind==4;
                        if (checkedDefinition) {
                            if (link==null || link.isEmpty() || !link.equals(block.text()))
                                throw unsupported(req,"Unresolved definition link");
                            block.end();
                            stream=overflow;
                            stream.header();
                            link=null;
                        } else stream=block;
                        cubes(stream,boxes,quota,true,parts);
                        found=true;
                    }
                    case 5,17 -> {
                        int sheet=kind==5?0:block.u8();
                        if (sheet==0) {
                            width=block.i16();height=block.i16();
                            if(width<1 || height<1) throw new IOException("Invalid texture grid");
                            skin=block.block(MAX_BLOCK).copy();
                            block.end();
                        }
                    }
                    case 21 -> {
                        if (found) throw new IOException("Duplicate cube block");
                        cubes(block,boxes,quota,false,parts);
                        block.end();
                        found=true;
                    }
                    case 10 -> {
                        metadata.put("animations",new ModernLegacyAnimationCodec(quota,req.cancellation()).decode(block.copy()));
                    }
                    case 23 -> {
                        metadata.put("animations",new ModernAnimationCodec(quota,req.cancellation()).decode(block.copy()));
                    }
                    case 22 -> {
                        byte[] raw=block.copy();
                        var existing=metadata.get("rootInfo");
                        var roots=new ArrayList<JsonValue>();
                        if (existing instanceof JsonArray a) roots.addAll(a.values());
                        roots.add(ModernRootInfoCodec.decode(raw));
                        metadata.put("rootInfo",new JsonArray(roots));
                    }
                    default -> {
                        if (kind>23) throw unsupported(req,"Unknown model block "+kind);
                    }
                }
            }
            stream.check();
            if (!png) stream.end();
            if (link!=null) throw new IOException("Unused definition");
            if (!found) throw unsupported(req,"No local cube block");
            for (var effect:effects) {
                quota.cancellation.check();
                int type=effect.u8();
                if (type!=1 && type!=2 && type!=6) continue;
                int id=effect.integer()-10;
                if (id<0 || id>=parts.size()) continue;
                Part part=parts.get(id);
                if (type==2) part.hidden=true;
                else if (type==6) { part.u=effect.integer(); part.v=effect.integer(); }
                else { part.inflate=effect.i16()/682d; part.scale=effect.fixed(); }
                effect.end();
            }
            // All effect declarations are also retained in neutral JSON (no game objects). A malformed
            // effect that the historical geometry loop skipped still fails this full decode.
            metadata.put("renderEffects",ModernEffectsCodec.decode(effectBlocks,quota,req.cancellation()));
            for(int i=0;i<parts.size();i++) {
                quota.cancellation.check();
                parts.get(i).emit(boxes,i);
            }
            metadata.put("blocks",new JsonArray(types));
            var geometry=new CpmGeometry(quota);
            ResourceKey texture=skin==null?null:new ResourceKey("skin.png");
            boxes.append(geometry,width,height,texture);
            byte[] retained=skin;
            tx.resources(key->{
                if(!key.equals(texture)) throw new FileNotFoundException(key.path());
                return new ByteArrayInputStream(retained);
            });
            return geometry.finish(source.identity(),"cpm-modern",new JsonObject(metadata));
        } catch (InputSnapshot.InputLimitException e) {
            throw CpmPackage.failure(source.entry(),ImportErrorCode.INPUT_LIMIT,e.getMessage(),e);
        }
    }

    // A definition may be followed by overrides that refer back to cube ids.
    private static final class Part {
        String parent;
        JsonArray rotation;
        double[] pos,offset,size,scale;
        int u,v;
        double inflate;
        boolean mirror,hidden;

        void emit(StaticBoxes boxes,int index) throws IOException {
            var faces=new ArrayList<JsonValue>();
            if(size!=null) {
                if(scale!=null) for (int j=0;j<3;j++) size[j]*=scale[j];
                if(size[0]!=0 || size[1]!=0 || size[2]!=0) {
                    var origin=vector(-pos[0]-offset[0]-size[0],pos[1]+offset[1],pos[2]+offset[2]);
                    faces.add(boxes.box(origin,size,vector(u,v),inflate,mirror));
                }
            }
            boxes.bone("cube/"+index,parent,vector(-pos[0],pos[1],pos[2]),rotation,hidden,faces);
        }
    }

    private static void cubes(ModernBlocks in,StaticBoxes boxes,BoundedJson.Quota quota,boolean old,List<Part> parts) throws IOException {
        int count=in.integer();
        if (count>quota.policy.maxCollectionEntries() || count>quota.policy.maxObjects())
            throw new DecodeLimitException(ImportErrorCode.OBJECT_LIMIT,"CPM cube count");
        if (count>in.remaining()/11) throw new IOException("Truncated cube list");
        quota.charge(640L*count);
        var positions=new ArrayList<double[]>();
        var roots=new HashSet<String>();
        for (int i=0;i<count;i++) {
            quota.cancellation.check();
            int flags=old?1:in.u8();
            double[] dimensions=old?new double[]{in.u8()/10d,in.u8()/10d,in.u8()/10d}:null;
            int parent=old?-1:in.integer();
            double[] pos=old?in.fixed():in.xyz();
            double[] displacement=old?in.fixed():null;
            double unit=360d/65535;
            var rotation=vector(-in.i16()*unit,-in.i16()*unit,in.i16()*unit);
            if (old) parent=in.integer();
            String parentName;
            if(parent<ROOTS.size()) {
                parentName=ROOTS.get(parent);
                if(roots.add(parentName)) boxes.bone(parentName,null,vector(0,0,0),vector(0,0,0),false,List.of());
            } else {
                if(parent<10 || parent-10>=i) throw new IOException("Invalid cube parent");
                parentName="cube/"+(parent-10);
                for(int j=0;j<3;j++) pos[j]+=positions.get(parent-10)[j];
            }
            positions.add(pos);
            Part part=new Part();
            part.rotation=rotation;
            part.pos=pos;
            part.parent=parentName;
            part.hidden=(flags&4)!=0;
            parts.add(part);
            if((flags&1)!=0) {
                double[] size=old?dimensions:in.xyz(), offset=old?displacement:in.xyz();
                int u=0,v=0;
                boolean mirror=false;
                if (old) {
                    int scale=(byte)in.u8();
                    mirror=scale<0;
                    if (scale==0) {in.u8();in.u8();in.u8();}
                    else {u=in.u8();v=in.u8();}
                } else if ((flags&2)!=0) {
                    if((flags&16)!=0) mirror=(byte)in.u8()<0;
                    u=in.integer();v=in.integer();
                } else {in.u8();in.u8();in.u8();}
                part.inflate=(flags&32)!=0?in.i16()/682d:0;
                part.offset=offset;
                part.size=size;
                part.u=u;
                part.v=v;
                part.mirror=mirror;
            }
            if ((flags&8)!=0) part.scale=in.xyz();
            if ((flags&64)!=0) in.xyz();
        }
    }
}
