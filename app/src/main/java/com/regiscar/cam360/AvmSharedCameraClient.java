package com.regiscar.cam360;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Direct AIDL Binder client for the K4811 OEM 360 Panoramic exported camera service:
 *   Action: "com.nwd.360.ACTION_GDCAMERA_SERVICE" (package: com.ivicar.avm)
 *   Interface: com.autonavi.amapauto.gdarcameraservice.IGDCameraService
 *
 * Allows RegisCar 360 to receive LIVE YUV420/NV21 frames simultaneously alongside com.ivicar.avm
 * via SharedMemory (ParcelFileDescriptor, 20-byte header with CAN_READ=0 / CAN_WRITE=1 handshake)
 * without killing or conflicting with background 360 DVR recording!
 */
public class AvmSharedCameraClient {

    private static final String SERVICE_ACTION = "com.nwd.360.ACTION_GDCAMERA_SERVICE";
    private static final String SERVICE_PKG = "com.ivicar.avm";
    private static final String DESC_SERVICE = "com.autonavi.amapauto.gdarcameraservice.IGDCameraService";
    private static final String DESC_CALLBACK = "com.autonavi.amapauto.gdarcameraservice.IGDCameraStateCallBack";
    private static final String CLIENT_ID = "com.regiscar.cam360";

    // Exact transaction codes from IGDCameraService$Stub
    private static final int TX_REGISTER_CB = 1;
    private static final int TX_UNREGISTER_CB = 2;
    private static final int TX_IS_SUPPORT = 3;
    private static final int TX_IS_CONNECTED = 5;
    private static final int TX_INIT_CAMERA = 7;
    private static final int TX_OPEN_CAMERA = 8;
    private static final int TX_CLOSE_CAMERA = 9;
    private static final int TX_UNINIT_CAMERA = 10;

    // Exact callback transaction codes from IGDCameraStateCallBack$Stub
    private static final int CB_ON_CONNECTED = 1;
    private static final int CB_ON_DISCONNECTED = 2;
    private static final int CB_ON_OPENED = 3;
    private static final int CB_ON_CLOSED = 4;
    private static final int CB_ON_ERROR = 5;

    // SharedMemUtils 20-byte header protocol
    private static final int HEADER_SIZE = 20;
    private static final byte FLAG_CAN_READ = 0;
    private static final byte FLAG_CAN_WRITE = 1;

    public interface FrameListener {
        void onAvmStatus(String status, boolean live);
        void onAvmYuvFrame(byte[] nv21Data, int width, int height);
    }

    private final Context ctx;
    private final FrameListener listener;
    private IBinder remoteService;
    private boolean bound = false;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread readerThread;
    private ParcelFileDescriptor activePfd;
    private volatile int frameWidth = 1280;
    private volatile int frameHeight = 720;
    private volatile int frameSize = 1280 * 720 * 3 / 2;
    private volatile long frameCount = 0;

