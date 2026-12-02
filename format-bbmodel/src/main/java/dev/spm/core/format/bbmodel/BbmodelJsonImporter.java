package dev.spm.core.format.bbmodel;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded Blockbench cube-project importer; archival metadata does not imply animation support.
 *
 * <p>The importer is deliberately forgiving about <em>optional</em> metadata and strict about
 * <em>structure</em>. A project authored by Blockbench 4.0 through 5.x, or by an exporter that leaves
 * fields out, imports through a documented downgrade path and reports it through
 * {@link BbmodelDiagnostic}; a project whose identities collide, whose geometry is not finite, or
 * whose references point nowhere still fails, because silently accepting that would hand a Host a
 * document it cannot draw.
 */
public final class BbmodelJsonImporter {
    private BbmodelJsonImporter() {}
    /** Default supported Blockbench formats use ZYX. XYZ is an explicit host override for documented plugin sources. */
    public enum RotationOrder { ZYX, XYZ }
    /** Upper bound on retained degradation notes; a hostile project cannot grow this without bound. */
    private static final int MAX_DIAGNOSTICS=512;
    private static final float[] ZERO={0,0,0};
    private static final float[] ONES={1,1,1};

    /**
     * Imports a project whose retained allocations are <em>not</em> kept charged: the construction
     * quota is released on return. Use {@link #importAsset} for documents that outlive the call.
     */
    public static ModelDocument importJson(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation) throws IOException {
        return importJson(bytes,policy,budget,cancellation,RotationOrder.ZYX,null);
    }
    /** Explicit authoring-order override; it never infers an undocumented order from project metadata. */
    public static ModelDocument importJson(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation,RotationOrder order) throws IOException {
        return importJson(bytes,policy,budget,cancellation,order,null);
    }
    /**
     * Imports a project and appends every degradation note to {@code diagnostics}.
     *
     * <p>{@code diagnostics} may be {@code null}, in which case notes are discarded. A supplied list
     * must be mutable and owned by the caller; it receives at most 512 entries.
     */
    public static ModelDocument importJson(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation,RotationOrder order,List<BbmodelDiagnostic> diagnostics) throws IOException {
        Objects.requireNonNull(order);
        try (var quota=new BoundedJson.Quota(policy,budget,cancellation)) {
            return new Builder(BoundedJson.read(bytes,quota),quota,order,diagnostics).build();
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new IOException("Invalid BBModel project",exception);
        }
    }
    /** Imports a project and keeps its retained allocations charged until the returned asset closes. */
    public static ModelAsset importAsset(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation,RotationOrder order) throws IOException {
        return importAsset(bytes,policy,budget,cancellation,order,null);
    }
    /** Imports a project, keeps its allocations charged, and reports degradations like {@link #importJson}. */
    public static ModelAsset importAsset(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation,RotationOrder order,List<BbmodelDiagnostic> diagnostics) throws IOException {
        Objects.requireNonNull(order);
        try (var quota=new BoundedJson.Quota(policy,budget,cancellation)) {
            ModelDocument document;
            try { document=new Builder(BoundedJson.read(bytes,quota),quota,order,diagnostics).build(); }
            catch (IllegalArgumentException | ArithmeticException exception) { throw new IOException("Invalid BBModel project",exception); }
            return new ModelAsset(document,quota.transfer());
        }
    }
    /** Imports a project with the documented ZYX order and keeps its allocations charged. */
    public static ModelAsset importAsset(byte[] bytes,DecodePolicy policy,ResourceBudget budget,CancellationToken cancellation) throws IOException {
        return importAsset(bytes,policy,budget,cancellation,RotationOrder.ZYX,null);
    }

