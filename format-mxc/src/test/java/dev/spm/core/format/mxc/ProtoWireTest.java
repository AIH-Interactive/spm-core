package dev.spm.core.format.mxc;

import dev.spm.core.api.*;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic contract probes against the public model wire schema. */
class ProtoWireTest {
    private static final DecodePolicy POLICY = DecodePolicy.localModel();
    private static final CancellationToken TOKEN = new CancellationToken();
    private static MxcSchema.Manifest manifest(RawBody b) throws IOException { return MxcSchema.decodeManifest(b.toByteArray(), POLICY, TOKEN); }
    private static RawBody expr(float n) { return new RawBody().f32(1,n); }

    @Test void manifestAndBlobAndOptionalPresence() throws IOException {
        var manifest = manifest(new RawBody()
            .msg(1,new RawBody().text(1,"player").u32(2,1).u32(4,2).msg(6,new RawBody().f32(1,1.25f).f32(2,0.5f).bool(3,true))
                .msg(7,new RawBody().u32(1,4).u32(2,7).u32(3,12))
                .msg(5,new RawBody().text(1,"uv").msg(2,new RawBody().msg(1,new RawBody().u32(5,1)).msg(2,
                    new RawBody().u32(1,1).text(2,"RGBA").u32(3,2).u32(4,2).u32(5,1)))))
            .msg(2,new RawBody().msg(1,new RawBody().text(1,"hit").text(2,"OGG_OPUS").u32(3,1).u32(4,48000).u32(5,Long.MAX_VALUE)
                .bytes(6,new byte[]{1}).u32(7,2).u32(7,1)).u32(2,2))
            .msg(3,new RawBody().u32(6,2).u32(7,1).msg(2,new RawBody().text(1,"owner/model").bool(2,true))
                .msg(3,new RawBody().msg(2,new RawBody().msg(4,new RawBody().f32(5,0.25f).f32(6,-1f).f32(7,3f).msg(8,new RawBody().text(1,"one")))))
                .msg(4,new RawBody().text(1,"Name").text(2,"").msg(3,new RawBody().text(1,"MIT").text(2,""))
                     .msg(4,new RawBody().text(1,"Author").text(2,"role").msg(3,new RawBody().text(1,"contact").text(2,"mail")).text(4,""))
                     .msg(5,new RawBody().text(1,"site")))));
        final var target = manifest.renderTargets().get(0);
        assertEquals(4,target.stats().bones()); assertEquals(7,target.stats().cubes()); assertEquals(12,target.stats().faces());
        assertEquals(1.25f,target.settings().heightScale()); assertEquals(0.5f,target.settings().widthScale());
        assertEquals(1,target.textures().get("uv").uv().frameCount()); assertEquals(2,target.textures().get("uv").normal().width());
        assertEquals(1,manifest.commonAssets().sounds().size());
        assertEquals(Long.MAX_VALUE,manifest.commonAssets().sounds().get(0).samples());
        assertEquals(List.of(2L,1L),manifest.commonAssets().sounds().get(0).chunkIds());
        assertEquals(Integer.valueOf(2),manifest.info().thumbnailSource()); assertEquals(Integer.valueOf(1),manifest.info().iconSource());
        assertEquals("owner/model",manifest.info().properties().modelId()); assertEquals(true,manifest.info().properties().free());
        assertEquals(0.25f,manifest.info().settings().extraAnimationButtons().get(0).configForms().get(0).step());
        assertEquals("",manifest.info().metadata().tips()); assertEquals("",manifest.info().metadata().license().desc());
        assertEquals("",manifest.info().metadata().authors().get(0).comment());
    }

