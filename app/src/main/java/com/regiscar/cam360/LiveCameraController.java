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
 * Probes all Android Camera2 devices exposed by the head unit (especially K4811 4-channel AHD 1x4
 * vertical stack 1280x2880 / 1920x4320 from TP2850 / TP9950) and renders live hardware-accelerated
 * preview either to a TextureView or directly to an OpenGL SurfaceTexture for 60 FPS Image Stitching.
 */
public class LiveCameraController {

    public static class CameraInfo {
        public final String id;
        public final String label;
        public final String details;
        public final Size bestSize;
        public final boolean isVerticalStack;

        public CameraInfo(String id, String label, String details, Size bestSize, boolean isVerticalStack) {
            this.id = id;
            this.label = label;
            this.details = details;
            this.bestSize = bestSize;
            this.isVerticalStack = isVerticalStack;
        }
    }

    public interface StatusListener {
        void onCameraStatus(String status, boolean active, boolean inUseError);
    }

    private final Context ctx;
    private final CameraManager manager;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private Surface activeSurface;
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
                        : (facing == CameraCharacteristics.LENS_FACING_BACK ? "AHD 360"
                        : (facing == CameraCharacteristics.LENS_FACING_FRONT ? "Frontal" : "Externa / USB"));

                Size best = new Size(1280, 720);
                Size bestVertStack = null;
                Size best2x2 = null;
                Size bestStd = null;
                int maxW = 0, maxH = 0;

                StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                    if (sizes != null && sizes.length > 0) {
                        best = sizes[0];
                        for (Size s : sizes) {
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
                            } else if (h >= w * 2 && bestVertStack == null) {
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
                    }
                }

                boolean verticalStack = false;
                if (bestVertStack != null) {
                    best = bestVertStack;
                    verticalStack = true;
                } else if (best2x2 != null) {
                    best = best2x2;
                } else if (bestStd != null) {
                    best = bestStd;
                }

                String fmtTag = verticalStack ? " [1×4 K4811]" : "";
                String det = faceStr + " • " + best.getWidth() + "x" + best.getHeight() + fmtTag
                        + " (máx " + (maxW > 0 ? (maxW + "x" + maxH) : "720p") + ")";
                list.add(new CameraInfo(id, "Câmera #" + id + " (" + faceStr + ")", det, best, verticalStack));
            }
        } catch (Exception ignored) {}
        return list;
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
        closeCamera();
        if (manager == null || info == null || surfaceTexture == null) {
            notifyStatus("Superfície de vídeo indisponível.", false, false);
            return;
        }
        startBgThread();
        notifyStatus("Abrindo " + info.label + " (" + info.bestSize.getWidth() + "x" + info.bestSize.getHeight() + ")...", false, false);
        try {
            manager.openCamera(info.id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    cameraDevice = camera;
                    startPreviewSession(info, surfaceTexture);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    cameraDevice = null;
                    notifyStatus("Câmera #" + info.id + " desconectada pelo sistema.", false, true);
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    cameraDevice = null;
                    boolean inUse = (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE);
                    String reason = inUse
                            ? "Em uso exclusivo pelo serviço 360 Panoramic (com.ivicar.avm)"
                            : ("Erro de hardware #" + error);
                    notifyStatus("Câmera #" + info.id + ": " + reason, false, inUse);
                }
            }, bgHandler);
        } catch (SecurityException se) {
            notifyStatus("Permissão de câmera não concedida.", false, false);
        } catch (CameraAccessException cae) {
            boolean inUse = (cae.getReason() == CameraAccessException.CAMERA_IN_USE
                    || cae.getReason() == CameraAccessException.MAX_CAMERAS_IN_USE);
            notifyStatus("Hardware de câmera indisponível (" + cae.getReason() + ").", false, inUse);
        } catch (Exception e) {
            notifyStatus("Falha ao abrir câmera: " + e.getMessage(), false, false);
        }
    }

    private void startPreviewSession(final CameraInfo info, SurfaceTexture st) {
        try {
            if (st == null || cameraDevice == null) return;
            st.setDefaultBufferSize(info.bestSize.getWidth(), info.bestSize.getHeight());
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
                        String modeTag = info.isVerticalStack ? " • 4 Câm 1×4" : "";
                        notifyStatus("● AO VIVO — " + info.label + " (" + info.bestSize.getWidth() + "x" + info.bestSize.getHeight() + modeTag + ")", true, false);
                    } catch (Exception e) {
                        notifyStatus("Erro ao iniciar stream: " + e.getMessage(), false, false);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession session) {
                    notifyStatus("Falha ao configurar sessão de preview da câmera #" + info.id, false, false);
                }
            }, bgHandler);
        } catch (Exception e) {
            notifyStatus("Erro no preview: " + e.getMessage(), false, false);
        }
    }

    public void closeCamera() {
        try { if (captureSession != null) captureSession.close(); } catch (Exception ignored) {}
        captureSession = null;
        try { if (cameraDevice != null) cameraDevice.close(); } catch (Exception ignored) {}
        cameraDevice = null;
        try { if (activeSurface != null) activeSurface.release(); } catch (Exception ignored) {}
        activeSurface = null;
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
