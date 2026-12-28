package org.eds.usb;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Read-only SCSI over USB Mass Storage Bulk-Only Transport, LUN 0. */
final class UsbDrive implements AutoCloseable {
    interface Transport {
        void send(byte[] bytes) throws IOException;
        int receive(byte[] bytes, int offset, int length) throws IOException;
        void clearInput();
        void reset();
        void close();
    }

    private final Transport bus;
    private final byte[] cache = new byte[65536];
    private int tag, cached;
    private long start = -1;
    private boolean closed;
    final long size;
    final int sector;

    UsbDrive(Transport bus) throws IOException {
        this.bus = bus;
        try {
            command(new byte[]{0x12,0,0,0,36,0}, new byte[36], 36); // INQUIRY
            command(new byte[6], new byte[0], 0); // TEST UNIT READY
            byte[] capacity = new byte[32];
            command(new byte[]{0x25,0,0,0,0,0,0,0,0,0}, capacity, 8);
            ByteBuffer data = ByteBuffer.wrap(capacity);
            long last = Integer.toUnsignedLong(data.getInt());
            if (last == 0xffffffffL) {
                byte[] cdb = new byte[16];
                cdb[0] = (byte)0x9e;
                cdb[1] = 0x10;
                cdb[13] = 32;
                command(cdb, capacity, 32);
                last = data.getLong(0);
                data.position(8);
            }
            sector = data.getInt();
            if (sector < 512 || sector > 4096 || Integer.bitCount(sector)!=1 ||
                    last < 0 || last >= Long.MAX_VALUE/sector)
                throw new IOException("Capacidad o sector USB no compatible.");
            size = (last+1)*sector;
        } catch (IOException | RuntimeException e) {
            bus.close();
            throw e;
        }
    }

    private void command(byte[] cdb, byte[] data, int length) throws IOException {
        for (int attempt=0; attempt<3; attempt++) {
            try {
                if (transfer(cdb,data,length)) return;
                // Clear UNIT ATTENTION after insertion and allow spinning disks to start.
                transfer(new byte[]{3,0,0,0,18,0},new byte[18],18);
            } catch (IOException e) {
                if (attempt==2) throw e;
                bus.reset();
            }
            try { Thread.sleep(200); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Lectura cancelada.",e);
            }
        }
        throw new IOException("La unidad USB no está lista o rechazó la lectura.");
    }

    private boolean transfer(byte[] cdb, byte[] data, int length) throws IOException {
        ByteBuffer cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN);
        cbw.putInt(0x43425355).putInt(++tag).putInt(length).put((byte)0x80)
                .put((byte)0).put((byte)cdb.length).put(cdb);
        bus.send(cbw.array());
        int done = 0;
        while (done < length) {
            // Older Android releases truncate bulk requests above 16 KiB.
            int count = Math.min(16384,length-done);
            int n = bus.receive(data,done,count);
            if (n < 0) { bus.clearInput(); break; }
            done += n;
            if (n < count) break;
        }
        byte[] status = new byte[13];
        int n = bus.receive(status,0,13);
        if (n < 0) {
            bus.clearInput();
            n = bus.receive(status,0,13);
        }
        ByteBuffer csw = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN);
        if (n!=13 || csw.getInt()!=0x53425355 || csw.getInt()!=tag ||
                (status[12]!=0 && status[12]!=1))
            throw new IOException("Respuesta USB inválida. Reconecta la memoria.");
        return status[12]==0 && done==length && csw.getInt()==0;
    }

    // Called by Rust via JNI. Only encrypted sectors and outer metadata are cached.
    synchronized byte[] readAt(long offset, int length) throws IOException {
        if (closed || offset<0 || length<0 || length>cache.length || offset>size-length)
            throw new IOException("Lectura USB fuera de rango.");
        byte[] result = new byte[length];
        int done = 0;
        while (done<length) {
            long pos = offset+done;
            if (start<0 || pos<start || pos>=start+cached) {
                start = -1;
                long aligned = pos/cache.length*cache.length;
                cached = (int)Math.min(cache.length,size-aligned);
                long lba = aligned/sector;
                int blocks = cached/sector;
                ByteBuffer cdb;
                if (lba + blocks <= 0x100000000L) {
                    cdb = ByteBuffer.allocate(10);
                    cdb.put((byte)0x28).put((byte)0).putInt((int)lba).put((byte)0).putShort((short)blocks);
                } else {
                    cdb = ByteBuffer.allocate(16);
                    cdb.put((byte)0x88).put((byte)0).putLong(lba).putInt(blocks);
                }
                command(cdb.array(),cache,cached);
                start = aligned;
            }
            int index = (int)(pos-start);
            int count = Math.min(length-done,cached-index);
            System.arraycopy(cache,index,result,done,count);
            done += count;
        }
        return result;
    }

    @Override public synchronized void close() {
        if (!closed) {
            closed = true;
            Arrays.fill(cache,(byte)0);
            bus.close();
        }
    }
}