    private record Node(JsonObject data,int parent,String type,int ordinal) {}
    /** Numeric project version; {@code text} keeps the authored form for diagnostics. */
    private record Version(int major,int minor,String text) {
        /** Returns {@code null} when the text is absent or not a {@code major[.minor]} number. */
        static Version parse(String text) {
            if (text==null) return null;
            String trimmed=text.trim();
            if (trimmed.isEmpty()) return null;
            int dot=trimmed.indexOf('.');
            try {
                int major=Integer.parseInt(dot<0?trimmed:trimmed.substring(0,dot).trim());
                int minor=dot<0?0:Integer.parseInt(trimmed.substring(dot+1).trim());
                return new Version(major,minor,trimmed);
            } catch (NumberFormatException unreadable) {
                return null;
            }
        }
    }
    /** How a single number stands in for a multi-component vector. */
    private enum ScalarMode {
        /** One value on every axis; a uniform scale or an inflate applied to a whole box. */
        UNIFORM,
        /** Z only, which is what a scalar angle means for an unrotated Blockbench pivot. */
        Z_AXIS
    }
    private static final String[] DIRECTIONS={"east","west","up","down","south","north"};
    // Perimeter order, outward for positive dimensions. Source strip vertices are reordered 1,0,2,3.
    private static final int[][] CORNERS={{6,7,5,4},{3,2,0,1},{6,2,3,7},{5,1,0,4},{7,3,1,5},{2,6,4,0}};
    private static final float[][] NORMALS={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};

