package dev.spm.core.format.cpm;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;

/** Bounds every sub-reader by its declared length, including nested part payloads. */
final class ModernBlocks {
    private final ByteBuffer bytes;
    private ModernBlocks(ByteBuffer bytes) { this.bytes=bytes; }
    ModernBlocks(byte[] data) { this(ByteBuffer.wrap(data)); }

    int remaining() { return bytes.remaining(); }
    void end() throws IOException { if (remaining()!=0) throw new IOException("Trailing CPM bytes"); }
    int u8() throws IOException {
        if (!bytes.hasRemaining()) throw new EOFException("Short CPM field");
        return bytes.get()&255;
    }
    int i16() throws IOException { return (short)((u8()<<8)|u8()); }
    int integer() throws IOException { return number(false); }
    private int number(boolean signed) throws IOException {
        int b=u8(), bits=signed?6:7;
        boolean negative=signed && (b&64)!=0;
        long n=b&((1<<bits)-1);
        while ((b&128)!=0) {
            if (bits>28) throw new IOException("CPM integer overflow");
            b=u8();
            n|=(long)(b&127)<<bits;
            bits+=7;
        }
        if (n>Integer.MAX_VALUE) throw new IOException("CPM integer overflow");
        return negative?-(int)n:(int)n;
    }
    double[] fixed() throws IOException {
        return new double[]{i16()/682d,i16()/682d,i16()/682d};
    }
    double[] xyz() throws IOException {
        return new double[]{number(true)/682d,number(true)/682d,number(true)/682d};
    }
    ModernBlocks block(int max) throws IOException {
        int n=integer();
        if (n>max || n>remaining()) throw new IOException("Invalid CPM block length");
        var child=bytes.slice(bytes.position(),n);
        bytes.position(bytes.position()+n);
        return new ModernBlocks(child);
    }
    String text() throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(block(32767).bytes).toString();
    }
    byte[] copy() {
        byte[] data=new byte[remaining()];
        bytes.get(data);
        return data;
    }
    void header() throws IOException {
        if (u8()!=83) throw new IOException("Invalid CPM header");
    }
    void check() throws IOException {
        int sum=0;
        for (int i=1;i<bytes.position();i++) sum+=bytes.get(i)&255;
        if ((short)sum!=i16()) throw new IOException("CPM checksum mismatch");
    }
}
