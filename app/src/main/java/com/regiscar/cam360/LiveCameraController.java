package com.regiscar.cam360;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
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
import java.util.Comparator;
import java.util.List;

/**
 * Probes all Android Camera2 devices exposed by the head unit.
 * Specifically detects the K4811 4-channel AHD 360° multiplexer (InitSetting.CAMERA_ID = 1,
 * native 1x4 vertical stack 1280x2880 or 1920x4320 across SurfaceTexture & YUV_420_888)
 * and sorts it FIRST ahead of single-channel Camera #0!
 */
public class LiveCameraController {

    public static class CameraInfo {
        public final String id;
        public final String label;
        public final String details;
        public final Size bestSize;
        public final Size fallbackSize;
        public final boolean isVerticalStack;
        public final boolean isQuad2x2;

        public CameraInfo(String id, String label, String details, Size bestSize, Size fallbackSize,
                          boolean isVerticalStack, boolean isQuad2x2) {
            this.id = id;
            this.label = label;
            this.details = details;
            this.bestSize = bestSize;
            this.fallbackSize = fallbackSize;
            this.isVerticalStack = isVerticalStack;
            this.isQuad2x2 = isQuad2x2;
        }
    }

    public interface StatusListener {
        void onCameraStatus(String status, boolean active, boolean inUseError);
    }

    private static volatile List<CameraInfo> cachedCameras = null;

    private final Context ctx;
    private final CameraManager manager;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private Surface activeSurface;
    private SurfaceTexture activeSurfaceTexture;
    private volatile boolean isOpening = false;
    private HandlerThread bgThread;
    private Handler bgHandler;
    private StatusListener listener;

    public LiveCameraController(Context ctx, StatusListener listener) {
        this.ctx = ctx;
        this.listener = listener;
        this.manager = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
    }

    public static void prewarmCameraCache(Context ctx) {
        if (cachedCameras != null && !cachedCameras.isEmpty()) return;
        try {
            LiveCameraController probe = new LiveCameraController(ctx.getApplicationContext(), null);
            probe.enumerateCamerasCached(true);
        } catch (Throwable ignored) {}
    }

    public boolean isOpenOrOpeningFor(SurfaceTexture st) {
        return st != null && st == activeSurfaceTexture && (isOpening || cameraDevice != null);
    }

    public List<CameraInfo> enumerateCamerasCached(boolean forceRefresh) {
        List<CameraInfo> snap = cachedCameras;
        if (!forceRefresh && snap != null && !snap.isEmpty()) {
            return snap;
        }
        List<CameraInfo> fresh = enumerateCameras();
        if (!fresh.isEmpty()) {
            cachedCameras = fresh;
        }
        return fresh;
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
                        : (facing == CameraCharacteristics.LENS_FACING_BACK ? "Traseira"
                        : (facing == CameraCharacteristics.LENS_FACING_FRONT ? "Frontal" : "Externa"));

                Size bestVertStack = null;
                Size best2x2 = null;
                Size bestStd = null;
                int maxW = 0, maxH = 0;

                StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    List<Size> allSizes = new ArrayList<Size>();
                    Size[] stSizes = map.getOutputSizes(SurfaceTexture.class);
                    if (stSizes != null) Collections.addAll(allSizes, stSizes);
                    Size[] yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                    if (yuvSizes != null) Collections.addAll(allSizes, yuvSizes);

                    for (Size s : allSizes) {
                        int w = s.getWidth(), h = s.getHeight();
                        if (w * h > maxW * maxH) {
                            maxW = w;
                            maxH = h;
                        }
                        // Priority 1: K4811 native 1x4 vertical stack (1280x2880 or 1920x4320 or any h >= w*2)
                        if (w == 1280 && h == 2880) {
                            bestVertStack = s;
                        } else if (w == 1920 && h == 4320 && bestVertStack == null) {
                            bestVertStack = s;
                        } else if (h >= w * 2 && w >= 640 && bestVertStack == null) {
                            bestVertStack = s;
                        }
                        // Priority 2: 2x2 quad grid (2560x1440)
                        if (w == 2560 && h == 1440) {
                            best2x2 = s;
                        }
                        // Priority 3: Standard HD (1920x1080 or 1280x720)
                        if (w == 1920 && h == 1080) {
                            bestStd = s;
                        } else if (w == 1280 && h == 720 && bestStd == null) {
                            bestStd = s;
                        }
                    }
                    if (bestStd == null && stSizes != null && stSizes.length > 0) {
                        bestStd = stSizes[0];
                    }
                }
                if (bestStd == null) bestStd = new Size(1280, 720);

