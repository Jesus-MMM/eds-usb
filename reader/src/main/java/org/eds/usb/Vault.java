package org.eds.usb;

import java.io.IOException;

final class Vault {
    static { System.loadLibrary("edsusb"); }

    static native long unlock(int fd, byte[] password, int memoryKiB) throws IOException;
    static native long mountUsb(UsbDrive device, long size, int sector) throws IOException;
    static native long unlockUsb(long outer, long node, byte[] password, int memoryKiB) throws IOException;
    static native String list(long session, long directory) throws IOException;
    static native void lock(long session);
    static native long select(long session, long node) throws IOException;
    static native int read(long session, long position, byte[] buffer, int offset, int size)
            throws IOException;
}
