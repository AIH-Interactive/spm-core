package dev.spm.core.format.cpm;

import dev.spm.core.api.CancellationToken;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.zip.*;

/** Non-interlaced, 8-bit RGB(A) skin input. No desktop imaging APIs. */
final class SkinPayload {
    private SkinPayload() {}
    static final long MAGIC=0x89504e470d0a1a0aL;

    private static int paeth(int a,int b,int c) {
        int x=Math.abs(b-c), y=Math.abs(a-c), z=Math.abs(a+b-2*c);
        return x<=y && x<=z?a:y<=z?b:c;
    }

    static byte[] extract(byte[] data,CancellationToken token) throws IOException {
        var in=ByteBuffer.wrap(data);
        if (data.length<45 || in.getLong()!=MAGIC) return null;
        var compressed=new ByteArrayOutputStream();
        int stride=0;
        boolean end=false;
        while (in.remaining()>=12) {
            token.check();
            int length=in.getInt(), kind=in.getInt(), start=in.position();
            if (length<0 || length>in.remaining()-4) return null;
            var crc=new CRC32();
            crc.update(data,start-4,length+4);
            if ((int)crc.getValue()!=in.getInt(start+length)) return null;
            if (kind==0x49484452) {
                if (start!=16 || length!=13 || in.getInt()!=64 || in.getInt()!=64 || in.get()!=8) return null;
                stride=switch(in.get()) {case 6 -> 4; case 2 -> 3; default -> 0;};
                if (stride==0 || in.get()!=0 || in.get()!=0 || in.get()!=0) return null;
            } else if (kind==0x49444154) {
                if (stride==0 || length>65536-compressed.size()) return null;
                compressed.write(data,start,length);
            } else if (kind==0x49454e44) {
                end=length==0 && in.remaining()==4;
                break;
            }
            in.position(start+length+4);
        }
        if (!end || stride==0) return null;
        int row=64*stride+1;
        byte[] pixels;
        try(var inflater=new InflaterInputStream(new ByteArrayInputStream(compressed.toByteArray()))) {
            pixels=inflater.readNBytes(64*row+1);
        }
        if (pixels.length!=64*row) return null;
        var output=new ByteArrayOutputStream();
        boolean slim=false, skinFirst=false;
        for (int y=0;y<64;y++) {
            token.check();
            int filter=pixels[y*row]&255;
            if (filter>4) return null;
            for (int x=0;x<64;x++) {
                int p=y*row+1+x*stride;
                for(int j=p;j<p+stride;j++) {
                    int a=x==0?0:pixels[j-stride]&255;
                    int b=y==0?0:pixels[j-row]&255;
                    int c=y==0||x==0?0:pixels[j-row-stride]&255;
                    pixels[j]=(byte)(pixels[j]+switch(filter) {
                        case 1 -> a; case 2 -> b; case 3 -> (a+b)/2; case 4 -> paeth(a,b,c); default -> 0;
                    });
                }
                if ((slots(y,slim)&(1L<<x))==0) continue;
                output.write(pixels[p+2]);output.write(pixels[p+1]);output.write(pixels[p]);
                if(output.size()==3) {
                    if (pixels[p+2]!=83) return null;
                    skinFirst=pixels[p+1]==11 && pixels[p]==1;
                }
                if (output.size()==6 && skinFirst) slim=pixels[p+2]==0;
                if ((rgbOnly(y)&(1L<<x))==0) output.write(stride==4?pixels[p+3]:255);
            }
        }
        return output.toByteArray();
    }

    // Row masks encode the technical channel positions in the pinned CPM template.
    private static long slots(int y,boolean slim) {
        if (y<8) return 0xff0000ffff0000ffL;
        if (y<16) return 0;
        if (y<48) {
            if (y%16<4) return slim?0xfffc0ff0000ff00fL:0xfff00ff0000ff00fL;
            return slim?0xffc0000000000000L:0xff00000000000000L;
        }
        if (y<52) return slim?0xfc0ffc0ff00ff00fL:0xf00ff00ff00ff00fL;
        return slim?0xc000c00000000000L:0;
    }
    private static long rgbOnly(int y) {
        if (y<8) return 0xff0000ffL;
        if (y<16 || y>=32 && y<48) return 0;
        if (y<20) return 0xfffc0ff0000ff00fL;
        if (y<32) return 0xffc0000000000000L;
        return y<52?0xfc0ff00f0000L:0xc00000000000L;
    }
}
