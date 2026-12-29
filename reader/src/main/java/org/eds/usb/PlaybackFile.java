package org.eds.usb;

import android.content.Context;
import android.os.*;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.IOException;

/** Seekable read-only descriptor for LibVLC. No path, socket or temporary file. */
final class PlaybackFile extends ProxyFileDescriptorCallback implements AutoCloseable {
    private final HandlerThread io = new HandlerThread("LUKS media");
    private final long session, length;
    final ParcelFileDescriptor fd;
    volatile boolean failed;

    PlaybackFile(Context context, long session, long node) throws IOException {
        this.session = session;
        length = Vault.select(session,node);
        io.start();
        try {
            fd = context.getSystemService(StorageManager.class).openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY,this,new Handler(io.getLooper()));
        } catch (IOException | RuntimeException e) {
            io.quitSafely();
            throw e;
        }
    }

    @Override public long onGetSize() { return length; }

    @Override public int onRead(long pos,int size,byte[] bytes) throws ErrnoException {
        try {
            return Math.max(0,Vault.read(session,pos,bytes,0,size));
        } catch (IOException e) {
            failed = true;
            throw new ErrnoException("read",OsConstants.EIO,e);
        }
    }

    @Override public void onRelease() { io.quitSafely(); }

    @Override public void close() {
        try { fd.close(); } catch (IOException ignored) { io.quitSafely(); }
    }
}