    private static final class Builder {
        final JsonObject root,meta;
        final BoundedJson.Quota quota;
        final RotationOrder order;
        final List<BbmodelDiagnostic> diagnostics;
        final Map<String,JsonObject> elements=new LinkedHashMap<>(),groups=new LinkedHashMap<>();
        final Map<String,Integer> ordinals=new HashMap<>(),textures=new HashMap<>();
        final Set<String> seen=new HashSet<>(),reported=new HashSet<>();
        final List<Node> nodes=new ArrayList<>();
        final List<Material> materials=new ArrayList<>();
        final Map<Integer,MeshBuilder> meshes=new LinkedHashMap<>();
        final List<Locator> locators=new ArrayList<>();
        final int width,height;
        /**
         * True when {@code groups[]} is the archival definition of a group, as in 5.0 and in every
         * version this importer has to guess. False for 4.x, where the outliner entry itself carries
         * the group fields and {@code groups[]} only back-fills what the entry omits.
         */
        final boolean groupsAuthoritative,defaultTexture,defaultBox;
        /** Set when the caller supplied an immutable list, so later notes are dropped instead of thrown. */
        boolean sinkClosed;
        Builder(JsonObject root,BoundedJson.Quota quota,RotationOrder order,List<BbmodelDiagnostic> diagnostics) throws IOException {
            this.root=root; this.quota=quota; this.order=order; this.diagnostics=diagnostics;
            meta=object(required(root,"meta"),"meta");
            String versionText=readOptionalString(meta,"format_version");
            Version version=Version.parse(versionText);
            if (version==null) {
                groupsAuthoritative=true;
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.VERSION_DOWNGRADE,
                        "format_version is missing or unreadable ("+describe(versionText)+"); newest 5.0 rules assumed");
            } else if (version.major()<4) {
                throw new IOException("Unsupported BBModel version: "+version.text());
            } else if (version.major()>5 || (version.major()==5 && version.minor()>0)) {
                groupsAuthoritative=true;
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.VERSION_DOWNGRADE,
                        "format_version "+version.text()+" is newer than 5.0; newest rules assumed");
            } else if (version.major()>=5) {
                groupsAuthoritative=true;
            } else {
                groupsAuthoritative=false;
                if (version.minor()<9) {
                    warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.VERSION_DOWNGRADE,
                            "format_version "+version.text()+" uses the legacy 4.x import path; group fields are read from the outliner first");
                }
            }
            String format=string(required(meta,"model_format"),"model_format");
            if (!Set.of("free","bedrock","bedrock_block").contains(format)) throw new IOException("Unsupported BBModel project format: "+format);
            defaultTexture=!format.equals("free"); defaultBox=readBool(meta,"box_uv",false,"meta.box_uv");
            var resolution=readObjectOrEmpty(root,"resolution","resolution");
            width=dimension(resolution,"width",16,"resolution.width");
            height=dimension(resolution,"height",16,"resolution.height");
            dimensions(width,height);
        }
        ModelDocument build() throws IOException {
            quota.cancellation.check();
            loadTextures();
            int ordinal=0;
            for (JsonValue raw : optionalArray(root,"elements")) {
                var element=object(raw,"element"); String uuid=uuid(element);
                String type=readString(element,"type","cube","element.type");
                if (!type.equals("cube") && !type.equals("locator")) {
                    // `mesh` elements carry vertices this importer does not rebuild; every other type
                    // has no geometry at all. Both stay as a transform-only bone rather than failing.
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.ELEMENT_DEGRADED,
                            "element "+uuid+" has type '"+type+"'; it is kept as a transform-only bone");
                }
                if (elements.putIfAbsent(uuid,element)!=null) throw new IOException("Duplicate element UUID");
                ordinals.put(uuid,ordinal++);
            }
            for (JsonValue raw : optionalArray(root,"groups")) {
                var group=object(raw,"group"); String uuid=uuid(group);
                if (elements.containsKey(uuid) || groups.putIfAbsent(uuid,group)!=null) throw new IOException("Duplicate group UUID");
            }
            JsonValue outliner=root.values().get("outliner");
            if (outliner==null) {
                if (!groups.isEmpty()) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.GROUP_UNPLACED,
                            "project defines "+groups.size()+" group(s) without an outliner; the groups are ignored and their elements attach to the root bone");
                }
                for (String uuid : elements.keySet()) visit(new JsonString(uuid),-1,0);
            } else for (JsonValue entry : array(outliner,"outliner").values()) visit(entry,-1,0);
            // Legacy parity: an element the outliner never mentions is still drawable, so it is attached
            // to the root instead of failing the whole project.
            for (String uuid : elements.keySet()) {
                if (seen.contains(uuid)) continue;
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.ORPHAN_ATTACHED,
                        "element "+uuid+" is not placed in the outliner; attached to the root bone");
                visit(new JsonString(uuid),-1,0);
            }
            for (String uuid : groups.keySet()) {
                if (!seen.contains(uuid)) {
                    warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.GROUP_UNPLACED,
                            "group "+uuid+" is not placed in the outliner; ignored");
                }
            }
            int n=nodes.size(); quota.charge(Math.multiplyExact((long)n,1024));
            var names=new ArrayList<String>(n); var uniqueNames=new HashSet<String>();
            int[] parents=new int[n],glow=new int[n]; Arrays.fill(glow,255);
            float[] pivots=new float[Math.multiplyExact(n,3)],rotations=new float[pivots.length],scales=new float[pivots.length]; Arrays.fill(scales,1);
            boolean[] ownHidden=new boolean[n],childrenHidden=new boolean[n];
            for (int index=0;index<n;index++) {
                quota.cancellation.check(); var node=nodes.get(index); JsonObject data=node.data();
                String type=node.type();
                String sourceName=readString(data,"name",type,"node.name");
                if (sourceName.isBlank()) sourceName=type;
                String name=sourceName;
                if (!uniqueNames.add(name)) {
                    name=sourceName+"@"+uuid(data);
                    while (!uniqueNames.add(name)) name+="@";
                }
                names.add(name); parents[index]=node.parent();
                float[] pivot=readFloats(data,type.equals("locator")?"position":"origin",3,ZERO,ScalarMode.UNIFORM,"node."+(type.equals("locator")?"position":"origin"));
                float[] angles=convertRotation(readFloats(data,"rotation",3,ZERO,ScalarMode.Z_AXIS,"node.rotation"),order);
                float[] scale=readFloats(data,"scale",3,ONES,ScalarMode.UNIFORM,"node.scale");
                for (int axis=0;axis<3;axis++) {
                    pivots[index*3+axis]=finite(pivot[axis]/16.0);
                    rotations[index*3+axis]=angles[axis];
                    scales[index*3+axis]=scale[axis];
                }
                boolean hidden=!readBool(data,"visibility",true,"visibility")||!readBool(data,"export",true,"export");
                ownHidden[index]=hidden; childrenHidden[index]=hidden;
                if (type.equals("cube")) cube(data,index,node.ordinal());
                else if (type.equals("locator")) {
                    quota.charge(512);
                    float[] offset={pivots[index*3],pivots[index*3+1],pivots[index*3+2]};
                    locators.add(new Locator(sourceName,index,offset,angles,readBool(data,"ignore_inherited_scale",false,"ignore_inherited_scale")));
                }
            }
            String identity=readString(root,"model_identifier",readString(root,"name","bbmodel","root.name"),"root.model_identifier");
            if (identity.isBlank()) identity="bbmodel";
            var resultMeshes=new ArrayList<Mesh>();
            for (var entry : meshes.entrySet()) resultMeshes.add(entry.getValue().finish(identity+"/material/"+entry.getKey()));
            quota.cancellation.check();
            return new ModelDocument(identity,"bbmodel",new Skeleton(names,parents,pivots),resultMeshes,
                    new BonePose(rotations,new float[pivots.length],scales,ownHidden,childrenHidden,glow),materials,locators,root);
        }
        void visit(JsonValue entry,int parent,int depth) throws IOException {
            quota.cancellation.check();
            if (depth>Math.min(quota.policy.maxDepth(),256)) throw new IOException("Outliner depth limit exceeded");
            if (entry instanceof JsonString reference) {
                String uuid=reference.value(); var data=elements.get(uuid);
                if (data==null || !seen.add(uuid)) throw new IOException("Unknown or repeated outliner element");
                quota.charge(512); nodes.add(new Node(data,parent,readString(data,"type","cube","element.type"),ordinals.get(uuid)));
            } else {
                var hierarchy=object(entry,"outliner group"); String uuid=uuid(hierarchy);
                if (elements.containsKey(uuid) || !seen.add(uuid)) throw new IOException("Repeated outliner group UUID");
                JsonObject data=mergeGroup(hierarchy,groups.get(uuid));
                quota.charge(512); int index=nodes.size(); nodes.add(new Node(data,parent,"group",0));
                for (JsonValue child : optionalArray(hierarchy,"children")) visit(child,index,depth+1);
            }
        }
        /**
         * Combines the two places a group may be defined.
         *
         * <p>5.0 keeps the group fields in {@code groups[]} and only its children in the outliner;
         * 4.x keeps them inline and may not carry {@code groups[]} at all. Both shapes are read for
         * every version, and the version only decides which side wins a field both sides define, so a
         * sparse 4.9/4.10 outliner entry no longer loses its name, origin or rotation.
         */
        JsonObject mergeGroup(JsonObject inline,JsonObject archive) {
            if (archive==null) return inline;
            JsonObject primary=groupsAuthoritative?archive:inline,secondary=groupsAuthoritative?inline:archive;
            var merged=new LinkedHashMap<String,JsonValue>(secondary.values());
            merged.putAll(primary.values());
            JsonValue children=inline.values().get("children");
            if (children!=null) merged.put("children",children);
            return new JsonObject(merged);
        }
        void loadTextures() throws IOException {
            materials.add(new Material("bbmodel:untextured",width,height,List.of()));
            for (JsonValue raw : optionalArray(root,"textures")) {
                quota.cancellation.check(); quota.charge(512);
                if (!(raw instanceof JsonObject texture)) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,"texture entry is not an object; skipped");
                    continue;
                }
                int uvWidth=dimension(texture,"uv_width",width,"textures.uv_width"),uvHeight=dimension(texture,"uv_height",height,"textures.uv_height");
                if (defaultTexture) { uvWidth=width; uvHeight=height; }
                dimensions(uvWidth,uvHeight);
                int material=materials.size();
                String name=readString(texture,"uuid","texture-"+(material-1),"textures.uuid");
                if (name.isBlank()) name="texture-"+(material-1);
                if (textures.putIfAbsent(name,material)!=null) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_NORMALIZED,
                            "texture uuid '"+name+"' repeats; the first definition keeps the reference");
                }
                var resources=new ArrayList<ResourceKey>();
                String path=readOptionalString(texture,"relative_path");
                if (path==null || path.isBlank()) path=readOptionalString(texture,"path");
                if (path!=null && !path.isBlank()) {
                    // Raw editor paths remain archived data and never become filesystem authority.
                    try { resources.add(new ResourceKey(path)); } catch (IllegalArgumentException unsafe) { /* archival only */ }
                }
                materials.add(new Material(name,uvWidth,uvHeight,resources));
            }
        }
        void dimensions(int w,int h) throws IOException {
            if (Math.multiplyExact(Math.multiplyExact((long)w,h),4)>quota.policy.maxExpandedBytes()) throw new IOException("Texture size limit exceeded");
        }
        int texture(JsonObject face) throws IOException {
            JsonValue reference=face.values().get("texture");
            if (reference==JsonNull.INSTANCE) return -1;
            if (reference==null || reference instanceof JsonBoolean b&&!b.value()) return defaultTexture&&materials.size()>1?1:0;
            int fallback=defaultTexture&&materials.size()>1?1:0;
            if (reference instanceof JsonNumber number) {
                double rawIndex=number.value();
                if (rawIndex!=Math.rint(rawIndex) || rawIndex<0 || rawIndex>Integer.MAX_VALUE) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.TEXTURE_REFERENCE_DEGRADED,"non-integral texture index "+rawIndex+" ignored");
                    return fallback;
                }
                int index=(int)rawIndex;
                if (index>=materials.size()-1) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.TEXTURE_REFERENCE_DEGRADED,"texture index "+index+" has no material; the default material is used");
                    return fallback;
                }
                return index+1;
            }
            if (reference instanceof JsonString text) {
                Integer material=textures.get(text.value()); if (material!=null) return material;
                try {
                    int index=Integer.parseInt(text.value());
                    if (index>=0 && index<materials.size()-1) return index+1;
                } catch (NumberFormatException ignored) { /* not a numeric reference */ }
            }
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.TEXTURE_REFERENCE_DEGRADED,"a face texture reference could not be resolved; the default material is used");
            return fallback;
        }
        void cube(JsonObject cube,int bone,int ordinal) throws IOException {
            if (readBool(cube,"rescale",false,"cube.rescale")) {
                warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.CUBE_RESCALE_IGNORED,
                        "cube marked rescale is imported with its authored box and UVs; the flag is archival only");
            }
            float[] from=readFloats(cube,"from",3,ZERO,ScalarMode.UNIFORM,"cube.from"),to=readFloats(cube,"to",3,ONES,ScalarMode.UNIFORM,"cube.to");
            float[] stretch=readFloats(cube,"stretch",3,ONES,ScalarMode.UNIFORM,"cube.stretch");
            float inflate=readNumber(cube,"inflate",0,"cube.inflate");
            float[][] points=new float[8][3];
            for (int corner=0;corner<8;corner++) for (int axis=0;axis<3;axis++) {
                double center=((double)from[axis]+to[axis])/2,extent=(((double)to[axis]-from[axis])/2+inflate)*stretch[axis];
                points[corner][axis]=finite((center+((corner&(4>>axis))==0?-extent:extent))/16);
            }
            boolean box=readBool(cube,"box_uv",defaultBox,"cube.box_uv"),mirror=readBool(cube,"mirror_uv",false,"cube.mirror_uv");
            var faces=readObjectOrEmpty(cube,"faces","cube.faces");
            for (String name : faces.values().keySet()) {
                if (!Arrays.asList(DIRECTIONS).contains(name)) {
                    warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.FIELD_DEFAULTED,"cube face '"+name+"' is not a Blockbench direction; ignored");
                }
            }
            double[][] rectangles=null;
            if (box) {
                float[] offset=readFloats(cube,"uv_offset",2,new float[2],ScalarMode.UNIFORM,"cube.uv_offset");
                double x=Math.floor((double)to[0]-from[0]+1e-7),y=Math.floor((double)to[1]-from[1]+1e-7),z=Math.floor((double)to[2]-from[2]+1e-7);
                rectangles=new double[][] {{0,z,z,y},{z+x,z,z,y},{z+x,z,-x,-z},{z+2*x,0,-x,z},{2*z+x,z,x,y},{z,z,x,y}};
                for (double[] rectangle : rectangles) {
                    if (mirror) { rectangle[0]+=rectangle[2]; rectangle[2]=-rectangle[2]; }
                    rectangle[0]+=offset[0]; rectangle[1]+=offset[1];
                }
                if (mirror) { double[] swap=rectangles[0]; rectangles[0]=rectangles[1]; rectangles[1]=swap; }
            }
            for (int direction=0;direction<6;direction++) {
                JsonValue raw=faces.values().get(DIRECTIONS[direction]); JsonObject face=raw==null?new JsonObject(Map.of()):object(raw,"face");
                int material=texture(face); if (material<0) continue;
                double[] rectangle;
                if (box) rectangle=rectangles[direction];
                else {
                    float[] uv=readFloats(face,"uv",4,new float[4],ScalarMode.UNIFORM,"face.uv");
                    rectangle=new double[] {uv[0],uv[1],(double)uv[2]-uv[0],(double)uv[3]-uv[1]};
                }
                int turn=readInt(face,"rotation",0,"face.rotation");
                if (turn%90!=0 || turn<0 || turn>=360) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.UV_ROTATION_IGNORED,
                            "UV rotation "+turn+" is not a quarter turn; the face keeps its unturned mapping");
                    turn=0;
                }
                MeshBuilder mesh=meshes.get(material);
                if (mesh==null) { mesh=new MeshBuilder(material,quota); meshes.put(material,mesh); }
                var texture=materials.get(material);
                mesh.face(bone,ordinal,direction,points,rectangle,texture.textureWidth(),texture.textureHeight(),turn/90,mirror);
            }
        }
        /** Records one degradation, de-duplicated so a repeated defect cannot crowd out distinct ones. */
        void warn(ImportDiagnostic.Severity severity,String code,String message) {
            if (diagnostics==null || sinkClosed || diagnostics.size()>=MAX_DIAGNOSTICS) return;
            if (!reported.add(code+"|"+message)) return;
            try { diagnostics.add(new BbmodelDiagnostic(severity,code,message)); }
            catch (UnsupportedOperationException immutable) { sinkClosed=true; }
        }
        private String describe(String text) {
            return text==null?"absent":"'"+text+"'";
        }
        private String readOptionalString(JsonObject object,String field) {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return null;
            if (value instanceof JsonString text) return text.value();
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,"'"+field+"' is not a string; treated as absent");
            return null;
        }
        private String readString(JsonObject object,String field,String fallback,String context) {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return fallback;
            if (value instanceof JsonString text) return text.value();
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a string; '"+fallback+"' used");
            return fallback;
        }
        private boolean readBool(JsonObject object,String field,boolean fallback,String context) {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return fallback;
            if (value instanceof JsonBoolean bool) return bool.value();
            if (value instanceof JsonNumber number) return number.value()!=0;
            if (value instanceof JsonString text) {
                String trimmed=text.value().trim();
                if (trimmed.equalsIgnoreCase("true")||trimmed.equals("1")) return true;
                if (trimmed.equalsIgnoreCase("false")||trimmed.equals("0")) return false;
            }
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a boolean; "+fallback+" used");
            return fallback;
        }
        private int readInt(JsonObject object,String field,int fallback,String context) {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return fallback;
            double raw;
            if (value instanceof JsonNumber number) raw=number.value();
            else if (value instanceof JsonString text) {
                try { raw=Double.parseDouble(text.value().trim()); }
                catch (NumberFormatException unreadable) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a number; "+fallback+" used");
                    return fallback;
                }
            } else {
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a number; "+fallback+" used");
                return fallback;
            }
            if (!Double.isFinite(raw) || raw<Integer.MIN_VALUE || raw>Integer.MAX_VALUE) {
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is out of range; "+fallback+" used");
                return fallback;
            }
            int rounded=(int)Math.rint(raw);
            if (rounded!=raw) {
                warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.FIELD_NORMALIZED,context+" was fractional and is rounded to "+rounded);
            }
            return rounded;
        }
        private float readNumber(JsonObject object,String field,float fallback,String context) throws IOException {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return fallback;
            if (value instanceof JsonNumber number) return finite(number.value());
            if (value instanceof JsonString text) {
                try { return finite(Double.parseDouble(text.value().trim())); }
                catch (NumberFormatException unreadable) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a number; "+fallback+" used");
                    return fallback;
                }
            }
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not a number; "+fallback+" used");
            return fallback;
        }
        /**
         * Reads {@code length} floats, tolerating the shapes real exporters write.
         *
         * <p>A bare number is accepted as a whole-vector shorthand, a short array is padded from the
         * fallback and a non-numeric component falls back per component, so one odd field cannot
         * fail an otherwise importable project.
         */
        private float[] readFloats(JsonObject object,String field,int length,float[] fallback,ScalarMode mode,String context) throws IOException {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return fallback.clone();
            if (value instanceof JsonNumber number) {
                if (length!=3) {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is a scalar where "+length+" components are required; the default is used");
                    return fallback.clone();
                }
                double scalar=finite(number.value());
                float[] result=mode==ScalarMode.Z_AXIS?new float[] {0,0,(float)scalar}:new float[] {(float)scalar,(float)scalar,(float)scalar};
                warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.FIELD_NORMALIZED,
                        context+" was authored as a single number and is expanded to ["+result[0]+","+result[1]+","+result[2]+"]");
                return result;
            }
            if (!(value instanceof JsonArray array)) {
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not an array; the default is used");
                return fallback.clone();
            }
            var values=array.values();
            float[] result=fallback.clone();
            int count=Math.min(length,values.size());
            if (values.size()!=length) {
                warn(ImportDiagnostic.Severity.INFO,BbmodelDiagnostic.FIELD_NORMALIZED,
                        context+" has "+values.size()+" component(s) instead of "+length+"; missing components keep the default");
            }
            for (int i=0;i<count;i++) {
                JsonValue component=values.get(i);
                if (component instanceof JsonNumber number) result[i]=finite(number.value());
                else if (component instanceof JsonString text) {
                    try { result[i]=finite(Double.parseDouble(text.value().trim())); }
                    catch (NumberFormatException unreadable) {
                        warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+"["+i+"] is not a number; the default is used");
                    }
                } else {
                    warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+"["+i+"] is not a number; the default is used");
                }
            }
            return result;
        }
        private JsonObject readObjectOrEmpty(JsonObject object,String field,String context) {
            JsonValue value=object.values().get(field);
            if (value==null || value==JsonNull.INSTANCE) return new JsonObject(Map.of());
            if (value instanceof JsonObject nested) return nested;
            warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not an object; treated as empty");
            return new JsonObject(Map.of());
        }
        private int dimension(JsonObject object,String field,int fallback,String context) {
            int value=readInt(object,field,fallback,context);
            if (value<1) {
                warn(ImportDiagnostic.Severity.WARNING,BbmodelDiagnostic.FIELD_DEFAULTED,context+" is not positive; "+fallback+" used");
                return fallback;
            }
            return value;
        }
    }

    /** Matrix conversion is required for explicit XYZ sources; component swapping changes multi-axis poses. */
    private static float[] convertRotation(float[] degrees,RotationOrder order) throws IOException {
        double x=degrees[0]*Math.PI/180,y=degrees[1]*Math.PI/180,z=degrees[2]*Math.PI/180;
        if (order==RotationOrder.ZYX) return new float[] {finite(x),finite(y),finite(z)};
        double cx=Math.cos(x),sx=Math.sin(x),cy=Math.cos(y),sy=Math.sin(y),cz=Math.cos(z),sz=Math.sin(z);
        // Rows of Rx(x) * Ry(y) * Rz(z), independent of the Core extraction formula.
        double m00=cy*cz,m01=-cy*sz,m10=cx*sz+sx*sy*cz,m11=cx*cz-sx*sy*sz;
        double m20=sx*sz-cx*sy*cz,m21=sx*cz+cx*sy*sz,m22=cx*cy;
        double resultY=Math.asin(Math.max(-1,Math.min(1,-m20)));
        double resultX,resultZ;
        if (Math.abs(Math.cos(resultY))>1e-10) { resultX=Math.atan2(m21,m22); resultZ=Math.atan2(m10,m00); }
        else { resultX=0; resultZ=Math.atan2(-m01,m11); }
        return new float[] {finite(resultX),finite(resultY),finite(resultZ)};
    }

    private static final class MeshBuilder {
        final int material; final BoundedJson.Quota quota;
        final List<Float> positions=new ArrayList<>(),normals=new ArrayList<>(),uvs=new ArrayList<>();
        final List<Integer> bones=new ArrayList<>(),indices=new ArrayList<>(); final List<Face> faces=new ArrayList<>();
        MeshBuilder(int material,BoundedJson.Quota quota) { this.material=material; this.quota=quota; }
        void face(int bone,int ordinal,int direction,float[][] points,double[] uv,int width,int height,int turns,boolean mirror) throws IOException {
            quota.cancellation.check(); quota.charge(2048);
            if (faces.size()>=quota.policy.maxEntries()) throw new IOException("Generated face limit exceeded");
            int first=bones.size();
            float u0=finite(uv[0]/width),u1=finite((uv[0]+uv[2])/width),v0=finite(uv[1]/height),v1=finite((uv[1]+uv[3])/height);
            float[][] corners={{u1,v0},{u0,v0},{u0,v1},{u1,v1}};
            for (int vertex=0;vertex<4;vertex++) {
                for (float component : points[CORNERS[direction][vertex]]) positions.add(component);
                for (float component : NORMALS[direction]) normals.add(component);
                for (float component : corners[(vertex+turns)%4]) uvs.add(component);
                bones.add(bone);
            }
            for (int index : new int[] {0,1,2,0,2,3}) indices.add(Math.addExact(first,index));
            faces.add(new Face(bone,ordinal,first,DIRECTIONS[direction],mirror));
        }
        Mesh finish(String name) {
            float[] p=floats(positions),n=floats(normals),uv=floats(uvs),min={0,0,0},max={0,0,0};
            if (p.length!=0) { System.arraycopy(p,0,min,0,3); System.arraycopy(p,0,max,0,3); }
            for (int i=0;i<p.length;i++) { min[i%3]=Math.min(min[i%3],p[i]); max[i%3]=Math.max(max[i%3],p[i]); }
            return new Mesh(name,new VertexBatch(p,n,ints(bones)),uv,ints(indices),faces,new Bounds(min[0],min[1],min[2],max[0],max[1],max[2]),material);
        }
    }

    private static String uuid(JsonObject object) throws IOException {
        String value=string(required(object,"uuid"),"uuid"); if (value.isBlank()) throw new IOException("Blank UUID"); return value;
    }
    private static JsonValue required(JsonObject object,String field) throws IOException {
        JsonValue value=object.values().get(field); if (value==null || value==JsonNull.INSTANCE) throw new IOException("Missing field: "+field); return value;
    }
    private static JsonObject object(JsonValue value,String field) throws IOException {
        if (value instanceof JsonObject object) return object; throw new IOException("Expected object: "+field);
    }
    private static JsonArray array(JsonValue value,String field) throws IOException {
        if (value instanceof JsonArray array) return array; throw new IOException("Expected array: "+field);
    }
    private static List<JsonValue> optionalArray(JsonObject object,String field) throws IOException {
        JsonValue value=object.values().get(field); return value==null?List.of():array(value,field).values();
    }
    private static String string(JsonValue value,String field) throws IOException {
        if (value instanceof JsonString string) return string.value(); throw new IOException("Expected string: "+field);
    }
    private static float finite(double value) throws IOException {
        float result=(float)value; if (!Float.isFinite(result)) throw new IOException("Non-finite BBModel geometry"); return result;
    }
    private static float[] floats(List<Float> values) {
        float[] result=new float[values.size()]; for (int i=0;i<result.length;i++) result[i]=values.get(i); return result;
    }
    private static int[] ints(List<Integer> values) {
        int[] result=new int[values.size()]; for (int i=0;i<result.length;i++) result[i]=values.get(i); return result;
    }
}