    @Test void modelGeometryPackedArraysAndAllProgramSlots() throws IOException {
        var program = new RawBody().u32(1,0).text(3,"a; return 1");
        var cube = new RawBody().u32(1,1).packedFloats(2,0,1,2).packed32(3,new int[]{0,1,2}).packedFloats(4,0.25f,0.75f).packed32(5,new int[]{0,1}).packedFloats(6,0,1,0);
        var geo = new RawBody().text(1,"arm").packedFloats(3,0,1,2).u32(6,1);
        var geoModel = MxcSchema.decodeGeoModel(new RawBody().msg(1,geo).msg(3,new RawBody().msg(1,cube)).toByteArray(),POLICY,TOKEN);
        assertNull(geoModel.bones().get(0).parent()); assertEquals(1,geoModel.bones().get(0).cubeCount()); assertArrayEquals(new float[]{0,1,2},geoModel.bones().get(0).pivot());
        assertEquals("\0",MxcSchema.decodeGeoModel(new RawBody().msg(1,new RawBody().text(1,"arm").text(2,"\0")).toByteArray(),POLICY,TOKEN).bones().get(0).parent());
        assertNull(geoModel.bones().get(0).debug()); assertEquals(2,geoModel.cubes().cubesLegacy().get(0).posIndices()[2]);
        var frame = new RawBody().f32(1,2.5f).u32(2,2).msg(3,expr(1.5f)).msg(4,expr(2.5f)).msg(3,expr(3.25f))
            .msg(3,new RawBody().msg(2,new RawBody().u32(1,2)));
        var bones = new RawBody().text(1,"arm").msg(2,frame);
        var clip = new RawBody().text(1,"main").f32(2,20).u32(3,3).msg(4,new RawBody().msg(2,program)).msg(5,bones)
            .msg(6,new RawBody().msg(1,program).msg(1,new RawBody().u32(1,3).bytes(2,new byte[]{1})).f32(2,2))
            .msg(7,new RawBody().text(1,"sound").f32(2,2));
        var controllers = new RawBody().msg(1,new RawBody().text(1,"ctrl").text(2,"idle").msg(3,new RawBody().text(1,"idle")
            .msg(2,new RawBody().text(1,"main").msg(2,program)).msg(3,new RawBody().text(1,"idle").msg(2,program))
            .msg(4,program).msg(4,program).msg(5,program).msg(6,new RawBody().f32(1,.5f)).bool(7,true).text(8,"sound")));
        var md = MxcSchema.decodeModelData(new RawBody().msg(1,new RawBody().text(1,"main").bytes(2,new RawBody().msg(1,geo).toByteArray()))
            .msg(2,new RawBody().text(1,"set").msg(2,new RawBody().msg(1,clip)))
            .msg(3,new RawBody().text(1,"set").msg(2,controllers)).toByteArray(),POLICY,TOKEN);
        var a = md.animationFiles().get("set").animations().get(0);
        assertEquals(20,a.length()); assertEquals(Integer.valueOf(3),a.loop()); assertEquals(3,a.instructionKeyframes().get(0).programs().get(1).format());
        assertEquals("a; return 1",a.instructionKeyframes().get(0).programs().get(0).source());
        assertEquals(2,a.soundKeyframes().get(0).startTick()); assertEquals("sound",a.soundKeyframes().get(0).data());
        assertEquals(3,a.boneAnimations().get(0).rotation().get(0).pre().size()); assertEquals(2,a.boneAnimations().get(0).rotation().get(0).easingType());
        assertEquals(2,a.boneAnimations().get(0).rotation().get(0).pre().get(2).program().format());
        var s = md.animationControllers().get("set").controllers().get(0).states().get(0);
        assertEquals(2,s.onEntry().size()); assertEquals(true,s.blendViaShortestPath()); assertEquals(List.of("sound"),s.soundEffects());
        assertEquals(.5f,s.blendTransition().linearLength());
        var sd = MxcSchema.decodeStringData(new RawBody().msg(1,new RawBody().text(1,"f").msg(2,program)).toByteArray(),POLICY,TOKEN);
        assertEquals("a; return 1",sd.userFunctions().get(0).body().source());
        assertEquals("a; return 1",MxcSchema.decodeProgram(program.toByteArray(),POLICY,TOKEN).source());
        assertNull(MxcSchema.decodeProgram(new RawBody().toByteArray(),POLICY,TOKEN).source());
    }

