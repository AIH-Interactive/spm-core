package dev.spm.core.format.mxc;

import dev.spm.core.api.*;
import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.common.InputSnapshot;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Imports character MXC containers with compiled legacy quads and archival scene metadata. */
public final class MxcModelAdapter implements ModelFormatAdapter {
    @Override public String formatId() { return "ysm-v3"; }
    @Override public boolean supports(FormatHint hint) { return hint == FormatHint.AUTO || hint == FormatHint.YSM_V3; }
    @Override public boolean accepts(FormatHint hint, ResourceKey entry, ByteBuffer prefix) {
        if (!supports(hint)) return false;
        byte[] magic = AssetContainerConstant.magic();
        if (prefix.remaining() < magic.length) return false;
        for (int i=0; i<magic.length; i++) if (prefix.get(prefix.position()+i) != magic[i]) return false;
        return true;
    }

    @Override public ImportResult importModel(ImportRequest request) throws ModelImportException {
        var source = request.source();
        var policy = request.policy();
        var budget = request.budget();
        var token = request.cancellation();
        if (!supports(request.hint())) throw failure(request,ImportErrorCode.UNSUPPORTED_FORMAT,null);
        try (var tx = new ImportTransaction();
             var snapshot = snapshot(request);
             var container = AssetContainerReader.read(snapshot.bytes(),policy,budget,token)) {
            if (!"mixel/character".equals(container.schema())) throw failure(request,ImportErrorCode.UNSUPPORTED_FORMAT,null);
            long retained = 0;
            MxcSchema.Manifest manifest;
            try (var payload = container.readLogical("manifest",policy,budget,token)) {
                retained = charge(request,tx,retained,payload);
                manifest = MxcSchema.decodeManifest(payload.array(),policy,token);
            }
            var projection = new MxcSceneProjection();
            var settings = projection.settings(manifest.info() == null ? null : manifest.info().settings());
            MxcSchema.StringData strings = null;
            if (manifest.commonAssets() != null && manifest.commonAssets().stringsBlobId() != 0) {
                try (var payload = container.readLogical("blob-"+manifest.commonAssets().stringsBlobId(),policy,budget,token)) {
                    retained = charge(request,tx,retained,payload);
                    strings = MxcSchema.decodeStringData(payload.array(),policy,token);
                }
            }
            var functions = projection.functions(strings);
            int skipped = 0;
            var keys = new HashSet<String>();
            var images = new LinkedHashMap<ResourceKey, VerifiedPayload>();
            for (var target : manifest.renderTargets()) {
                token.check();
                if (target.kind() != 1) { skipped++; continue; }
                MxcSchema.ModelData model;
                try (var payload = container.readLogical("blob-"+target.blobId(),policy,budget,token)) {
                    retained = charge(request,tx,retained,payload);
                    model = MxcSchema.decodeModelData(payload.array(),policy,token);
                }
                var metadata = new LinkedHashMap<>(projection.project(model).values());
                metadata.put("settings",settings);
                metadata.put("user_functions",functions);
                var json = new JsonObject(metadata);
                var skins = new ArrayList<Material>();
                for (var texture : target.textures().entrySet()) {
                    var image = texture.getValue().uv();
                    if (image == null || image.blobId() == 0) continue;
                    String chunk = "blob-" + image.blobId();
                    var resource = new ResourceKey("mxc/" + chunk);
                    if (!images.containsKey(resource)) {
                        if (images.size() >= policy.maxEntries()) throw failure(request,ImportErrorCode.RESOURCE_LIMIT,null);
                        var payload = container.readLogical(chunk,policy,budget,token);
                        tx.retain(payload);
                        retained = Math.addExact(retained, payload.length());
                        if (retained > policy.maxExpandedBytes()) throw failure(request,ImportErrorCode.EXPANDED_LIMIT,null);
                        images.put(resource,payload);
                    }
                    skins.add(new Material(texture.getKey(), Math.max(1, Math.toIntExact(image.width())),
                            Math.max(1, Math.toIntExact(image.height())), List.of(resource)));
                }
                for (var entry : model.geoModels().entrySet()) {
                    token.check();
                    if (keys.size() >= policy.maxEntries()) throw failure(request,ImportErrorCode.RESOURCE_LIMIT,null);
                    String key = "player".equals(target.targetId()) ? entry.getKey() : target.targetId()+"/"+entry.getKey();
                    if (key.isBlank() || !keys.add(key)) throw new IOException("Duplicate or empty MXC variant");
                    tx.add(key,document(source.identity(),key,entry.getValue(),json,skins,token));
                }
            }
            if (keys.isEmpty()) throw failure(request,ImportErrorCode.UNSUPPORTED_FEATURE,null);
            if (projection.bytecodePrograms()+projection.unsupportedPrograms() > 0) {
                warning(tx,request,"MXC programs lowered to zero: bytecode="+projection.bytecodePrograms()
                        +", unknown="+projection.unsupportedPrograms()+", "+projection.diagnostics());
            }
            tx.resources(ResourceCatalog.of(images.keySet(),
                    resource -> new java.io.ByteArrayInputStream(images.get(resource).array())));
            warning(tx,request,"MXC sounds and auxiliary assets are not bound; skipped targets="+skipped);
            token.check();
            return tx.finish();
        } catch (ModelImportException e) { throw e; }
        catch (CancellationException e) { throw failure(request,ImportErrorCode.CANCELLED,e); }
        catch (ResourceBudgetExceededException e) { throw failure(request,ImportErrorCode.BUDGET_EXCEEDED,e); }
        catch (DecodeLimitException e) { throw failure(request,e.code(),e); }
        catch (MxcFormatException e) {
            throw failure(request,switch(e.reason()) {
                case LIMIT -> ImportErrorCode.EXPANDED_LIMIT;
                case MALFORMED -> ImportErrorCode.MALFORMED_INPUT;
                default -> ImportErrorCode.UNSUPPORTED_FEATURE;
            },e);
        } catch (IOException | IllegalArgumentException | ArithmeticException e) {
            throw failure(request,ImportErrorCode.MALFORMED_INPUT,e);
        }
    }

