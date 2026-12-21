package dev.spm.core.parser;

import dev.spm.core.api.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModernContainerTest {
    private final ResourceBudget budget=new ResourceBudget(8<<20);
    private static byte[] framed(byte[] data) throws IOException {
        int sum=0;
        for(byte b:data) sum+=b&255;
        var out=new ByteArrayOutputStream();
        out.write(83);out.write(data);out.write(sum>>8);out.write(sum);
        return out.toByteArray();
    }

    private static byte[] model(boolean locked) throws IOException {
        var out=new ByteArrayOutputStream();
        if(locked) {out.write(9);out.write(16);out.write(new byte[16]);}
        // One V2 cube at head, offset -2 along X, 2x2x2. 1364 = 2 * 682.
        byte[] cube={1,3,0,0,0,0,0,0,0,0,0,0,
                (byte)148,21,(byte)148,21,(byte)148,21,(byte)212,21,0,0,0,0};
        out.write(21);out.write(cube.length);out.write(cube);
        out.write(0);out.write(0);
        return framed(out.toByteArray());
    }

    private static byte[] file(byte[] payload) throws IOException {
        var out=new ByteArrayOutputStream();
        out.write(0);out.write(0);out.write(payload.length);out.write(payload);out.write(0);out.write(0);
        return framed(out.toByteArray());
    }

    private static byte[] linked(int key,boolean corrupt) throws IOException {
        var body=new ByteArrayOutputStream();
        body.write(new byte[]{1,10,10,10});
        body.write(new byte[18]);
        body.write(new byte[]{0,1,0,0});
        body.write(new byte[]{8,2,2,10,0,0});
        var definition=framed(body.toByteArray());
        if (corrupt) definition[definition.length-1]++;
        var main=framed(new byte[]{4,2,1,65,0,0});
        var out=new ByteArrayOutputStream();
        out.write(0);out.write(0);out.write(main.length);out.write(main);
        out.write(definition.length);out.write(definition);out.write(1);out.write(key);out.write(0);
        return framed(out.toByteArray());
    }

    @Test void historicalLocalDefinitionChecksLinkChecksumAndVisibility() throws Exception {
        try(var parsed=parse("local.cpmmodel",linked(65,false))) {
            var doc=parsed.models().get(0).asset().document();
            assertEquals(36,doc.meshes().get(0).indexCount());
            assertTrue(doc.bindPose().ownHidden()[1]);
        }
        assertThrows(ModelImportException.class,()->parse("bad.cpmmodel",linked(66,false)));
        assertThrows(ModelImportException.class,()->parse("bad.cpmmodel",linked(65,true)));
        assertEquals(0,budget.used());
    }

    private static void chunk(DataOutputStream data,String name,byte[] body) throws IOException {
        data.writeInt(body.length);
        byte[] type=name.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        data.write(type);data.write(body);
        var crc=new CRC32();crc.update(type);crc.update(body);data.writeInt((int)crc.getValue());
    }

    private static byte[] skin(byte[] payload) throws IOException {
        var bytes=new ByteArrayOutputStream();
        var data=new DataOutputStream(bytes);
        data.writeLong(0x89504e470d0a1a0aL);
        chunk(data,"IHDR",ByteBuffer.allocate(13).putInt(64).putInt(64).put((byte)8).put((byte)6).array());
        var pixels=new byte[257*64];
        for(int i=0;i<payload.length;i++){
            int col=i<24?i/3:24+(i-24)/3;
            int channel=2-i%3;
            pixels[1+4*col+channel]=payload[i];
        }
        var compressed=new ByteArrayOutputStream();
        try(var zip=new DeflaterOutputStream(compressed)){zip.write(pixels);}
        chunk(data,"IDAT",compressed.toByteArray());
        chunk(data,"IEND",new byte[0]);
        return bytes.toByteArray();
    }

    private ImportResult parse(String name,byte[] bytes) throws Exception {
        var source=new ModelSource("binary",new ResourceKey(name),k->new ByteArrayInputStream(bytes));
        return new SpmModelParser().importModel(new ImportRequest(source,FormatHint.AUTO,
                DecodePolicy.conservative(),budget,new CancellationToken()));
    }

    @Test void fileAndSkinGiveSameGeometry() throws Exception {
        var model=model(false);
        try(var file=parse("test.cpmmodel",file(model));var png=parse("skin.png",skin(model))) {
            var a=file.models().get(0).asset().document().meshes().get(0);
            var b=png.models().get(0).asset().document().meshes().get(0);
            assertArrayEquals(a.vertices().positions(),b.vertices().positions());
            assertEquals(36,a.indexCount());
            assertEquals(-.125f,a.bounds().minX());
            assertEquals(.125f,a.bounds().maxY());
        }
        assertEquals(0,budget.used());
    }

    @Test void rejectOrdinarySkinLockedPackageAndCorruptChecksum() throws Exception {
        var corrupt=file(model(false));corrupt[corrupt.length-1]++;
        assertThrows(ModelImportException.class,()->parse("bad.cpmmodel",corrupt));
        assertEquals(ImportErrorCode.UNSUPPORTED_FORMAT,assertThrows(ModelImportException.class,
                ()->parse("ordinary.png",skin(new byte[]{83,1,2,3}))).diagnostic().code());
        assertEquals(ImportErrorCode.UNSUPPORTED_FEATURE,assertThrows(ModelImportException.class,
                ()->parse("lock.cpmmodel",file(model(true)))).diagnostic().code());
        assertEquals(0,budget.used());
    }
}