    @Test void knownFieldWrongWireIsRejectedButUnknownFieldsWrappedSkip() throws IOException {
        assertThrows(MxcFormatException.class,()->manifest(new RawBody().text(1,"not-an-int")));
        var unknown = new RawBody().tag(99,2).varint(3).raw(new byte[]{1,2,3}).tag(100,0).varint(437).u32(42,999);
        assertEquals(0,manifest(unknown).renderTargets().size());
        var grp = new RawBody().tag(100,3).f32(1,123f).f64(99,3.14).tag(100,4).toByteArray();
        assertNull(MxcSchema.decodeProgram(new RawBody().raw(grp).toByteArray(),POLICY,TOKEN).source());
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().u32(1,Long.parseUnsignedLong("4294967296")).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().tag(3,0).varint(0).toByteArray(),POLICY,TOKEN));
        assertEquals("src",MxcSchema.decodeProgram(new RawBody().bytes(2,new byte[]{0}).text(3,"src").toByteArray(),POLICY,TOKEN).source());
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().raw(new byte[]{26,1,(byte)255}).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().raw(new byte[]{10,-1,-1,-1,-1,-1,-1,-1,-1,-1,1}).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().raw(new byte[]{26,5,1}).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().raw(new byte[]{0,0}).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().raw(new byte[]{27}).toByteArray(),POLICY,TOKEN));
        assertThrows(MxcFormatException.class,()->MxcSchema.decodeProgram(new RawBody().tag(5,3).tag(6,4).toByteArray(),POLICY,TOKEN));
    }

    @Test void protoPolicyLimitsAndGetterSnapshotsAreEnforced() throws IOException {
        var program = new RawBody().u32(1,0).text(3,"hello").bytes(2,new byte[]{1,2,3});
        byte[] bytes=program.toByteArray();
        var p=MxcSchema.decodeProgram(bytes,POLICY,TOKEN);
        assertArrayEquals(new byte[]{1,2,3},p.bytecode()); bytes[bytes.length-1]=99; assertArrayEquals(new byte[]{1,2,3},p.bytecode());
        assertThrows(DecodeLimitException.class,()->MxcSchema.decodeProgram(bytes,new DecodePolicy(1024,1024,3,4,4),TOKEN));
        assertThrows(DecodeLimitException.class,()->MxcSchema.decodeProgram(bytes,new DecodePolicy(1024,1024,3,1024,4,0,4),TOKEN));
        assertThrows(DecodeLimitException.class,()->MxcSchema.decodeProgram(new RawBody().u32(1,0).bytes(2,new byte[]{0,0,0,0,0}).toByteArray(),new DecodePolicy(1024,1024,3,4,4),TOKEN));
        assertThrows(MxcFormatException.class,()->AssetContainerReader.read(AssetContainerConstant.magic(),POLICY,new ResourceBudget(0),TOKEN));
    }

    @Test void zstdFrameContentSizeWidths() throws IOException {
        for (int flag = 1; flag <= 3; flag++) {
            int width = 1 << flag;
            byte[] frame = new byte[5 + width + 3 + 256];
            var buffer = java.nio.ByteBuffer.wrap(frame).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(0xFD2FB528).put((byte)(0x20 | flag << 6));
            if (flag == 1) buffer.putShort((short)0);
            else if (flag == 2) buffer.putInt(256);
            else buffer.putLong(256);
            buffer.put((byte)1).put((byte)8).put((byte)0);
            assertArrayEquals(new byte[256], ZstdChunkDecoder.decode(frame,0,frame.length,256,1024,TOKEN));
        }
    }

    @Test void validContainerChargesBudgetAndChecksDescriptorBounds() throws IOException {
        byte[] magic = AssetContainerConstant.magic();
        int header = magic.length + 1;
        int table = header + 64;
        int payload = table + 65;
        byte[] bytes = new byte[payload + 34];
        var buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.put(magic);
        buf.position(header);
        buf.putShort((short)64).put((byte)0).putShort((short)1).putShort((short)2);
        buf.put("unstable".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buf.position(header + 20);
        buf.put("mixel/character".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buf.putShort(header + 54,(short)1).putInt(header + 60,65);
        buf.position(table);
        buf.put((byte)12).put("verification".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        buf.put((byte)6).put("BLAKE3".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(34);
        buf.position(payload);
        buf.put(dev.spm.core.codec.hash.Blake3.hash(bytes,0,payload));
        assertThrows(ResourceBudgetExceededException.class,()->AssetContainerReader.read(bytes,POLICY,new ResourceBudget(0),TOKEN));
        try (var container = AssetContainerReader.read(bytes,POLICY,new ResourceBudget(bytes.length),TOKEN)) {
            assertEquals("0.1.2-unstable",container.rawVersion());
        }
        buf.putInt(header + 60,34);
        assertThrows(MxcFormatException.class,()->AssetContainerReader.read(bytes,POLICY,new ResourceBudget(bytes.length),TOKEN));
    }

    @Test void languageMapAndLimits() throws IOException {
        var language = new RawBody().text(1,"en_us").msg(2,new RawBody().text(1,"label").text(2,"Hello"));
        var body = new RawBody().msg(3,new RawBody().msg(1,language));
        assertEquals("Hello",manifest(body).info().languageFiles().get(0).entries().get("label"));
        var policy = new DecodePolicy(1024,1024,4,1024,8,100,1);
        var targets = new RawBody().msg(1,new RawBody()).msg(1,new RawBody());
        assertThrows(DecodeLimitException.class,()->MxcSchema.decodeManifest(targets.toByteArray(),policy,TOKEN));
        var geo = new RawBody().msg(1,new RawBody().packedFloats(3,1,2,3));
        assertThrows(DecodeLimitException.class,()->MxcSchema.decodeGeoModel(geo.toByteArray(),policy,TOKEN));
    }
}
