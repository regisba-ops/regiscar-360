package com.regiscar.cam360;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Probes all Android Camera2 devices exposed by the head unit (e.g. TP2850 / TP9950 / USB UVC)
 * and renders live hardware-accelerated preview on a TextureView.
 */
public class LiveCameraController {

    public static class CameraInfo {
        public final String id;
        public final String label;
        public final String details;
        public final Size bestSize;

        public CameraInfo(String id, String label, String details, Size bestSize) {
            this.id = id;
            this.label = label;
            this.details = details;
            this.bestSize = bestSize;
        }
    }

    public interface StatusListener {
        void onCameraStatus(String status, boolean active);
    }

    private final Context ctx;
    private final CameraManager manager;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private HandlerThread bgThread;
    private Handler bgHandler;
    private StatusListener listener;

    public LiveCameraController(Context ctx, StatusListener listener) {
        this.ctx = ctx;
        this.listener = listener;
        this.manager = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
    }

    public List<CameraInfo> enumerateCameras() {
        List<CameraInfo> list = new ArrayList<CameraInfo>();
        if (manager == null) return list;
        try {
            String[] ids = manager.getCameraIdList();
            for (String id : ids) {
                CameraCharacteristics cc = manager.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                String faceStr = (facing == null) ? "Externa"
                        : (facing == CameraCharacteristics.LENS_FACING_BACK ? "Traseira / AHD"
                        : (facing == CameraCharacteristics.LENS_FACING_FRONT ? "Frontal" : "Externa / USB"));

                Size best = new Size(1280, 720);
                int maxW = 0, maxH = 0;
                StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                    if (sizes != null && sizes.length > 0) {
                        best = sizes[0];
                        for (Size s : sizes) {
                            if (s.getWidth() * s.getHeight() > maxW * maxH) {
                                maxW = s.getWidth();
                                maxH = s.getHeight();
                            }
                            if (s.getWidth() == 1280 && s.getHeight() == 720) {
                                best = s;
                            }
                        }
                    }
                }
                String det = faceStr + " • Máx " + (maxW > 0 ? (maxW + "x" + maxH) : "720p");
                list.add(new CameraInfo(id, "Câmera #" + id + " (" + faceStr + ")", det, best));
            }
        } catch (Exception ignored) {}
        return list;
    }

    @SuppressLint("MissingPermission")
    public void openCamera(final CameraInfo info, final TextureView textureView) {
        closeCamera();
        if (manager == null || info == null || textureView == null || !textureView.isAvailable()) {
            notifyStatus("Superfície de vídeo ainda inicializando...", false);
            return;
        }
        startBgThread();
        notifyStatus("Abrindo " + info.label + "...", false);
        try {
            manager.openCamera(info.id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    startPreviewSession(info, textureView);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                    notifyStatus("Câmera #" + info.id + " desconectada pelo sistema.", false);
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                    String reason = (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE)
                            ? "Em uso exclusivo pelo serviço 360 Panoramic (com.ivicar.avm)"
                            : ("Erro de hardware #" + error);
                    notifyStatus("Câmera #" + info.id + ": " + reason, false);
                }
            }, bgHandler);
        } catch (SecurityException se) {
            notifyStatus("Permissão de câmera não concedida.", false);
        } catch (CameraAccessException cae) {
            notifyStatus("Hardware de câmera indisponível (" + cae.getReason() + ").", false);
        } catch (Exception e) {
            notifyStatus("Falha ao abrir câmera: " + e.getMessage(), false);
        }
    }

    private void startPreviewSession(final CameraInfo info, TextureView textureView) {
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null || cameraDevice == null) return;
            st.setDefaultBufferSize(info.bestSize.getWidth(), info.bestSize.getHeight());
            Surface surface = new Surface(st);
            final CaptureRequest.Builder req = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(surface);

            cameraDevice.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    if (cameraDevice == null) return;
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(req.build(), null, bgHandler);
                        notifyStatus("● AO VIVO — " + info.label + " (" + info.bestSize.getWidth() + "x" + info.bestSize.getHeight() + ")", true);
                    } catch (Exception e) {
                        notifyStatus("Erro ao iniciar stream: " + e.getMessage(), false);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    notifyStatus("Falha ao configurar sessão de preview da câmera #" + info.id, false);
                }
            }, bgHandler);
        } catch (Exception e) {
            notifyStatus("Erro no preview: " + e.getMessage(), false);
        }
    }

    public void closeCamera() {
        try { if (captureSession != null) captureSession.close(); } catch (Exception ignored) {}
        captureSession = null;
        try { if (cameraDevice != null) cameraDevice.close(); } catch (Exception ignored) {}
        cameraDevice = null;
        stopBgThread();
    }

    private void startBgThread() {
        if (bgThread == null) {
            bgThread = new HandlerThread("RegisCar360-CamThread");
            bgThread.start();
            bgHandler = new Handler(bgThread.getLooper());
        }
    }

    private void stopBgThread() {
        if (bgThread != null) {
            try {
                bgThread.quitSafely();
                bgThread.join(400);
            } catch (Exception ignored) {}
            bgThread = null;
            bgHandler = null;
        }
    }

    private void notifyStatus(String msg, boolean active) {
        if (listener != null) listener.onCameraStatus(msg, active);
    }
}