    private static InputSnapshot.Snapshot snapshot(ImportRequest request) throws ModelImportException {
        try {
            return InputSnapshot.read(request,request.source().entry(),request.source().resolver());
        } catch (InputSnapshot.InputLimitException e) { throw failure(request,ImportErrorCode.INPUT_LIMIT,e); }
        catch (IOException e) { throw failure(request,ImportErrorCode.SOURCE_IO,e); }
    }

    // Charge decoded trees and immutable projection arrays across all variants until result close.
    private static long charge(ImportRequest request,ImportTransaction tx,long retained,VerifiedPayload payload)
            throws ModelImportException {
        long credit = payload.length() * 8L;
        if (credit > request.policy().maxExpandedBytes() - retained)
            throw failure(request,ImportErrorCode.EXPANDED_LIMIT,null);
        tx.retain(request.budget().reserve(credit));
        return retained + credit;
    }

    private static ModelImportException failure(ImportRequest request, ImportErrorCode code, Throwable cause) {
        return new ModelImportException(new ImportDiagnostic(ImportDiagnostic.Severity.ERROR,code,
                request.source().entry(),-1,"MXC "+code),cause);
    }
    private static void warning(ImportTransaction tx,ImportRequest request,String text) {
        tx.diagnostic(new ImportDiagnostic(ImportDiagnostic.Severity.WARNING,ImportErrorCode.UNSUPPORTED_FEATURE,
                request.source().entry(),-1,text));
    }

