package com.regiscar.cam360;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Dedicated 1:1 Orthographic Top-Down OpenGL ES 2.0 Surface for interactive 4-corner
 * Image Stitching calibration (allows isolating Front + Left cameras with 50/50 X-ray overlap
 * and dragging the 4 (X, Y) vertices / edges in real time at 60 FPS).
 */
public class StitchCalibGlView extends GLSurfaceView {

    public interface SurfaceReadyListener {
        void onCalibSurfaceTextureReady(SurfaceTexture st);
    }

    private final CalibRenderer renderer;
    private SurfaceReadyListener readyListener;

    public StitchCalibGlView(Context context) {
        super(context);
        setEGLContextClientVersion(2);
        setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        getHolder().setFormat(PixelFormat.TRANSLUCENT);
        setZOrderMediaOverlay(true);

        renderer = new CalibRenderer(new SurfaceReadyListener() {
            @Override public void onCalibSurfaceTextureReady(final SurfaceTexture st) {
                post(new Runnable() {
                    @Override public void run() {
                        if (readyListener != null) readyListener.onCalibSurfaceTextureReady(st);
                    }
                });
            }
        });
        setRenderer(renderer);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }

    public void setSurfaceReadyListener(SurfaceReadyListener l) {
        this.readyListener = l;
        SurfaceTexture st = renderer.getOesSurfaceTexture();
        if (st != null && l != null) {
            l.onCalibSurfaceTextureReady(st);
        }
    }

    public void setStitchFeedMode(final int mode) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setFeedMode(mode); }
        });
    }

    public void setStitchConfig(final StitchConfig cfg) {
        if (cfg == null) return;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setConfig(cfg); }
        });
    }

    public void setOesAutoLayout(final int layout) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setOesAutoLayout(layout); }
        });
    }

    public void pushAvmYuvFrame(byte[] nv21, int w, int h) {
        renderer.pushYuvFrame(nv21, w, h);
    }

    private static class CalibRenderer implements Renderer {
        private final StitchBowlRenderer stitchBowl = new StitchBowlRenderer();
        private final SurfaceReadyListener cb;
        private int viewW = 640, viewH = 540;

        CalibRenderer(SurfaceReadyListener cb) {
            this.cb = cb;
        }

        SurfaceTexture getOesSurfaceTexture() {
            return stitchBowl.getOesSurfaceTexture();
        }

        void setFeedMode(int mode) {
            stitchBowl.setFeedMode(mode);
        }

        void setConfig(StitchConfig cfg) {
            stitchBowl.setConfig(cfg);
        }

        void setOesAutoLayout(int layout) {
            stitchBowl.setOesAutoLayout(layout);
        }

        void pushYuvFrame(byte[] nv21, int w, int h) {
            stitchBowl.updateYuvFrame(nv21, w, h);
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            stitchBowl.initGl();
            if (cb != null && stitchBowl.getOesSurfaceTexture() != null) {
                cb.onCalibSurfaceTextureReady(stitchBowl.getOesSurfaceTexture());
            }
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            viewW = Math.max(1, width);
            viewH = Math.max(1, height);
            GLES20.glViewport(0, 0, viewW, viewH);
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            stitchBowl.updateFrameTextures();
            GLES20.glClearColor(0.05f, 0.07f, 0.10f, 1.0f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
            GLES20.glViewport(0, 0, viewW, viewH);

            float spanY = StitchConfig.CALIB_WORLD_SPAN;
            float spanX = spanY * (viewW / (float) viewH);
            if (stitchBowl.hasStitchedBowl()) {
                stitchBowl.drawCalibrationPlane(spanX, spanY);
            } else if (stitchBowl.hasAnyLiveFeed()) {
                stitchBowl.drawSingleCameraBackdrop(0);
            }
        }
    }
}
