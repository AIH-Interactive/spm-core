package dev.spm.core.format.cpm;

import dev.spm.core.api.ModelDocument.*;
import dev.spm.core.format.common.BoundedJson;
import java.io.IOException;
import java.util.*;
import static dev.spm.core.format.cpm.StaticBoxes.*;

/** Expand the CPM texture net to explicit face rectangles before Bedrock meshing. */
final class CpmSurfaces {
    private CpmSurfaces() {}
    private static final String[] SIDES={"west","east","north","south","up","down"};

    static JsonObject convert(JsonObject bone,boolean twoSided,BoundedJson.Quota quota) throws IOException {
        if (!bone.containsKey("cubes")) return bone;
        var cubes=new ArrayList<JsonValue>();
        // CPM reads the cube mirror flag independently of the Bedrock bone flag.
        for(var raw:list(bone,"cubes")) {
            quota.cancellation.check();
            quota.charge(4608);
            var cube=object(raw);
            boolean mirror=flag(cube,"mirror",false);
            var sides=new LinkedHashMap<String,JsonValue>();
            if (cube.get("uv") instanceof JsonObject perFace) {
                for (int i=0;i<SIDES.length;i++) {
                    var value=perFace.get(SIDES[i]);
                    if(value instanceof JsonObject face && face.containsKey("uv") && face.containsKey("uv_size"))
                        sides.put(side(i,mirror),face);
                }
            } else {
                var start=cube.get("uv") instanceof JsonArray uv?vector(uv,2):new double[2];
                var size=vector(cube.get("size"),3);
                double x=size[0],y=size[1],z=size[2];
                double u=start[0],v=start[1],seam=v+z;
                // Four walls run around the perimeter. East alone faces the opposite U direction.
                double[] edges={u,u+z,u+z+x,u+2*z+x,u+2*(z+x)};
                int[] wall={0,2,1,3};
                for(int j=0;j<4;j++) {
                    int i=wall[j];
                    double width=edges[j+1]-edges[j];
                    if (width<=0 || y<=0 || ((i%2)==1 && size[i==1?0:2]==0 && !twoSided)) continue;
                    sides.put(side(i,mirror),i==1?rect(edges[j],seam,width,y):rect(edges[j+1],seam,-width,y));
                }
                if (x>0 && z>0) {
                    sides.put(side(4,mirror),rect(u+z+x,v,-x,z));
                    if (y!=0 || twoSided) sides.put(side(5,mirror),rect(u+z+2*x,seam,-x,-z));
                }
            }
            cubes.add(cube.with("mirror",new JsonBoolean(false)).with("uv",new JsonObject(sides)));
        }
        return bone.with("mirror",new JsonBoolean(false)).with("cubes",new JsonArray(cubes));
    }

    private static String side(int index,boolean mirror) {
        return SIDES[mirror && index/2!=1?index^1:index];
    }

    static JsonObject rect(double u,double v,double w,double h) {
        return new JsonObject(Map.of("uv",vector(u,v),"uv_size",vector(w,h)));
    }
}
