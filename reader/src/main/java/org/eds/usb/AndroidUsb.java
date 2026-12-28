package org.eds.usb;

import android.hardware.usb.*;
import java.io.IOException;

final class AndroidUsb implements UsbDrive.Transport {
    private final UsbDeviceConnection connection;
    private final UsbInterface iface;
    private final UsbEndpoint in, out;

    static UsbInterface storage(UsbDevice device) {
        for (int i=0; i<device.getInterfaceCount(); i++) {
            UsbInterface u = device.getInterface(i);
            if (u.getInterfaceClass()==UsbConstants.USB_CLASS_MASS_STORAGE &&
                    u.getInterfaceSubclass()==6 && u.getInterfaceProtocol()==0x50) return u;
        }
        return null;
    }

    AndroidUsb(UsbManager manager, UsbDevice device) throws IOException {
        iface = storage(device);
        if (iface==null) throw new IOException("Se requiere almacenamiento USB de tipo SCSI/BOT.");
        UsbEndpoint input = null, output = null;
        for (int i=0; i<iface.getEndpointCount(); i++) {
            UsbEndpoint ep = iface.getEndpoint(i);
            if (ep.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection()==UsbConstants.USB_DIR_IN) input=ep;
            else output=ep;
        }
        if (input==null || output==null) throw new IOException("Faltan canales de transferencia USB.");
        in=input;
        out=output;
        connection = manager.openDevice(device);
        if (connection==null) throw new IOException("No se pudo abrir la memoria USB.");
        if (!connection.claimInterface(iface,true)) {
            connection.close();
            throw new IOException("La USB está ocupada. Cierra otras aplicaciones que la usen.");
        }
    }

    public void send(byte[] bytes) throws IOException {
        if (connection.bulkTransfer(out,bytes,bytes.length,3000)!=bytes.length)
            throw new IOException("No se pudo comunicar con la memoria USB.");
    }
    public int receive(byte[] bytes,int offset,int length) {
        return connection.bulkTransfer(in,bytes,offset,length,3000);
    }
    private void clear(UsbEndpoint ep) {
        connection.controlTransfer(0x02,1,0,ep.getAddress(),null,0,1000);
    }
    public void clearInput() { clear(in); }
    public void reset() {
        connection.controlTransfer(0x21,0xff,0,iface.getId(),null,0,1000);
        clear(in);
        clear(out);
    }
    public void close() {
        connection.releaseInterface(iface);
        connection.close();
    }
}