    private final Binder callbackBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            switch (code) {
                case INTERFACE_TRANSACTION:
                    if (reply != null) reply.writeString(DESC_CALLBACK);
                    return true;
                case CB_ON_CONNECTED:
                    data.enforceInterface(DESC_CALLBACK);
                    notifyStatus("AVM Bridge conectado • solicitando stream...", false);
                    if (reply != null) reply.writeNoException();
                    return true;
                case CB_ON_DISCONNECTED:
                    data.enforceInterface(DESC_CALLBACK);
                    notifyStatus("AVM Bridge desconectado pelo serviço 360.", false);
                    stopReader();
                    if (reply != null) reply.writeNoException();
                    return true;
                case CB_ON_OPENED:
                    data.enforceInterface(DESC_CALLBACK);
                    ParcelFileDescriptor pfd = null;
                    if (data.readInt() != 0) {
                        pfd = ParcelFileDescriptor.CREATOR.createFromParcel(data);
                    }
                    int fmt = 0, dType = 0, useType = 0, w = 1280, h = 720, sz = 0;
                    String camId = "0";
                    if (data.readInt() != 0) {
                        // Exact field order of ArCameraOpenResultParam.writeToParcel
                        fmt = data.readInt();
                        dType = data.readInt();
                        useType = data.readInt();
                        w = data.readInt();
                        h = data.readInt();
                        camId = data.readString();
                        sz = data.readInt();
                    }
                    data.readString(); // clientId
                    if (reply != null) reply.writeNoException();
                    handleCameraOpened(pfd, w, h, sz, fmt);
                    return true;
                case CB_ON_CLOSED:
                    data.enforceInterface(DESC_CALLBACK);
                    int closeCode = data.readInt();
                    String closeMsg = data.readString();
                    notifyStatus("AVM Bridge encerrado (" + closeCode + "): " + closeMsg, false);
                    stopReader();
                    if (reply != null) reply.writeNoException();
                    return true;
                case CB_ON_ERROR:
                    data.enforceInterface(DESC_CALLBACK);
                    int errCode = data.readInt();
                    String errMsg = data.readString();
                    notifyStatus("AVM Bridge erro #" + errCode + ": " + errMsg, false);
                    if (reply != null) reply.writeNoException();
                    return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            remoteService = service;
            notifyStatus("Conectado ao serviço AVM 360 • iniciando câmera ao vivo...", false);
            new Thread(new Runnable() {
                @Override public void run() { startHandshake(); }
            }, "AvmBridge-Handshake").start();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            remoteService = null;
            stopReader();
            notifyStatus("Serviço AVM 360 desconectado.", false);
        }
    };

    public AvmSharedCameraClient(Context ctx, FrameListener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    public boolean connect() {
        disconnect();
        try {
            Intent intent = new Intent(SERVICE_ACTION);
            intent.setPackage(SERVICE_PKG);
            boolean ok = ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE);
            bound = ok;
            if (!ok) {
                notifyStatus("Serviço AVM 360 (com.ivicar.avm) não disponível neste dispositivo.", false);
            } else {
                notifyStatus("Conectando ao serviço AVM 360...", false);
            }
            return ok;
        } catch (Exception e) {
            notifyStatus("Falha ao conectar AVM Bridge: " + e.getMessage(), false);
            return false;
        }
    }

    public void disconnect() {
        stopReader();
        IBinder svc = remoteService;
        if (svc != null) {
            try { callSimpleString(svc, TX_CLOSE_CAMERA); } catch (Exception ignored) {}
            try { callSimpleString(svc, TX_UNINIT_CAMERA); } catch (Exception ignored) {}
            try { callCallbackBinder(svc, TX_UNREGISTER_CB); } catch (Exception ignored) {}
        }
        remoteService = null;
        if (bound) {
            try { ctx.unbindService(conn); } catch (Exception ignored) {}
            bound = false;
        }
    }

    public boolean isStreaming() {
        return running.get() && frameCount > 0;
    }

    private void startHandshake() {
        IBinder svc = remoteService;
        if (svc == null) return;
        try {
            callCallbackBinder(svc, TX_REGISTER_CB);
            callSimpleString(svc, TX_IS_SUPPORT);
            callSimpleString(svc, TX_IS_CONNECTED);
            // initCamera(clientId, GDArCameraParam{NV21=17, sharedMem=0, useType=0, 1280, 720, "0"}, null)
            boolean inited = callInitCamera(svc, 17, 0, 0, 1280, 720, "0");
            boolean opened = callSimpleString(svc, TX_OPEN_CAMERA);
            if (!inited && !opened) {
                notifyStatus("Serviço AVM respondeu mas não iniciou o fluxo compartilhado.", false);
            }
        } catch (Exception e) {
            notifyStatus("Erro no handshake AVM Bridge: " + e.getMessage(), false);
        }
    }

    private boolean callSimpleString(IBinder svc, int txCode) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SERVICE);
            data.writeString(CLIENT_ID);
            svc.transact(txCode, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private boolean callCallbackBinder(IBinder svc, int txCode) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SERVICE);
            data.writeString(CLIENT_ID);
            data.writeStrongBinder(callbackBinder);
            svc.transact(txCode, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private boolean callInitCamera(IBinder svc, int fmt, int dataType, int useType, int w, int h, String camId) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SERVICE);
            data.writeString(CLIENT_ID);
            // GDArCameraParam non-null marker + 5 ints + String
            data.writeInt(1);
            data.writeInt(fmt);
            data.writeInt(dataType);
            data.writeInt(useType);
            data.writeInt(w);
            data.writeInt(h);
            data.writeString(camId);
            // Surface = null (0) -> use SharedMemory mode
            data.writeInt(0);
            svc.transact(TX_INIT_CAMERA, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private void handleCameraOpened(final ParcelFileDescriptor pfd, int w, int h, int sz, int fmt) {
        stopReader();
        if (pfd == null) {
            notifyStatus("AVM Bridge abriu sem memória compartilhada (PFD nulo).", false);
            return;
        }
        activePfd = pfd;
        frameWidth = (w > 160 && w <= 3840) ? w : 1280;
        frameHeight = (h > 120 && h <= 2160) ? h : 720;
        int expectedYuv = frameWidth * frameHeight * 3 / 2;
        frameSize = (sz >= expectedYuv) ? sz : expectedYuv;
        frameCount = 0;

        running.set(true);
        notifyStatus("● AO VIVO (AVM Bridge " + frameWidth + "x" + frameHeight + ")", true);

        readerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readSharedMemoryLoop(pfd);
            }
        }, "AvmBridge-ShmReader");
        readerThread.start();
    }

    private void readSharedMemoryLoop(ParcelFileDescriptor pfd) {
        final int yuvBytes = frameWidth * frameHeight * 3 / 2;
        final int mapLen = Math.max(HEADER_SIZE + frameSize, HEADER_SIZE + yuvBytes);
        byte[] frameBuf = new byte[yuvBytes];
        byte[] hdr = new byte[HEADER_SIZE];

        // Primary path: mmap ashmem/fd via FileChannel (zero-copy, ultra-fast)
        MappedByteBuffer mapped = null;
        FileChannel rwChannel = null;
        try {
            // Try opening /proc/self/fd/<fd> as rw RandomAccessFile so FileChannel.map(READ_WRITE) works on Android 10
            int fdNum = pfd.getFd();
            RandomAccessFile raf = new RandomAccessFile("/proc/self/fd/" + fdNum, "rw");
            rwChannel = raf.getChannel();
            mapped = rwChannel.map(FileChannel.MapMode.READ_WRITE, 0, mapLen);
        } catch (Throwable ignored) {
            mapped = null;
        }

        if (mapped != null) {
            try {
                // Signal ready for server write
                mapped.put(0, FLAG_CAN_WRITE);
                while (running.get()) {
                    byte flag = mapped.get(0);
                    if (flag == FLAG_CAN_READ) {
                        for (int i = 0; i < HEADER_SIZE; i++) hdr[i] = mapped.get(i);
                        int offset = readBigEndianInt(hdr, 2);
                        if (offset < HEADER_SIZE || offset + yuvBytes > mapLen) offset = HEADER_SIZE;
                        mapped.position(offset);
                        mapped.get(frameBuf, 0, yuvBytes);
                        // Hand buffer back to com.ivicar.avm for next frame
                        mapped.put(0, FLAG_CAN_WRITE);
                        frameCount++;
                        if (listener != null) {
                            listener.onAvmYuvFrame(frameBuf, frameWidth, frameHeight);
                        }
                    } else {
                        Thread.sleep(10);
                    }
                }
            } catch (Throwable t) {
                if (running.get()) {
                    notifyStatus("AVM Bridge leitura interrompida: " + t.getMessage(), false);
                }
            } finally {
                try { if (rwChannel != null) rwChannel.close(); } catch (Exception ignored) {}
            }
            return;
        }

        // Fallback path: FileInputStream read if /proc/self/fd rw mapping is restricted
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(pfd.getFileDescriptor());
            while (running.get()) {
                fis.getChannel().position(0);
                int rHdr = fis.read(hdr, 0, HEADER_SIZE);
                if (rHdr == HEADER_SIZE && hdr[0] == FLAG_CAN_READ) {
                    int offset = readBigEndianInt(hdr, 2);
                    if (offset < HEADER_SIZE) offset = HEADER_SIZE;
                    fis.getChannel().position(offset);
                    int got = 0;
                    while (got < yuvBytes) {
                        int n = fis.read(frameBuf, got, yuvBytes - got);
                        if (n <= 0) break;
                        got += n;
                    }
                    if (got == yuvBytes) {
                        frameCount++;
                        if (listener != null) listener.onAvmYuvFrame(frameBuf, frameWidth, frameHeight);
                    }
                }
                Thread.sleep(33);
            }
        } catch (Throwable t) {
            if (running.get()) {
                notifyStatus("AVM Bridge fallback erro: " + t.getMessage(), false);
            }
        } finally {
            try { if (fis != null) fis.close(); } catch (Exception ignored) {}
        }
    }

    private static int readBigEndianInt(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private void stopReader() {
        running.set(false);
        if (readerThread != null) {
            try { readerThread.join(250); } catch (Exception ignored) {}
            readerThread = null;
        }
        if (activePfd != null) {
            try { activePfd.close(); } catch (Exception ignored) {}
            activePfd = null;
        }
    }

    private void notifyStatus(String msg, boolean live) {
        if (listener != null) listener.onAvmStatus(msg, live);
    }
}