                // Also detect K4811 FYT 360 camera property (InitSetting.CAMERA_ID = 1 sets sys.fyt.cvbs_2.height=2880)
                boolean k4811Prop360 = false;
                if ("1".equals(id) && bestVertStack == null) {
                    int propH = readIntProp("sys.fyt.cvbs_2.height", 0);
                    int propW = readIntProp("sys.fyt.cvbs_2.width", 0);
                    if (propH >= 2000 && propW >= 640) {
                        bestVertStack = new Size(propW, propH);
                        k4811Prop360 = true;
                    }
                }

                boolean verticalStack = (bestVertStack != null);
                boolean quad2x2 = (!verticalStack && best2x2 != null);
                Size chosen = verticalStack ? bestVertStack : (quad2x2 ? best2x2 : bestStd);

                String roleTag = verticalStack ? "360° 4-Câm 1×4" : (quad2x2 ? "360° 4-Câm 2×2" : faceStr);
                String det = roleTag + " • " + chosen.getWidth() + "x" + chosen.getHeight()
                        + (k4811Prop360 ? " [K4811]" : "")
                        + " (máx " + (maxW > 0 ? (maxW + "x" + maxH) : "720p") + ")";
                list.add(new CameraInfo(id, "Câm #" + id + " (" + roleTag + ")", det, chosen, bestStd, verticalStack, quad2x2));
            }

            // Sort so the true 4-channel 360° camera (1x4 vertical stack or 2x2 quad) ALWAYS comes FIRST!
            Collections.sort(list, new Comparator<CameraInfo>() {
                @Override
                public int compare(CameraInfo a, CameraInfo b) {
                    int sa = (a.isVerticalStack ? 3 : (a.isQuad2x2 ? 2 : ("1".equals(a.id) ? 1 : 0)));
                    int sb = (b.isVerticalStack ? 3 : (b.isQuad2x2 ? 2 : ("1".equals(b.id) ? 1 : 0)));
                    return sb - sa;
                }
            });
        } catch (Exception ignored) {}
        return list;
    }

    private static int readIntProp(String key, int def) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String v = (String) sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            if (v != null && v.length() > 0) return Integer.parseInt(v.trim());
        } catch (Throwable ignored) {}
        return def;
    }

    public void openCamera(final CameraInfo info, final TextureView textureView) {
        if (textureView == null || !textureView.isAvailable()) {
            notifyStatus("Superfície de vídeo ainda inicializando...", false, false);
            return;
        }
        openCameraToSurfaceTexture(info, textureView.getSurfaceTexture());
    }

    @SuppressLint("MissingPermission")
    public void openCameraToSurfaceTexture(final CameraInfo info, final SurfaceTexture surfaceTexture) {
        if (isOpenOrOpeningFor(surfaceTexture)) {
            return;
        }
        closeCamera();
        if (manager == null || info == null || surfaceTexture == null) {
            notifyStatus("Superfície de vídeo indisponível.", false, false);
            return;
        }
        startBgThread();
        isOpening = true;
        activeSurfaceTexture = surfaceTexture;
        notifyStatus("Abrindo " + info.label + " (" + info.bestSize.getWidth() + "x" + info.bestSize.getHeight() + ")...", false, false);
        try {
            manager.openCamera(info.id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    isOpening = false;
                    cameraDevice = camera;
                    startPreviewSession(info, surfaceTexture, info.bestSize, true);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    isOpening = false;
                    camera.close();
                    cameraDevice = null;
                    activeSurfaceTexture = null;
                    notifyStatus("Câm #" + info.id + " desconectada pelo sistema.", false, true);
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    isOpening = false;
                    camera.close();
                    cameraDevice = null;
                    activeSurfaceTexture = null;
                    boolean inUse = (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE);
                    String reason = inUse
                            ? "Em uso exclusivo pelo serviço 360 Panoramic (com.ivicar.avm)"
                            : ("Erro de hardware #" + error);
                    notifyStatus("Câm #" + info.id + ": " + reason, false, inUse);
                }
            }, bgHandler);
        } catch (SecurityException se) {
            isOpening = false;
            activeSurfaceTexture = null;
            notifyStatus("Permissão de câmera não concedida.", false, false);
        } catch (CameraAccessException cae) {
            isOpening = false;
            activeSurfaceTexture = null;
            boolean inUse = (cae.getReason() == CameraAccessException.CAMERA_IN_USE
                    || cae.getReason() == CameraAccessException.MAX_CAMERAS_IN_USE);
            notifyStatus("Hardware de câmera indisponível (" + cae.getReason() + ").", false, inUse);
        } catch (Exception e) {
            isOpening = false;
            activeSurfaceTexture = null;
            notifyStatus("Falha ao abrir câmera: " + e.getMessage(), false, false);
        }
    }

    private void startPreviewSession(final CameraInfo info, final SurfaceTexture st, final Size targetSize, final boolean allowFallbackSize) {
        try {
            if (st == null || cameraDevice == null) return;
            if (activeSurface != null) {
                try { activeSurface.release(); } catch (Exception ignored) {}
            }
            st.setDefaultBufferSize(targetSize.getWidth(), targetSize.getHeight());
            activeSurface = new Surface(st);
            final CaptureRequest.Builder req = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            req.addTarget(activeSurface);

            cameraDevice.createCaptureSession(Collections.singletonList(activeSurface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession session) {
                    if (cameraDevice == null) return;
                    captureSession = session;
                    try {
                        session.setRepeatingRequest(req.build(), null, bgHandler);
                        notifyStatus("● AO VIVO — " + info.label + " (" + targetSize.getWidth() + "x" + targetSize.getHeight() + ")", true, false);
                    } catch (Exception e) {
                        notifyStatus("Erro ao iniciar stream: " + e.getMessage(), false, false);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    if (allowFallbackSize && info.fallbackSize != null
                            && (info.fallbackSize.getWidth() != targetSize.getWidth() || info.fallbackSize.getHeight() != targetSize.getHeight())) {
                        startPreviewSession(info, st, info.fallbackSize, false);
                    } else {
                        notifyStatus("Falha ao configurar Câm #" + info.id + " (" + targetSize.getWidth() + "x" + targetSize.getHeight() + ")", false, false);
                    }
                }
            }, bgHandler);
        } catch (Exception e) {
            notifyStatus("Erro no preview: " + e.getMessage(), false, false);
        }
    }

    public void closeCamera() {
        isOpening = false;
        activeSurfaceTexture = null;
        try { if (captureSession != null) captureSession.close(); } catch (Exception ignored) {}
        captureSession = null;
        try { if (cameraDevice != null) cameraDevice.close(); } catch (Exception ignored) {}
        cameraDevice = null;
        try { if (activeSurface != null) activeSurface.release(); } catch (Exception ignored) {}
        activeSurface = null;
    }

    public void release() {
        closeCamera();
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

    private void notifyStatus(String msg, boolean active, boolean inUse) {
        if (listener != null) listener.onCameraStatus(msg, active, inUse);
    }
}
