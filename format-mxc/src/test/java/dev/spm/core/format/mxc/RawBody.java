package dev.spm.core.format.mxc;
import java.io.*;
/** Independent protobuf writer for synthetic contract fixtures. */
final class RawBody {
    private final ByteArrayOutputStream out=new ByteArrayOutputStream();
    RawBody varint(long v){while((v&~127L)!=0){out.write((int)(v&127)|128);v>>>=7;}out.write((int)v);return this;}
    RawBody tag(int f,int wire){return varint(((long)f)<<3|wire);}
    RawBody u32(int f,long value){return tag(f,0).varint(value);}
    RawBody bool(int f,boolean value){return u32(f,value?1:0);}
    RawBody f32(int f,float value){
        tag(f,5);
        int bits=Float.floatToRawIntBits(value);
        for(int i=0;i<32;i+=8) out.write(bits>>>i);
        return this;
    }
    RawBody f64(int f,double value){
        tag(f,1);
        long bits=Double.doubleToRawLongBits(value);
        for(int i=0;i<64;i+=8) out.write((int)(bits>>>i));
        return this;
    }
    RawBody text(int f,String value){return bytes(f,value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    RawBody msg(int f,RawBody value){return bytes(f,value.bytes());}
    RawBody bytes(int f,byte[] value){tag(f,2).varint(value.length);out.write(value,0,value.length);return this;}
    RawBody raw(byte[] value){out.write(value,0,value.length);return this;}
    byte[] toByteArray(){return out.toByteArray();}
    private byte[] bytes(){return out.toByteArray();}
    RawBody packed32(int f,int[] values){RawBody p=new RawBody();for(int v:values)p.varint(Integer.toUnsignedLong(v));return bytes(f,p.toByteArray());}
    RawBody packed64(int f,long[] values){RawBody p=new RawBody();for(long v:values)p.varint(v);return bytes(f,p.toByteArray());}
    RawBody packedFloats(int f,float...values){RawBody p=new RawBody();for(float x:values){int bits=Float.floatToRawIntBits(x);p.out.write(bits);p.out.write(bits>>8);p.out.write(bits>>16);p.out.write(bits>>24);}return bytes(f,p.toByteArray());}
}
