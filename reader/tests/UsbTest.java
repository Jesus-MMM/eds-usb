package org.eds.usb;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.regex.*;

/** A simulated BOT device backed by a read-only disk image. */
public final class UsbTest implements UsbDrive.Transport {
    private final RandomAccessFile image;
    private ByteBuffer response;
    private int tag;
    private boolean detached;

    UsbTest(Path file) throws IOException {
        image = new RandomAccessFile(file.toFile(),"r");
    }

    public void send(byte[] bytes) throws IOException {
        if (detached) throw new IOException("Disconnected");
        ByteBuffer cbw=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.length!=31 || cbw.getInt()!=0x43425355 || bytes[12]!=(byte)0x80)
            throw new AssertionError("Invalid CBW");
        tag=cbw.getInt();
        response=ByteBuffer.allocate(cbw.getInt());
        cbw.order(ByteOrder.BIG_ENDIAN);
        switch (bytes[15]) {
            case 0: case 0x12: break;
            case 0x25:
                response.putInt(0,(int)(image.length()/512-1));
                response.putInt(4,512);
                break;
            case 0x28:
                if (Short.toUnsignedInt(cbw.getShort(22))*512!=response.capacity())
                    throw new AssertionError("Invalid READ(10)");
                image.seek(Integer.toUnsignedLong(cbw.getInt(17))*512);
                image.readFully(response.array());
                break;
            default: throw new AssertionError("Unexpected SCSI command");
        }
    }
    public int receive(byte[] bytes,int offset,int length) {
        if (response.hasRemaining()) response.get(bytes,offset,length);
        else ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(0x53425355).putInt(tag);
        return length;
    }
    public void close() {
        try { image.close(); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public void clearInput() {}
    public void reset() {}

    private static long find(long session,long dir,String name) throws IOException {
        String listing=Vault.list(session,dir);
        Matcher entry=Pattern.compile("\\[([0-9]+),\""+Pattern.quote(name)+"\"").matcher(listing);
        if (!entry.find()) throw new AssertionError(listing);
        return Long.parseLong(entry.group(1));
    }

    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]);
        byte[] expected=Files.readAllBytes(dir.resolve("test.mp4"));
        for (String disk:new String[]{"usb.img","dos.img","gpt.img"}) {
            UsbTest transport=new UsbTest(dir.resolve(disk));
            try (UsbDrive device=new UsbDrive(transport)) {
                long outer=Vault.mountUsb(device,device.size,device.sector);
                long node=find(outer,find(outer,0,"media"),"video.luks");
                long inner=Vault.unlockUsb(outer,node,"prueba".getBytes(),65536);
                Vault.lock(outer);
                if (Vault.select(inner,find(inner,0,"test.mp4"))!=expected.length)
                    throw new AssertionError("Length");
                byte[] result=new byte[expected.length];
                for (int end=result.length; end>0;) {
                    int start=Math.max(0,end-73133);
                    if (Vault.read(inner,start,result,start,end-start)!=end-start)
                        throw new AssertionError("Short read");
                    end=start;
                }
                if (!Arrays.equals(expected,result)) throw new AssertionError("Incorrect media");
                transport.detached=true;
                try {
                    Vault.read(inner,expected.length-1024,result,0,1024);
                    throw new AssertionError("Expected disconnect");
                } catch (IOException expectedError) {
                    Vault.lock(inner);
                }
                System.out.println(disk+": OK");
            }
        }
    }
}