    private static ModelDocument document(String identity,String key,MxcSchema.GeoModel geo,
                                          JsonObject metadata,List<Material> skins,CancellationToken token) throws IOException {
        int n = geo.bones().size();
        if (n == 0) throw new IOException("No MXC bones");
        var names = geo.bones().stream().map(MxcSchema.Bone::name).toList();
        var byName = new HashMap<String,Integer>();
        for (int i=0;i<n;i++) byName.put(names.get(i),i);
        int[] parents = new int[n];
        float[] pivots = new float[n*3], rotations = new float[n*3];
        var cubes = geo.cubes().cubesLegacy();
        long faceCount = 0;
        for (var cube : cubes) {
            if (cube.faceCount()*4 != cube.posIndices().length || cube.faceCount()*4 != cube.uvIndices().length
                    || cube.faceCount()*3 != cube.normal().length) throw new IOException("Invalid MXC face arrays");
            faceCount += cube.faceCount();
        }
        int count = Math.toIntExact(faceCount);
        int vertices = Math.multiplyExact(count,4);
        float[] xyz = new float[Math.multiplyExact(vertices,3)], normals = new float[xyz.length], uv = new float[vertices*2];
        int[] owners = new int[vertices], triangles = new int[count*6];
        var faces = new ArrayList<Face>(count);
        float[] min = {Float.MAX_VALUE,Float.MAX_VALUE,Float.MAX_VALUE};
        float[] max = {-Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE};
        int cursor = 0;
        for (int i=0;i<n;i++) {
            token.check();
            var bone = geo.bones().get(i);
            parents[i] = bone.parent()==null || bone.parent().isEmpty() ? -1 : byName.getOrDefault(bone.parent(),-2);
            var pivot = bone.pivot();
            var rotation = bone.rotate();
            if (pivot.length!=0 && pivot.length!=3 || rotation.length!=0 && rotation.length!=3)
                throw new IOException("Invalid MXC transform");
            for (int j=0;j<pivot.length;j++) pivots[3*i+j] = pivot[j]/16f;
            System.arraycopy(rotation,0,rotations,3*i,rotation.length);
            long end = cursor + (bone.cubeCount()==null ? 0L : bone.cubeCount());
            if (end > cubes.size()) throw new IOException("Invalid MXC cube range");
            for (;cursor<end;cursor++) {
                var cube = cubes.get(cursor);
                var pos = cube.pos(); var tex = cube.uv(); var norm = cube.normal();
                var pi = cube.posIndices(); var ti = cube.uvIndices();
                for (int f=0;f<cube.faceCount();f++) {
                    int base = faces.size()*4, index = faces.size()*6;
                    faces.add(new Face(i,cursor,base,"quad",false));
                    for (int j=0;j<4;j++) {
                        int v = base+j, p = pi[4*f+j], t = ti[4*f+j];
                        if (p<0 || p>=pos.length/3 || t<0 || t>=tex.length/2) throw new IOException("Invalid MXC vertex index");
                        owners[v]=i;
                        for (int axis=0;axis<3;axis++) {
                            float value=pos[3*p+axis];
                            xyz[3*v+axis]=value;
                            min[axis]=Math.min(min[axis],value);
                            max[axis]=Math.max(max[axis],value);
                        }
                        System.arraycopy(norm,3*f,normals,3*v,3);
                        System.arraycopy(tex,2*t,uv,2*v,2);
                    }
                    triangles[index]=base; triangles[index+1]=base+1; triangles[index+2]=base+2;
                    triangles[index+3]=base; triangles[index+4]=base+2; triangles[index+5]=base+3;
                }
            }
        }
        if (cursor!=cubes.size()) throw new IOException("Unowned MXC cubes");
        var skeleton = new Skeleton(names,parents,pivots);
        var pose = BonePose.identity(n);
        var bindPose = new BonePose(rotations,pose.translations(),pose.scales(),pose.ownHidden(),pose.childrenHidden(),pose.glow());
        var meshes = new ArrayList<Mesh>();
        if (count>0) meshes.add(new Mesh(key,new VertexBatch(xyz,normals,owners),uv,triangles,faces,
                new Bounds(min[0],min[1],min[2],max[0],max[1],max[2]),skins.isEmpty() ? 0 : 1));
        var material = new Material("mxc:untextured",Math.max(1,(int)geo.properties().textureWidth()),
                Math.max(1,(int)geo.properties().textureHeight()),List.of());
        var materials = new ArrayList<Material>();
        materials.add(material);
        materials.addAll(skins);
        return new ModelDocument(identity,"ysm-v3",skeleton,meshes,bindPose,materials,List.of(),metadata);
    }
}
