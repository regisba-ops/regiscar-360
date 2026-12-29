package com.regiscar.cam360;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.view.MotionEvent;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 60 FPS Dual-Viewport OpenGL ES 2.0 360° Around-View Monitor (AVM) renderer:
 * - Left 34% viewport: Top-Down Bird's-Eye 360° view of the selected Garage car + parking stall markings + radar zones
 * - Right 66% viewport: Multi-Angle 3D view (Front, Rear, Left, Right, Narrow Curb, Free 360° Touch Orbit)
 * Supports dynamic Garage body silhouettes (Hatch, SUV, Sedan, Pickup, Coupé), metallic paint colors,
 * animated articulated doors, transparent chassis X-ray mode, steering trajectory arcs, and optional live camera transparency.
 */
public class Car3DGlView extends GLSurfaceView {

    public static final int VIEW_FRONT = 0;
    public static final int VIEW_REAR = 1;
    public static final int VIEW_LEFT = 2;
    public static final int VIEW_RIGHT = 3;
    public static final int VIEW_3D_FRONT = 4;
    public static final int VIEW_3D_REAR = 5;
    public static final int VIEW_DUAL_CURB = 6;
    public static final int VIEW_ORBIT_AUTO = 7;

    public interface ViewInteractionListener {
        void onViewModeChanged(int newMode);
    }

    public interface SurfaceReadyListener {
        void onOesSurfaceTextureReady(SurfaceTexture surfaceTexture);
    }

    private final AvmRenderer renderer;
    private ViewInteractionListener interactionListener;
    private SurfaceReadyListener surfaceReadyListener;
    private float lastTouchX, lastTouchY;
    private boolean draggingRight = false;

    public Car3DGlView(Context context, boolean transparentBg) {
        super(context);
        setEGLContextClientVersion(2);
        if (transparentBg) {
            setEGLConfigChooser(8, 8, 8, 8, 16, 0);
            getHolder().setFormat(PixelFormat.TRANSLUCENT);
            setZOrderMediaOverlay(true);
        } else {
            setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        }
        renderer = new AvmRenderer(context.getApplicationContext(), transparentBg, new SurfaceReadyListener() {
            @Override public void onOesSurfaceTextureReady(final SurfaceTexture st) {
                post(new Runnable() {
                    @Override public void run() {
                        if (surfaceReadyListener != null) surfaceReadyListener.onOesSurfaceTextureReady(st);
                    }
                });
            }
        });
        setRenderer(renderer);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }

    public void setInteractionListener(ViewInteractionListener l) {
        this.interactionListener = l;
    }

    public void setSurfaceReadyListener(SurfaceReadyListener l) {
        this.surfaceReadyListener = l;
        SurfaceTexture existing = renderer.getOesSurfaceTexture();
        if (existing != null && l != null) {
            l.onOesSurfaceTextureReady(existing);
        }
    }

    public SurfaceTexture getOesSurfaceTexture() {
        return renderer.getOesSurfaceTexture();
    }

    public void setStitchFeedMode(final int mode) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setStitchFeedMode(mode); }
        });
    }

    public void setStitchConfig(final StitchConfig cfg) {
        if (cfg == null) return;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setStitchConfig(cfg); }
        });
    }

    public void setOesAutoLayout(final int autoLayout) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setOesAutoLayout(autoLayout); }
        });
    }

    public void pushAvmYuvFrame(byte[] nv21, int w, int h) {
        renderer.pushAvmYuvFrame(nv21, w, h);
    }

    public void setCarProfile(final CarProfileSync.Car3DProfile profile) {
        if (profile == null) return;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setCarProfile(profile); }
        });
    }

    public void setViewMode(final int mode) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setViewMode(mode); }
        });
    }

    public void setDoorsOpen(final boolean open) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.targetDoorOpen = open ? 1f : 0f; }
        });
    }

    public void setTransparentChassis(final boolean transparent) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.transparentChassis = transparent; }
        });
    }

    public void setSteerAngleDeg(final float deg) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.targetSteerDeg = Math.max(-32f, Math.min(32f, deg)); }
        });
    }

    public void setCameraOverlayMode(final boolean overlayOnly) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.cameraOverlayMode = overlayOnly; }
        });
    }

    public void setHazardLights(final boolean on) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.hazardLights = on; }
        });
    }

    public void setRealisticCarMode(final boolean realistic) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.realisticCarMode = realistic; }
        });
    }

    public void setPlateConfig(final String plateText, final String plateCity, final int plateStyle) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.updatePlateConfig(plateText, plateCity, plateStyle); }
        });
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return true;
        boolean verticalSplit = (h > w);
        int splitX = (int) (w * 0.34f);
        int splitY = (int) (h * 0.44f);

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = e.getX();
                lastTouchY = e.getY();
                boolean inTopDownPanel = verticalSplit ? (e.getY() < splitY) : (e.getX() < splitX);
                if (inTopDownPanel) {
                    draggingRight = false;
                    // Interactive quadrant tap on Top-Down Bird's-Eye panel!
                    float nx = verticalSplit ? ((e.getX() / (float) w) - 0.5f) : ((e.getX() / (float) splitX) - 0.5f);
                    float ny = verticalSplit ? ((e.getY() / (float) splitY) - 0.5f) : ((e.getY() / (float) h) - 0.5f);
                    final int newMode;
                    if (Math.abs(nx) < 0.17f && Math.abs(ny) < 0.18f) {
                        newMode = VIEW_ORBIT_AUTO;
                    } else if (Math.abs(ny) >= Math.abs(nx)) {
                        newMode = (ny < 0) ? VIEW_FRONT : VIEW_REAR;
                    } else {
                        newMode = (nx < 0) ? VIEW_LEFT : VIEW_RIGHT;
                    }
                    setViewMode(newMode);
                    if (interactionListener != null) {
                        post(new Runnable() {
                            @Override public void run() { interactionListener.onViewModeChanged(newMode); }
                        });
                    }
                } else {
                    draggingRight = true;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (draggingRight) {
                    final float dx = e.getX() - lastTouchX;
                    final float dy = e.getY() - lastTouchY;
                    lastTouchX = e.getX();
                    lastTouchY = e.getY();
                    queueEvent(new Runnable() {
                        @Override public void run() { renderer.orbitBy(dx, dy); }
                    });
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                draggingRight = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    // =========================================================================
    // OPENGL ES 2.0 DUAL-VIEWPORT RENDERER
    // =========================================================================
    private static class AvmRenderer implements Renderer {
        private static final String VERT_SHADER =
                "uniform mat4 uMVP;\n" +
                "uniform mat4 uModel;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec3 aNorm;\n" +
                "varying vec3 vNorm;\n" +
                "varying vec3 vWorldPos;\n" +
                "void main() {\n" +
                "  vec4 wp = uModel * vec4(aPos, 1.0);\n" +
                "  vWorldPos = wp.xyz;\n" +
                "  vNorm = normalize(mat3(uModel) * aNorm);\n" +
                "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
                "}\n";

        private static final String FRAG_SHADER =
                "precision mediump float;\n" +
                "uniform vec4 uColor;\n" +
                "uniform vec3 uCamPos;\n" +
                "uniform float uShiny;\n" +
                "uniform float uUnlit;\n" +
                "varying vec3 vNorm;\n" +
                "varying vec3 vWorldPos;\n" +
                "void main() {\n" +
                "  if (uUnlit > 0.5) {\n" +
                "    gl_FragColor = uColor;\n" +
                "    return;\n" +
                "  }\n" +
                "  vec3 N = normalize(vNorm);\n" +
                "  vec3 L1 = normalize(vec3(5.5, 6.8, 4.2));\n" +
                "  vec3 L2 = normalize(vec3(-5.0, 3.5, -4.5));\n" +
                "  vec3 V = normalize(uCamPos - vWorldPos);\n" +
                "  float diff1 = max(dot(N, L1), 0.0);\n" +
                "  float diff2 = max(dot(N, L2), 0.0) * 0.28;\n" +
                "  vec3 H = normalize(L1 + V);\n" +
                "  float spec = pow(max(dot(N, H), 0.0), 42.0) * uShiny * 0.55;\n" +
                "  float rim = pow(1.0 - max(dot(N, V), 0.0), 3.0) * 0.22 * uShiny;\n" +
                "  float hemi = 0.24 + 0.14 * max(N.y, 0.0);\n" +
                "  vec3 col = uColor.rgb * (hemi + diff1 * 0.54 + diff2) + vec3(0.95, 0.98, 1.0) * (spec + rim);\n" +
                "  gl_FragColor = vec4(clamp(col, 0.0, 1.0), uColor.a);\n" +
                "}\n";

        private int program;
        private int hMVP, hModel, hPos, hNorm, hColor, hCamPos, hShiny, hUnlit;

        // Photorealistic Multi-Angle Sprite Pipeline (Honda Fit 2007 Prata RGBA textures!)
        private static final String SPRITE_VERT =
                "uniform mat4 uMVP;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec2 aUv;\n" +
                "varying vec2 vUv;\n" +
                "void main() {\n" +
                "  vUv = aUv;\n" +
                "  gl_Position = uMVP * vec4(aPos, 1.0);\n" +
                "}\n";

        private static final String SPRITE_FRAG =
                "precision mediump float;\n" +
                "uniform sampler2D uTex;\n" +
                "uniform float uAlpha;\n" +
                "uniform float uFlipX;\n" +
                "varying vec2 vUv;\n" +
                "void main() {\n" +
                "  vec2 uv = vec2((uFlipX > 0.5) ? (1.0 - vUv.x) : vUv.x, vUv.y);\n" +
                "  vec4 c = texture2D(uTex, uv);\n" +
                "  if (c.a < 0.02) discard;\n" +
                "  gl_FragColor = vec4(c.rgb, c.a * uAlpha);\n" +
                "}\n";

        private static final int TEX_TOP = 0;
        private static final int TEX_3D_FRONT = 1;
        private static final int TEX_3D_REAR = 2;
        private static final int TEX_FRONT = 3;
        private static final int TEX_REAR = 4;
        private static final int TEX_LEFT = 5;
        private static final int TEX_RIGHT = 6;
        private static final int TEX_3D_FRONT_MIRROR = 7;
        private static final int TEX_3D_REAR_MIRROR = 8;

        private final Context appCtx;
        private int spriteProg;
        private int shMVP, shPos, shUv, shTex, shAlpha, shFlipX;
        private final int[] fitTexIds = new int[9];
        private final float[] fitTexAspects = new float[]{0.54f, 1.50f, 1.50f, 1.32f, 1.32f, 1.85f, 1.85f, 1.50f, 1.50f};
        private int plateTexId = 0;
        private boolean fitTexturesLoaded = false;
        private boolean plateTexturesDirty = false;
        private int nextProgressiveSlot = -1; // -1=done, 0..8=upload 1 sprite per frame so camera starts INSTANTLY!
        private Bitmap cachedProgressivePlateBmp = null;
        private String curPlateText = "";
        private String curPlateCity = "";
        private int curPlateStyle = PlateGenerator.STYLE_MERCOSUL;
        private FloatBuffer topSpriteVbo;
        private FloatBuffer ndcSpriteVbo;
        private FloatBuffer plate3dFrontVbo;
        private FloatBuffer plate3dRearVbo;
        private final float[] identityM = new float[16];
        private final float[] spriteM = new float[16];

        private volatile boolean realisticCarMode = true;
        private volatile boolean hasRealisticForCurrentCar = true;
        private String realisticSetId = "fit2007";

        private final boolean transparentBg;
        private final SurfaceReadyListener surfaceReadyCb;
        private final StitchBowlRenderer stitchBowl = new StitchBowlRenderer();
        private volatile boolean cameraOverlayMode = false;
        private int screenW = 1280, screenH = 720;

        // Car visual state
        private int bodyType = CarProfileSync.BODY_HATCH;
        private float paintR = 0.74f, paintG = 0.78f, paintB = 0.83f;
        private volatile boolean transparentChassis = false;
        private volatile float targetDoorOpen = 0f;
        private float curDoorOpen = 0f;
        private volatile float targetSteerDeg = 0f;
        private float curSteerDeg = 0f;
        private volatile boolean hazardLights = false;
        private float wheelSpinDeg = 0f;

        // Camera interpolation state
        private int viewMode = VIEW_3D_FRONT;
        private float targetYaw = 158f, curYaw = 158f;     // degrees (0 = rear, 180 = front)
        private float targetPitch = 20f, curPitch = 20f;   // degrees above horizon
        private float targetDist = 5.4f, curDist = 5.4f;
        private float targetLookZ = 0.1f, curLookZ = 0.1f;
        private float targetLookY = 0.55f, curLookY = 0.55f;
        private boolean autoOrbit = false;
        private float pulseTime = 0f;

        // Reusable geometry meshes
        private Mesh unitBox;
        private Mesh roundedBody;
        private Mesh wheelCyl;
        private Mesh cabinTrap;

        // Scratch matrices
        private final float[] projM = new float[16];
        private final float[] viewM = new float[16];
        private final float[] vpM = new float[16];
        private final float[] modelM = new float[16];
        private final float[] mvpM = new float[16];

        AvmRenderer(Context appCtx, boolean transparentBg, SurfaceReadyListener surfaceReadyCb) {
            this.appCtx = appCtx;
            this.transparentBg = transparentBg;
            this.surfaceReadyCb = surfaceReadyCb;
            Matrix.setIdentityM(identityM, 0);
            this.curPlateText = PlateGenerator.readSavedRegisCarPlate();
            this.curPlateCity = PlateGenerator.readSavedPlateCity();
            this.curPlateStyle = PlateGenerator.readSavedPlateStyle();
        }

        void updatePlateConfig(String text, String city, int style) {
            this.curPlateText = (text == null || text.trim().isEmpty()) ? PlateGenerator.readSavedRegisCarPlate() : text.trim().toUpperCase(java.util.Locale.US);
            this.curPlateCity = city == null ? "" : city.trim().toUpperCase(java.util.Locale.US);
            this.curPlateStyle = style;
            this.plateTexturesDirty = true;
        }

        SurfaceTexture getOesSurfaceTexture() {
            return stitchBowl.getOesSurfaceTexture();
        }

        void setStitchFeedMode(int mode) {
            stitchBowl.setFeedMode(mode);
        }

        void setStitchConfig(StitchConfig cfg) {
            stitchBowl.setConfig(cfg);
        }

        void setOesAutoLayout(int autoLayout) {
            stitchBowl.setOesAutoLayout(autoLayout);
        }

        void pushAvmYuvFrame(byte[] nv21, int w, int h) {
            stitchBowl.updateYuvFrame(nv21, w, h);
        }

        private String curPaintColorId = RealisticCarRecolorer.COLOR_ORIGINAL;

        void setCarProfile(CarProfileSync.Car3DProfile p) {
            this.bodyType = p.bodyType;
            this.paintR = Color.red(p.paintColor) / 255f;
            this.paintG = Color.green(p.paintColor) / 255f;
            this.paintB = Color.blue(p.paintColor) / 255f;
            String nextSet = CarProfileSync.resolveRealisticSetId(p);
            this.hasRealisticForCurrentCar = (nextSet != null && !nextSet.isEmpty());
            boolean setChanged = this.hasRealisticForCurrentCar && !nextSet.equals(this.realisticSetId);
            if (this.hasRealisticForCurrentCar) {
                this.realisticSetId = nextSet;
            }
            String nextColor = (p.paintColorId == null || p.paintColorId.isEmpty())
                    ? RealisticCarRecolorer.COLOR_ORIGINAL : p.paintColorId;
            boolean colorChanged = !nextColor.equalsIgnoreCase(this.curPaintColorId);
            this.curPaintColorId = nextColor;
            if ((colorChanged || setChanged) && fitTexturesLoaded && hasRealisticForCurrentCar) {
                scheduleProgressiveRealisticUpload();
            }
        }

        private boolean shouldUseRealisticCar() {
            return realisticCarMode && hasRealisticForCurrentCar && fitTexturesLoaded;
        }

        void setViewMode(int mode) {
            this.viewMode = mode;
            this.autoOrbit = (mode == VIEW_ORBIT_AUTO);
            switch (mode) {
                case VIEW_FRONT:
                    targetYaw = 180f; targetPitch = 15f; targetDist = 4.6f; targetLookZ = 0.35f; targetLookY = 0.58f;
                    break;
                case VIEW_REAR:
                    targetYaw = 0f; targetPitch = 16f; targetDist = 4.7f; targetLookZ = -0.35f; targetLookY = 0.58f;
                    break;
                case VIEW_LEFT:
                    targetYaw = 270f; targetPitch = 17f; targetDist = 5.3f; targetLookZ = 0f; targetLookY = 0.52f;
                    break;
                case VIEW_RIGHT:
                    targetYaw = 90f; targetPitch = 17f; targetDist = 5.3f; targetLookZ = 0f; targetLookY = 0.52f;
                    break;
                case VIEW_3D_FRONT:
                    targetYaw = 152f; targetPitch = 19f; targetDist = 5.2f; targetLookZ = 0.15f; targetLookY = 0.55f;
                    break;
                case VIEW_3D_REAR:
                    targetYaw = 32f; targetPitch = 21f; targetDist = 5.3f; targetLookZ = -0.15f; targetLookY = 0.55f;
                    break;
                case VIEW_DUAL_CURB:
                    targetYaw = 180f; targetPitch = 52f; targetDist = 5.6f; targetLookZ = 0.25f; targetLookY = 0.2f;
                    break;
                case VIEW_ORBIT_AUTO:
                    targetPitch = 23f; targetDist = 5.6f; targetLookZ = 0f; targetLookY = 0.55f;
                    break;
            }
        }

        void orbitBy(float dx, float dy) {
            autoOrbit = false;
            targetYaw -= dx * 0.42f;
            targetPitch = Math.max(8f, Math.min(72f, targetPitch + dy * 0.30f));
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig config) {
            // TURBO REVERSE STARTUP: initialize live camera SurfaceTexture FIRST (< 15ms)
            // BEFORE loading car meshes or sprites so Camera2 opens IMMEDIATELY in parallel!
            stitchBowl.initGl();
            if (surfaceReadyCb != null && stitchBowl.getOesSurfaceTexture() != null) {
                surfaceReadyCb.onOesSurfaceTextureReady(stitchBowl.getOesSurfaceTexture());
            }

            program = buildProgram(VERT_SHADER, FRAG_SHADER);
            hMVP = GLES20.glGetUniformLocation(program, "uMVP");
            hModel = GLES20.glGetUniformLocation(program, "uModel");
            hColor = GLES20.glGetUniformLocation(program, "uColor");
            hCamPos = GLES20.glGetUniformLocation(program, "uCamPos");
            hShiny = GLES20.glGetUniformLocation(program, "uShiny");
            hUnlit = GLES20.glGetUniformLocation(program, "uUnlit");
            hPos = GLES20.glGetAttribLocation(program, "aPos");
            hNorm = GLES20.glGetAttribLocation(program, "aNorm");

            unitBox = createBoxMesh();
            roundedBody = createRoundedCarBodyMesh();
            wheelCyl = createWheelCylinderMesh(20);
            cabinTrap = createRoundedCabinMesh();

            initRealisticSpritePipeline();

            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int width, int height) {
            screenW = Math.max(1, width);
            screenH = Math.max(1, height);
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            pulseTime += 0.035f;
            if (autoOrbit) {
                targetYaw += 0.55f;
                wheelSpinDeg = (wheelSpinDeg + 2.2f) % 360f;
            }
            // Smooth camera & animation interpolation
            curYaw = lerpAngle(curYaw, targetYaw, 0.12f);
            curPitch += (targetPitch - curPitch) * 0.12f;
            curDist += (targetDist - curDist) * 0.12f;
            curLookZ += (targetLookZ - curLookZ) * 0.12f;
            curLookY += (targetLookY - curLookY) * 0.12f;
            curDoorOpen += (targetDoorOpen - curDoorOpen) * 0.14f;
            curSteerDeg += (targetSteerDeg - curSteerDeg) * 0.16f;

            stitchBowl.updateFrameTextures();
            if (nextProgressiveSlot >= 0) {
                stepProgressiveRealisticUpload();
            } else if (plateTexturesDirty && fitTexturesLoaded) {
                plateTexturesDirty = false;
                scheduleProgressiveRealisticUpload();
            }

            if (transparentBg && cameraOverlayMode && !stitchBowl.hasAnyLiveFeed()) {
                GLES20.glClearColor(0f, 0f, 0f, 0f);
            } else {
                GLES20.glClearColor(0.05f, 0.07f, 0.10f, 1f);
            }
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);

            boolean verticalSplit = (screenH > screenW);
            int splitX = (int) (screenW * 0.34f);
            int rightW = screenW - splitX;
            int topH = (int) (screenH * 0.44f);
            int bottomH = screenH - topH;

            // --- VIEWPORT 1: TOP-DOWN BIRD'S-EYE 360° VIEW (Left 34% in Landscape; Top 44% in Vertical Tesla!) ---
            int vp1W = verticalSplit ? screenW : splitX;
            int vp1H = verticalSplit ? topH : screenH;
            if (verticalSplit) {
                GLES20.glViewport(0, bottomH, screenW, topH);
            } else {
                GLES20.glViewport(0, 0, splitX, screenH);
            }
            float leftAspect = (float) vp1W / (float) Math.max(1, vp1H);
            Matrix.perspectiveM(projM, 0, verticalSplit ? 40f : 36f, leftAspect, 0.5f, 45f);
            // Car front faces -Z so it points straight UP!
            float topEyeY = verticalSplit ? 9.6f : 11.2f;
            Matrix.setLookAtM(viewM, 0, 0f, topEyeY, 0.01f, 0f, 0f, 0f, 0f, 0f, -1f);
            Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0);

            if (stitchBowl.hasStitchedBowl()) {
                stitchBowl.drawStitchedBowl(vpM, true);
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, 0f, topEyeY, 0.01f);
            } else {
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, 0f, topEyeY, 0.01f);
                drawParkingGround(true);
            }
            drawRadarAndViewCone();
            drawSteeringGuidelines(true);
            if (shouldUseRealisticCar()) {
                drawRealisticCarTopDown();
            } else {
                drawCar3D();
            }

            // --- VIEWPORT 2: MULTI-ANGLE 3D BOWL OR SINGLE LIVE CAMERA (Right 66% in Landscape; Bottom 56% in Vertical Tesla!) ---
            int vp2W = verticalSplit ? screenW : rightW;
            int vp2H = verticalSplit ? bottomH : screenH;
            if (verticalSplit) {
                GLES20.glViewport(0, 0, screenW, bottomH);
            } else {
                GLES20.glViewport(splitX, 0, rightW, screenH);
            }
            float rightAspect = (float) vp2W / (float) Math.max(1, vp2H);
            Matrix.perspectiveM(projM, 0, 44f, rightAspect, 0.3f, 65f);

            double yawRad = Math.toRadians(curYaw);
            double pitchRad = Math.toRadians(curPitch);
            float horiz = (float) (curDist * Math.cos(pitchRad));
            float ex = (float) (horiz * Math.sin(yawRad));
            float ez = (float) (horiz * Math.cos(yawRad));
            float ey = curLookY + (float) (curDist * Math.sin(pitchRad));

            Matrix.setLookAtM(viewM, 0, ex, ey, ez, 0f, curLookY, curLookZ, 0f, 1f, 0f);
            Matrix.multiplyMM(vpM, 0, projM, 0, viewM, 0);

            boolean isSingleCamAngle = (viewMode == VIEW_FRONT || viewMode == VIEW_REAR
                    || viewMode == VIEW_LEFT || viewMode == VIEW_RIGHT);

            if (stitchBowl.hasAnyLiveFeed() && !stitchBowl.hasStitchedBowl()) {
                // Single-camera feed (AVM Bridge or 1-channel Camera #0): show full uncropped live view (never fake-sliced!)
                stitchBowl.drawSingleCameraBackdrop(0);
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, ex, ey, ez);
                drawSteeringGuidelines(false);
                if (!isSingleCamAngle) {
                    if (shouldUseRealisticCar()) drawRealisticCarRightViewport(vp2W, vp2H);
                    else drawCar3D();
                }
            } else if (stitchBowl.hasStitchedBowl() && isSingleCamAngle) {
                // Full-screen fisheye-undistorted single camera view (Front/Rear/Left/Right) + 3D steering lines!
                int dir = (viewMode == VIEW_FRONT) ? 0 : (viewMode == VIEW_REAR ? 1 : (viewMode == VIEW_LEFT ? 2 : 3));
                stitchBowl.drawSingleCameraBackdrop(dir);
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, ex, ey, ez);
                drawSteeringGuidelines(false);
            } else if (stitchBowl.hasStitchedBowl()) {
                // Full 360° 3D Curved Bowl Image Stitching wrapped around the car!
                stitchBowl.drawStitchedBowl(vpM, false);
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, ex, ey, ez);
                drawSteeringGuidelines(false);
                if (shouldUseRealisticCar()) drawRealisticCarRightViewport(vp2W, vp2H);
                else drawCar3D();
            } else {
                GLES20.glUseProgram(program);
                GLES20.glUniform3f(hCamPos, ex, ey, ez);
                if (!cameraOverlayMode) {
                    drawParkingGround(false);
                }
                drawSteeringGuidelines(false);
                if (shouldUseRealisticCar()) drawRealisticCarRightViewport(vp2W, vp2H);
                else drawCar3D();
            }
        }

        private void initRealisticSpritePipeline() {
            spriteProg = buildProgram(SPRITE_VERT, SPRITE_FRAG);
            shMVP = GLES20.glGetUniformLocation(spriteProg, "uMVP");
            shTex = GLES20.glGetUniformLocation(spriteProg, "uTex");
            shAlpha = GLES20.glGetUniformLocation(spriteProg, "uAlpha");
            shFlipX = GLES20.glGetUniformLocation(spriteProg, "uFlipX");
            shPos = GLES20.glGetAttribLocation(spriteProg, "aPos");
            shUv = GLES20.glGetAttribLocation(spriteProg, "aUv");

            // Horizontal quad in 3D ground plane for Bird's-Eye Top-Down view (Front points toward -Z!)
            float hw = 1.06f;
            float hl = 2.02f;
            float y = 0.055f;
            float[] topVerts = new float[]{
                    -hw, y, -hl,  0f, 0f,
                     hw, y, -hl,  1f, 0f,
                    -hw, y,  hl,  0f, 1f,
                     hw, y,  hl,  1f, 1f
            };
            topSpriteVbo = ByteBuffer.allocateDirect(topVerts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            topSpriteVbo.put(topVerts).position(0);

            // Unit centered quad in XY plane for right-viewport photorealistic multi-angle car render
            float[] ndcVerts = new float[]{
                    -1f,  1f, 0f,  0f, 0f,
                     1f,  1f, 0f,  1f, 0f,
                    -1f, -1f, 0f,  0f, 1f,
                     1f, -1f, 0f,  1f, 1f
            };
            ndcSpriteVbo = ByteBuffer.allocateDirect(ndcVerts.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            ndcSpriteVbo.put(ndcVerts).position(0);

            // Unit quad in XY plane for 3D Front license plate (facing -Z, readable left-to-right from front!)
            float[] p3f = new float[]{
                     0.5f,  0.5f, 0f,  0f, 0f,
                    -0.5f,  0.5f, 0f,  1f, 0f,
                     0.5f, -0.5f, 0f,  0f, 1f,
                    -0.5f, -0.5f, 0f,  1f, 1f
            };
            plate3dFrontVbo = ByteBuffer.allocateDirect(p3f.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            plate3dFrontVbo.put(p3f).position(0);

            // Unit quad in XY plane for 3D Rear license plate (facing +Z, readable left-to-right from rear!)
            float[] p3r = new float[]{
                    -0.5f,  0.5f, 0f,  0f, 0f,
                     0.5f,  0.5f, 0f,  1f, 0f,
                    -0.5f, -0.5f, 0f,  0f, 1f,
                     0.5f, -0.5f, 0f,  1f, 1f
            };
            plate3dRearVbo = ByteBuffer.allocateDirect(p3r.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            plate3dRearVbo.put(p3r).position(0);

            GLES20.glGenTextures(9, fitTexIds, 0);
            int[] pt = new int[1];
            GLES20.glGenTextures(1, pt, 0);
            plateTexId = pt[0];

            // Schedule non-blocking progressive upload (TOP + REAR on first frame, 1 angle per frame after!)
            scheduleProgressiveRealisticUpload();
        }

        private void scheduleProgressiveRealisticUpload() {
            if (cachedProgressivePlateBmp != null && !cachedProgressivePlateBmp.isRecycled()) {
                cachedProgressivePlateBmp.recycle();
            }
            cachedProgressivePlateBmp = PlateGenerator.renderPlateBanner(curPlateText, curPlateCity, curPlateStyle, 360, 120);
            if (plateTexId != 0 && cachedProgressivePlateBmp != null) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, plateTexId);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, cachedProgressivePlateBmp, 0);
            }
            nextProgressiveSlot = 0;
            plateTexturesDirty = false;
        }

        private void stepProgressiveRealisticUpload() {
            // Upload order: TOP (0) + REAR (1) immediately so Reverse Gear view is crisp right away,
            // then 1 remaining angle per frame so the live camera feed renders at 60 FPS with ZERO freeze!
            int step = nextProgressiveSlot;
            if (step < 0) return;

            boolean isTucson = "tucson2018".equals(realisticSetId);
            float[] frontPoly = isTucson
                    ? new float[]{ 0.405f, 0.714f,  0.592f, 0.714f,  0.592f, 0.808f,  0.405f, 0.808f }
                    : new float[]{ 0.376f, 0.728f,  0.620f, 0.728f,  0.620f, 0.808f,  0.376f, 0.808f };
            float[] rearPoly = isTucson
                    ? new float[]{ 0.354f, 0.546f,  0.646f, 0.546f,  0.646f, 0.616f,  0.354f, 0.616f }
                    : new float[]{ 0.402f, 0.502f,  0.597f, 0.502f,  0.597f, 0.583f,  0.402f, 0.583f };
            float[] front3dPoly = isTucson
                    ? new float[]{ 0.044f, 0.700f,  0.146f, 0.736f,  0.143f, 0.798f,  0.045f, 0.758f }
                    : new float[]{ 0.084f, 0.715f,  0.184f, 0.753f,  0.184f, 0.826f,  0.084f, 0.788f };
            float[] front3dMirrorPoly = isTucson
                    ? new float[]{ 1f - 0.146f, 0.736f,  1f - 0.044f, 0.700f,  1f - 0.045f, 0.758f,  1f - 0.143f, 0.798f }
                    : new float[]{ 1f - 0.184f, 0.753f,  1f - 0.084f, 0.715f,  1f - 0.084f, 0.788f,  1f - 0.184f, 0.826f };
            float[] rear3dPoly = isTucson
                    ? new float[]{ 0.100f, 0.562f,  0.229f, 0.594f,  0.223f, 0.658f,  0.097f, 0.625f }
                    : new float[]{ 0.094f, 0.450f,  0.218f, 0.486f,  0.213f, 0.560f,  0.096f, 0.520f };
            float[] rear3dMirrorPoly = isTucson
                    ? new float[]{ 1f - 0.229f, 0.594f,  1f - 0.100f, 0.562f,  1f - 0.097f, 0.625f,  1f - 0.223f, 0.658f }
                    : new float[]{ 1f - 0.218f, 0.486f,  1f - 0.094f, 0.450f,  1f - 0.096f, 0.520f,  1f - 0.213f, 0.560f };

            if (step == 0) {
                uploadTexSlot(TEX_TOP, "top", isTucson ? R.drawable.tucson2018_top : R.drawable.fit2007_top, null, null, false);
                uploadTexSlot(TEX_REAR, "rear", isTucson ? R.drawable.tucson2018_rear : R.drawable.fit2007_rear, cachedProgressivePlateBmp, rearPoly, false);
                fitTexturesLoaded = true;
                nextProgressiveSlot = 1;
            } else if (step == 1) {
                uploadTexSlot(TEX_FRONT, "front", isTucson ? R.drawable.tucson2018_front : R.drawable.fit2007_front, cachedProgressivePlateBmp, frontPoly, false);
                nextProgressiveSlot = 2;
            } else if (step == 2) {
                uploadTexSlot(TEX_3D_FRONT, "3d_front", isTucson ? R.drawable.tucson2018_3d_front : R.drawable.fit2007_3d_front, cachedProgressivePlateBmp, front3dPoly, false);
                nextProgressiveSlot = 3;
            } else if (step == 3) {
                uploadTexSlot(TEX_3D_FRONT_MIRROR, "3d_front", isTucson ? R.drawable.tucson2018_3d_front : R.drawable.fit2007_3d_front, cachedProgressivePlateBmp, front3dMirrorPoly, true);
                nextProgressiveSlot = 4;
            } else if (step == 4) {
                uploadTexSlot(TEX_3D_REAR, "3d_rear", isTucson ? R.drawable.tucson2018_3d_rear : R.drawable.fit2007_3d_rear, cachedProgressivePlateBmp, rear3dPoly, false);
                nextProgressiveSlot = 5;
            } else if (step == 5) {
                uploadTexSlot(TEX_3D_REAR_MIRROR, "3d_rear", isTucson ? R.drawable.tucson2018_3d_rear : R.drawable.fit2007_3d_rear, cachedProgressivePlateBmp, rear3dMirrorPoly, true);
                nextProgressiveSlot = 6;
            } else if (step == 6) {
                uploadTexSlot(TEX_LEFT, "left", isTucson ? R.drawable.tucson2018_left : R.drawable.fit2007_left, null, null, false);
                nextProgressiveSlot = 7;
            } else {
                uploadTexSlot(TEX_RIGHT, "right", isTucson ? R.drawable.tucson2018_right : R.drawable.fit2007_right, null, null, false);
                nextProgressiveSlot = -1;
                if (cachedProgressivePlateBmp != null && !cachedProgressivePlateBmp.isRecycled()) {
                    cachedProgressivePlateBmp.recycle();
                    cachedProgressivePlateBmp = null;
                }
            }
        }

        private void uploadTexSlot(int slot, String customBaseName, int fallbackResId, Bitmap plateBmp, float[] normPoly8, boolean mirrorSrcFirst) {
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inScaled = false;
                Bitmap raw = null;
                if (realisticSetId != null && realisticSetId.startsWith("custom:") && customBaseName != null) {
                    String dir = realisticSetId.substring("custom:".length());
                    java.io.File fPng = new java.io.File(dir, customBaseName + ".png");
                    java.io.File fWebp = new java.io.File(dir, customBaseName + ".webp");
                    java.io.File target = fPng.exists() ? fPng : (fWebp.exists() ? fWebp : null);
                    if (target != null) {
                        raw = BitmapFactory.decodeFile(target.getAbsolutePath(), opts);
                    }
                }
                if (raw == null) {
                    raw = BitmapFactory.decodeResource(appCtx.getResources(), fallbackResId, opts);
                }
                if (raw == null) return;
                int w = raw.getWidth();
                int h = raw.getHeight();
                fitTexAspects[slot] = w / (float) Math.max(1, h);

                Bitmap work = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(work);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                if (mirrorSrcFirst) {
                    canvas.save();
                    canvas.scale(-1f, 1f, w * 0.5f, h * 0.5f);
                    canvas.drawBitmap(raw, 0f, 0f, p);
                    canvas.restore();
                } else {
                    canvas.drawBitmap(raw, 0f, 0f, p);
                }
                raw.recycle();

                // Apply synced Garage paint color BEFORE stamping the real license plate so plate stays 100% crisp!
                RealisticCarRecolorer.recolorSpriteInPlace(work, curPaintColorId);

                if (plateBmp != null && normPoly8 != null && normPoly8.length == 8) {
                    float[] srcPts = new float[]{
                            0f, 0f,
                            plateBmp.getWidth(), 0f,
                            plateBmp.getWidth(), plateBmp.getHeight(),
                            0f, plateBmp.getHeight()
                    };
                    float[] dstPts = new float[]{
                            normPoly8[0] * w, normPoly8[1] * h,
                            normPoly8[2] * w, normPoly8[3] * h,
                            normPoly8[4] * w, normPoly8[5] * h,
                            normPoly8[6] * w, normPoly8[7] * h
                    };
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    if (m.setPolyToPoly(srcPts, 0, dstPts, 0, 4)) {
                        canvas.drawBitmap(plateBmp, m, p);
                    }
                }

                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fitTexIds[slot]);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, work, 0);
                work.recycle();
            } catch (Throwable ignored) {}
        }

        private void drawRealisticCarTopDown() {
            // Soft dark contact shadow directly underneath the photorealistic top-down Honda Fit
            GLES20.glUseProgram(program);
            drawPart(unitBox, 0f, 0.012f, 0f, 1.88f, 0.01f, 3.82f, 0f, 0f, 0f,
                    0.02f, 0.03f, 0.05f, transparentChassis ? 0.22f : 0.72f, 0f, true);

            GLES20.glUseProgram(spriteProg);
            GLES20.glUniformMatrix4fv(shMVP, 1, false, vpM, 0);
            GLES20.glUniform1f(shAlpha, transparentChassis ? 0.42f : 1.0f);
            GLES20.glUniform1f(shFlipX, 0f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fitTexIds[TEX_TOP]);
            GLES20.glUniform1i(shTex, 0);

            if (shPos >= 0 && shUv >= 0) {
                topSpriteVbo.position(0);
                GLES20.glEnableVertexAttribArray(shPos);
                GLES20.glVertexAttribPointer(shPos, 3, GLES20.GL_FLOAT, false, 20, topSpriteVbo);
                topSpriteVbo.position(3);
                GLES20.glEnableVertexAttribArray(shUv);
                GLES20.glVertexAttribPointer(shUv, 2, GLES20.GL_FLOAT, false, 20, topSpriteVbo);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glDisableVertexAttribArray(shPos);
                GLES20.glDisableVertexAttribArray(shUv);
            }

            // Blinking amber turn-signal / hazard dots on the 4 corners when active
            boolean blinkOn = (((int) (pulseTime * 3.8f)) % 2) == 0;
            boolean leftBlink = blinkOn && (hazardLights || viewMode == VIEW_LEFT || curSteerDeg < -6f);
            boolean rightBlink = blinkOn && (hazardLights || viewMode == VIEW_RIGHT || curSteerDeg > 6f);
            if (leftBlink || rightBlink) {
                GLES20.glUseProgram(program);
                if (leftBlink) {
                    drawPart(unitBox, -0.78f, 0.08f, -1.78f, 0.16f, 0.02f, 0.16f, 0f, 0f, 0f, 1f, 0.62f, 0.05f, 1f, 0f, true);
                    drawPart(unitBox, -0.78f, 0.08f,  1.78f, 0.16f, 0.02f, 0.16f, 0f, 0f, 0f, 1f, 0.62f, 0.05f, 1f, 0f, true);
                }
                if (rightBlink) {
                    drawPart(unitBox, 0.78f, 0.08f, -1.78f, 0.16f, 0.02f, 0.16f, 0f, 0f, 0f, 1f, 0.62f, 0.05f, 1f, 0f, true);
                    drawPart(unitBox, 0.78f, 0.08f,  1.78f, 0.16f, 0.02f, 0.16f, 0f, 0f, 0f, 1f, 0.62f, 0.05f, 1f, 0f, true);
                }
            }
        }

        private void drawRealisticCarRightViewport(int vpW, int vpH) {
            // Map current 360° orbit yaw (0=Rear, 90=Right, 180=Front, 270=Left) to 8 crisp photorealistic angles!
            float yaw = ((curYaw % 360f) + 360f) % 360f;
            int texIdx;
            boolean flipX = false;

            if (viewMode == VIEW_DUAL_CURB) {
                texIdx = TEX_TOP;
            } else if (yaw >= 335f || yaw < 25f) {
                texIdx = TEX_REAR;
            } else if (yaw >= 25f && yaw < 70f) {
                texIdx = TEX_3D_REAR;
            } else if (yaw >= 70f && yaw < 120f) {
                texIdx = TEX_RIGHT;
            } else if (yaw >= 120f && yaw < 162f) {
                texIdx = TEX_3D_FRONT_MIRROR; // Pre-mirrored car with NON-mirrored readable license plate!
            } else if (yaw >= 162f && yaw < 198f) {
                texIdx = TEX_FRONT;
            } else if (yaw >= 198f && yaw < 245f) {
                texIdx = TEX_3D_FRONT;
            } else if (yaw >= 245f && yaw < 292f) {
                texIdx = TEX_LEFT;
            } else {
                texIdx = TEX_3D_REAR_MIRROR; // Pre-mirrored car with NON-mirrored readable license plate!
            }

            float vpAspect = vpW / (float) Math.max(1, vpH);
            float imgAspect = fitTexAspects[texIdx];
            float targetH = (texIdx == TEX_TOP) ? 0.72f : ((texIdx == TEX_FRONT || texIdx == TEX_REAR) ? 0.64f : 0.68f);
            float scaleY = targetH;
            float scaleX = targetH * (imgAspect / vpAspect);
            if (scaleX > 0.78f) {
                float k = 0.78f / scaleX;
                scaleX *= k;
                scaleY *= k;
            }

            float offsetY = (texIdx == TEX_TOP) ? 0.0f : -0.06f;

            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glUseProgram(spriteProg);
            Matrix.setIdentityM(spriteM, 0);
            Matrix.translateM(spriteM, 0, 0f, offsetY, 0f);
            Matrix.scaleM(spriteM, 0, scaleX, scaleY, 1f);
            GLES20.glUniformMatrix4fv(shMVP, 1, false, spriteM, 0);
            GLES20.glUniform1f(shAlpha, transparentChassis ? 0.42f : 1.0f);
            GLES20.glUniform1f(shFlipX, flipX ? 1f : 0f);

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fitTexIds[texIdx]);
            GLES20.glUniform1i(shTex, 0);

            if (shPos >= 0 && shUv >= 0) {
                ndcSpriteVbo.position(0);
                GLES20.glEnableVertexAttribArray(shPos);
                GLES20.glVertexAttribPointer(shPos, 3, GLES20.GL_FLOAT, false, 20, ndcSpriteVbo);
                ndcSpriteVbo.position(3);
                GLES20.glEnableVertexAttribArray(shUv);
                GLES20.glVertexAttribPointer(shUv, 2, GLES20.GL_FLOAT, false, 20, ndcSpriteVbo);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glDisableVertexAttribArray(shPos);
                GLES20.glDisableVertexAttribArray(shUv);
            }
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        }

        private void drawParkingGround(boolean topDown) {
            // Road/asphalt base slab
            drawPart(unitBox, 0f, -0.06f, 0f, 24f, 0.10f, 34f, 0f, 0f, 0f,
                    0.20f, 0.22f, 0.25f, 1f, 0.12f, false);

            // Slightly lighter concrete parking bay under the car
            drawPart(unitBox, 0f, -0.008f, 0f, 2.75f, 0.01f, 6.2f, 0f, 0f, 0f,
                    0.27f, 0.29f, 0.32f, 1f, 0.08f, false);

            // Crisp white parking stall lines (left & right of car)
            drawPart(unitBox, -1.42f, 0.002f, 0f, 0.10f, 0.008f, 6.8f, 0f, 0f, 0f,
                    0.92f, 0.94f, 0.96f, 0.92f, 0f, true);
            drawPart(unitBox, 1.42f, 0.002f, 0f, 0.10f, 0.008f, 6.8f, 0f, 0f, 0f,
                    0.92f, 0.94f, 0.96f, 0.92f, 0f, true);

            // Yellow cross-hatched safety/no-parking zone on the right side (inspired by OEM 360 reference!)
            drawPart(unitBox, 1.52f, 0.003f, 0f, 0.08f, 0.008f, 7.6f, 0f, 0f, 0f,
                    0.94f, 0.78f, 0.20f, 0.88f, 0f, true);
            drawPart(unitBox, 2.75f, 0.003f, 0f, 0.08f, 0.008f, 7.6f, 0f, 0f, 0f,
                    0.94f, 0.78f, 0.20f, 0.88f, 0f, true);
            for (int i = -4; i <= 4; i++) {
                float zc = i * 0.90f;
                drawPart(unitBox, 2.13f, 0.003f, zc, 1.65f, 0.008f, 0.075f, 0f, 38f, 0f,
                        0.94f, 0.78f, 0.20f, 0.78f, 0f, true);
                drawPart(unitBox, 2.13f, 0.003f, zc, 1.65f, 0.008f, 0.075f, 0f, -38f, 0f,
                        0.94f, 0.78f, 0.20f, 0.78f, 0f, true);
            }

            // Left lane dashed road line
            for (int i = -4; i <= 4; i++) {
                drawPart(unitBox, -2.55f, 0.003f, i * 1.35f, 0.09f, 0.008f, 0.65f, 0f, 0f, 0f,
                        0.85f, 0.88f, 0.92f, 0.75f, 0f, true);
            }

            if (!topDown) {
                // Distant subtle curb & studio horizon band for depth
                drawPart(unitBox, -4.5f, 0.12f, 0f, 0.25f, 0.24f, 28f, 0f, 0f, 0f,
                        0.32f, 0.34f, 0.38f, 1f, 0.05f, false);
                drawPart(unitBox, 4.8f, 0.12f, 0f, 0.25f, 0.24f, 28f, 0f, 0f, 0f,
                        0.32f, 0.34f, 0.38f, 1f, 0.05f, false);
            }
        }

        private void drawRadarAndViewCone() {
            // Subtle glowing cyan highlight on the side of the car currently selected for the right camera
            float glow = 0.22f + 0.08f * (float) Math.sin(pulseTime * 2.0);
            if (viewMode == VIEW_FRONT || viewMode == VIEW_3D_FRONT || viewMode == VIEW_DUAL_CURB) {
                drawPart(unitBox, 0f, 0.006f, -2.65f, 1.9f, 0.006f, 1.3f, 0f, 0f, 0f,
                        0.0f, 0.83f, 1.0f, glow, 0f, true);
            } else if (viewMode == VIEW_REAR || viewMode == VIEW_3D_REAR) {
                drawPart(unitBox, 0f, 0.006f, 2.65f, 1.9f, 0.006f, 1.3f, 0f, 0f, 0f,
                        1.0f, 0.35f, 0.30f, glow, 0f, true);
            } else if (viewMode == VIEW_LEFT) {
                drawPart(unitBox, -1.65f, 0.006f, 0f, 1.15f, 0.006f, 3.6f, 0f, 0f, 0f,
                        0.0f, 0.83f, 1.0f, glow, 0f, true);
            } else if (viewMode == VIEW_RIGHT) {
                drawPart(unitBox, 1.65f, 0.006f, 0f, 1.15f, 0.006f, 3.6f, 0f, 0f, 0f,
                        0.0f, 0.83f, 1.0f, glow, 0f, true);
            }

            // Ultrasonic bumper proximity arcs (front & rear)
            drawPart(unitBox, 0f, 0.009f, -2.25f, 1.25f, 0.006f, 0.06f, 0f, 0f, 0f,
                    0.18f, 0.90f, 0.62f, 0.75f, 0f, true);
            drawPart(unitBox, 0f, 0.009f, 2.25f, 1.25f, 0.006f, 0.06f, 0f, 0f, 0f,
                    1.0f, 0.62f, 0.18f, 0.75f, 0f, true);
        }

        private void drawSteeringGuidelines(boolean topDown) {
            // Draw dynamic curved trajectory rails (front when viewing front/3D-front, rear when viewing rear)
            boolean showFront = (viewMode == VIEW_FRONT || viewMode == VIEW_3D_FRONT || viewMode == VIEW_DUAL_CURB || topDown);
            boolean showRear = (viewMode == VIEW_REAR || viewMode == VIEW_3D_REAR || topDown);
            float bend = (curSteerDeg / 32f) * 0.85f;

            if (showFront) {
                drawTrajectoryRail(-0.82f, -2.05f, -1f, bend);
                drawTrajectoryRail(0.82f, -2.05f, -1f, bend);
            }
            if (showRear) {
                drawTrajectoryRail(-0.82f, 2.05f, 1f, bend);
                drawTrajectoryRail(0.82f, 2.05f, 1f, bend);
            }
        }

        private void drawTrajectoryRail(float startX, float startZ, float dirZ, float bend) {
            int segs = 6;
            for (int i = 0; i < segs; i++) {
                float t = (i + 0.5f) / segs;
                float x = startX + bend * t * t;
                float z = startZ + dirZ * (t * 2.1f);
                float yaw = (float) Math.toDegrees(Math.atan2(2f * bend * t, dirZ * 2.1f));
                float r = (i < 2) ? 0.96f : (i < 4 ? 0.98f : 0.18f);
                float g = (i < 2) ? 0.25f : (i < 4 ? 0.76f : 0.88f);
                float b = (i < 2) ? 0.25f : (i < 4 ? 0.12f : 0.56f);
                drawPart(unitBox, x, 0.011f, z, 0.065f, 0.008f, 0.30f, 0f, yaw, 0f, r, g, b, 0.88f, 0f, true);
            }
        }

        private void drawCar3D() {
            // Body proportions customized per Garage bodyType!
            float carLen = 3.70f;
            float carW = 1.64f;
            float rideH = 0.26f;
            float bodyH = 0.52f;
            float cabH = 0.54f;
            float cabLen = 1.85f;
            float cabZ = 0.22f; // +Z is rear, -Z is front
            float wheelR = 0.31f;

            if (bodyType == CarProfileSync.BODY_SUV) {
                carLen = 3.88f; carW = 1.72f; rideH = 0.34f; bodyH = 0.58f; cabH = 0.58f; cabLen = 2.05f; cabZ = 0.28f; wheelR = 0.35f;
            } else if (bodyType == CarProfileSync.BODY_SUV_COUPE) {
                carLen = 3.94f; carW = 1.74f; rideH = 0.33f; bodyH = 0.56f; cabH = 0.50f; cabLen = 1.82f; cabZ = 0.16f; wheelR = 0.35f;
            } else if (bodyType == CarProfileSync.BODY_SEDAN) {
                carLen = 4.02f; carW = 1.66f; rideH = 0.24f; bodyH = 0.48f; cabH = 0.49f; cabLen = 1.72f; cabZ = 0.05f; wheelR = 0.31f;
            } else if (bodyType == CarProfileSync.BODY_PICKUP) {
                carLen = 4.22f; carW = 1.74f; rideH = 0.36f; bodyH = 0.58f; cabH = 0.58f; cabLen = 1.42f; cabZ = -0.25f; wheelR = 0.36f;
            } else if (bodyType == CarProfileSync.BODY_COUPE) {
                carLen = 3.92f; carW = 1.76f; rideH = 0.19f; bodyH = 0.44f; cabH = 0.42f; cabLen = 1.52f; cabZ = 0.15f; wheelR = 0.32f;
            }

            float bodyAlpha = transparentChassis ? 0.36f : 1.0f;
            float bodyCenterY = rideH + bodyH * 0.5f;
            float bodyTopY = rideH + bodyH;
            float halfL = carLen * 0.5f;
            float halfW = carW * 0.5f;

            // 1. Soft dark ground contact shadow under car
            drawPart(unitBox, 0f, 0.008f, 0f, carW + 0.18f, 0.01f, carLen + 0.18f, 0f, 0f, 0f,
                    0.02f, 0.03f, 0.05f, transparentChassis ? 0.22f : 0.72f, 0f, true);

            // 2. Wheels (4x 3D cylindrical tires + silver metallic alloy rims, front steered!)
            float wheelX = halfW - 0.06f;
            float frontAxleZ = -halfL * 0.62f;
            float rearAxleZ = halfL * 0.62f;
            drawWheel(-wheelX, wheelR, frontAxleZ, wheelR, curSteerDeg);
            drawWheel(wheelX, wheelR, frontAxleZ, wheelR, curSteerDeg);
            drawWheel(-wheelX, wheelR, rearAxleZ, wheelR, 0f);
            drawWheel(wheelX, wheelR, rearAxleZ, wheelR, 0f);

            // 3. Dark matte lower chassis / bumper cladding & wheel skirts
            drawPart(unitBox, 0f, rideH + 0.07f, 0f, carW * 0.96f, 0.15f, carLen * 0.98f, 0f, 0f, 0f,
                    0.10f, 0.11f, 0.13f, bodyAlpha, 0.20f, false);

            // 4. Main sculpted rounded metallic painted lower body
            if (bodyType == CarProfileSync.BODY_PICKUP) {
                // Front + cab lower body (sculpted)
                drawPart(roundedBody, 0f, bodyCenterY + 0.04f, -0.45f, carW, bodyH - 0.04f, carLen * 0.72f, 0f, 0f, 0f,
                        paintR, paintG, paintB, bodyAlpha, 0.95f, false);
                // Pickup bed left/right walls + tailgate + recessed dark bed liner
                float bedZ = 1.25f;
                float bedLen = 1.62f;
                drawPart(unitBox, -halfW + 0.09f, bodyCenterY + 0.05f, bedZ, 0.18f, bodyH - 0.04f, bedLen, 0f, 0f, 0f,
                        paintR, paintG, paintB, bodyAlpha, 0.85f, false);
                drawPart(unitBox, halfW - 0.09f, bodyCenterY + 0.05f, bedZ, 0.18f, bodyH - 0.04f, bedLen, 0f, 0f, 0f,
                        paintR, paintG, paintB, bodyAlpha, 0.85f, false);
                drawPart(unitBox, 0f, bodyCenterY + 0.05f, halfL - 0.08f, carW * 0.96f, bodyH - 0.04f, 0.16f, 0f, 0f, 0f,
                        paintR, paintG, paintB, bodyAlpha, 0.85f, false);
                // Dark cargo bed floor
                drawPart(unitBox, 0f, rideH + 0.16f, bedZ, carW - 0.34f, 0.08f, bedLen - 0.15f, 0f, 0f, 0f,
                        0.12f, 0.13f, 0.15f, bodyAlpha, 0.15f, false);
                // Sport roll bar (santantonio)
                drawPart(unitBox, 0f, bodyTopY + 0.24f, 0.56f, carW * 0.84f, 0.07f, 0.08f, 0f, 0f, 0f,
                        0.16f, 0.18f, 0.22f, bodyAlpha, 0.6f, false);
                drawPart(unitBox, -halfW + 0.16f, bodyTopY + 0.12f, 0.56f, 0.07f, 0.26f, 0.08f, 0f, 0f, 0f,
                        0.16f, 0.18f, 0.22f, bodyAlpha, 0.6f, false);
                drawPart(unitBox, halfW - 0.16f, bodyTopY + 0.12f, 0.56f, 0.07f, 0.26f, 0.08f, 0f, 0f, 0f,
                        0.16f, 0.18f, 0.22f, bodyAlpha, 0.6f, false);
            } else {
                drawPart(roundedBody, 0f, bodyCenterY + 0.04f, 0f, carW, bodyH - 0.02f, carLen, 0f, 0f, 0f,
                        paintR, paintG, paintB, bodyAlpha, 0.98f, false);
            }

            // 5. Sculpted gently sloped hood / front nose
            drawPart(roundedBody, 0f, bodyTopY - 0.02f, -halfL + 0.62f, carW * 0.86f, 0.10f, 1.02f, 5f, 0f, 0f,
                    paintR, paintG, paintB, bodyAlpha, 1.0f, false);

            // 6. Greenhouse cabin (rounded aerodynamic dome with glossy dark tinted glass + painted roof)
            float cabY = bodyTopY + cabH * 0.48f - 0.02f;
            // Tinted glass core
            drawPart(cabinTrap, 0f, cabY, cabZ, carW * 0.90f, cabH, cabLen, 0f, 0f, 0f,
                    0.06f, 0.08f, 0.12f, transparentChassis ? 0.30f : 0.96f, 1.25f, false);
            // Painted rounded roof cap
            drawPart(roundedBody, 0f, bodyTopY + cabH - 0.04f, cabZ, carW * 0.72f, 0.07f, cabLen * 0.65f, 0f, 0f, 0f,
                    paintR, paintG, paintB, bodyAlpha, 0.96f, false);
            // Glossy black panoramic sunroof inset (super sleek in top-down view!)
            drawPart(roundedBody, 0f, bodyTopY + cabH + 0.002f, cabZ + 0.02f, carW * 0.50f, 0.025f, cabLen * 0.44f, 0f, 0f, 0f,
                    0.04f, 0.05f, 0.08f, bodyAlpha, 1.25f, false);

            // SUV roof rails / SUV Coupé fastback spoiler / Coupé rear wing
            if (bodyType == CarProfileSync.BODY_SUV) {
                drawPart(unitBox, -carW * 0.33f, bodyTopY + cabH + 0.03f, cabZ, 0.05f, 0.05f, cabLen * 0.62f, 0f, 0f, 0f,
                        0.72f, 0.76f, 0.80f, bodyAlpha, 0.9f, false);
                drawPart(unitBox, carW * 0.33f, bodyTopY + cabH + 0.03f, cabZ, 0.05f, 0.05f, cabLen * 0.62f, 0f, 0f, 0f,
                        0.72f, 0.76f, 0.80f, bodyAlpha, 0.9f, false);
            } else if (bodyType == CarProfileSync.BODY_SUV_COUPE) {
                // Sleek sloped fastback rear hatch & integrated lip spoiler
                drawPart(roundedBody, 0f, bodyTopY + 0.24f, cabZ + cabLen * 0.42f, carW * 0.82f, 0.14f, 0.78f, -24f, 0f, 0f,
                        0.06f, 0.08f, 0.12f, bodyAlpha, 1.2f, false);
                drawPart(unitBox, 0f, bodyTopY + 0.10f, halfL - 0.14f, carW * 0.86f, 0.04f, 0.16f, -6f, 0f, 0f,
                        0.12f, 0.13f, 0.16f, bodyAlpha, 0.85f, false);
            } else if (bodyType == CarProfileSync.BODY_COUPE) {
                drawPart(unitBox, 0f, bodyTopY + 0.16f, halfL - 0.18f, carW * 0.92f, 0.04f, 0.22f, -8f, 0f, 0f,
                        0.10f, 0.11f, 0.13f, bodyAlpha, 0.8f, false);
            }

            // 7. Articulated Openable Front Doors (Left Driver Door + Right Passenger Door!)
            float openDeg = curDoorOpen * 54f;
            if (openDeg > 0.5f) {
                drawArticulatedDoor(-halfW, bodyCenterY + 0.06f, cabZ - 0.55f, 0.92f, bodyH * 0.86f, -openDeg, bodyAlpha);
                drawArticulatedDoor(halfW, bodyCenterY + 0.06f, cabZ - 0.55f, 0.92f, bodyH * 0.86f, openDeg, bodyAlpha);
            }

            // 8. Side mirrors
            drawPart(unitBox, -(halfW + 0.10f), bodyTopY + 0.08f, cabZ - cabLen * 0.36f, 0.18f, 0.11f, 0.12f, 0f, 12f, 0f,
                    paintR, paintG, paintB, bodyAlpha, 0.9f, false);
            drawPart(unitBox, (halfW + 0.10f), bodyTopY + 0.08f, cabZ - cabLen * 0.36f, 0.18f, 0.11f, 0.12f, 0f, -12f, 0f,
                    paintR, paintG, paintB, bodyAlpha, 0.9f, false);

            // 9. Front Grille (dark mesh + metallic surround), White LED Headlights & Front Plate
            float frontZ = -halfL - 0.01f;
            drawPart(unitBox, 0f, bodyCenterY + 0.04f, frontZ, carW * 0.52f, bodyH * 0.44f, 0.05f, 0f, 0f, 0f,
                    0.12f, 0.13f, 0.16f, bodyAlpha, 0.5f, false);
            // Chrome grille slats
            drawPart(unitBox, 0f, bodyCenterY + 0.09f, frontZ - 0.015f, carW * 0.48f, 0.03f, 0.03f, 0f, 0f, 0f,
                    0.82f, 0.86f, 0.90f, bodyAlpha, 1.1f, false);
            drawPart(unitBox, 0f, bodyCenterY - 0.01f, frontZ - 0.015f, carW * 0.48f, 0.03f, 0.03f, 0f, 0f, 0f,
                    0.82f, 0.86f, 0.90f, bodyAlpha, 1.1f, false);
            // Glowing White LED Headlights
            drawPart(unitBox, -halfW * 0.68f, bodyCenterY + 0.11f, frontZ - 0.01f, carW * 0.25f, 0.12f, 0.06f, 0f, 0f, 0f,
                    0.96f, 0.98f, 1.0f, 1f, 0f, true);
            drawPart(unitBox, halfW * 0.68f, bodyCenterY + 0.11f, frontZ - 0.01f, carW * 0.25f, 0.12f, 0.06f, 0f, 0f, 0f,
                    0.96f, 0.98f, 1.0f, 1f, 0f, true);
            // Front REAL textured license plate (actual user plate from Trip Computer / Plate 3D!)
            draw3dTexturedPlate(0f, rideH + 0.17f, frontZ - 0.028f, 0.50f, 0.165f, true, bodyAlpha);

            // Rear REAL textured license plate (readable left-to-right from behind!)
            draw3dTexturedPlate(0f, rideH + 0.25f, halfL + 0.028f, 0.50f, 0.165f, false, bodyAlpha);
            GLES20.glUseProgram(program);

            // 10. Rear Glowing Red LED Taillights + Reverse White Lights + High-Mount Brake Light + Turn Signals
            float rearZ = halfL + 0.01f;
            boolean blinkOn = (((int) (pulseTime * 3.8f)) % 2) == 0;
            boolean leftBlink = blinkOn && (hazardLights || viewMode == VIEW_LEFT || curSteerDeg < -6f);
            boolean rightBlink = blinkOn && (hazardLights || viewMode == VIEW_RIGHT || curSteerDeg > 6f);
            boolean reverseOn = (viewMode == VIEW_REAR || viewMode == VIEW_3D_REAR);

            drawPart(unitBox, -halfW * 0.66f, bodyCenterY + 0.12f, rearZ + 0.01f, carW * 0.28f, 0.13f, 0.06f, 0f, 0f, 0f,
                    0.96f, 0.10f, 0.12f, 1f, 0f, true);
            drawPart(unitBox, halfW * 0.66f, bodyCenterY + 0.12f, rearZ + 0.01f, carW * 0.28f, 0.13f, 0.06f, 0f, 0f, 0f,
                    0.96f, 0.10f, 0.12f, 1f, 0f, true);
            // High-mount 3rd brake light on rear spoiler/window
            drawPart(unitBox, 0f, bodyTopY + cabH - 0.08f, cabZ + cabLen * 0.34f, carW * 0.26f, 0.035f, 0.04f, 0f, 0f, 0f,
                    1.0f, 0.12f, 0.14f, 0.95f, 0f, true);
            // Reverse white lights when viewing rear camera!
            if (reverseOn) {
                drawPart(unitBox, -halfW * 0.44f, bodyCenterY + 0.05f, rearZ + 0.015f, 0.16f, 0.06f, 0.04f, 0f, 0f, 0f,
                        1.0f, 0.99f, 0.96f, 1f, 0f, true);
                drawPart(unitBox, halfW * 0.44f, bodyCenterY + 0.05f, rearZ + 0.015f, 0.16f, 0.06f, 0.04f, 0f, 0f, 0f,
                        1.0f, 0.99f, 0.96f, 1f, 0f, true);
            }
            // Blinking amber turn signals (front corners, rear corners & side mirror repeaters!)
            if (leftBlink) {
                drawPart(unitBox, -halfW * 0.84f, bodyCenterY + 0.11f, frontZ - 0.02f, 0.16f, 0.10f, 0.06f, 0f, 0f, 0f,
                        1.0f, 0.62f, 0.02f, 1f, 0f, true);
                drawPart(unitBox, -halfW * 0.84f, bodyCenterY + 0.12f, rearZ + 0.02f, 0.16f, 0.10f, 0.06f, 0f, 0f, 0f,
                        1.0f, 0.62f, 0.02f, 1f, 0f, true);
                drawPart(unitBox, -(halfW + 0.12f), bodyTopY + 0.08f, cabZ - cabLen * 0.36f - 0.04f, 0.14f, 0.045f, 0.06f, 0f, 12f, 0f,
                        1.0f, 0.68f, 0.04f, 1f, 0f, true);
            }
            if (rightBlink) {
                drawPart(unitBox, halfW * 0.84f, bodyCenterY + 0.11f, frontZ - 0.02f, 0.16f, 0.10f, 0.06f, 0f, 0f, 0f,
                        1.0f, 0.62f, 0.02f, 1f, 0f, true);
                drawPart(unitBox, halfW * 0.84f, bodyCenterY + 0.12f, rearZ + 0.02f, 0.16f, 0.10f, 0.06f, 0f, 0f, 0f,
                        1.0f, 0.62f, 0.02f, 1f, 0f, true);
                drawPart(unitBox, (halfW + 0.12f), bodyTopY + 0.08f, cabZ - cabLen * 0.36f - 0.04f, 0.14f, 0.045f, 0.06f, 0f, -12f, 0f,
                        1.0f, 0.68f, 0.04f, 1f, 0f, true);
            }
            // Connected LED center strip on modern SUVs, SUV Coupés & Coupés
            if (bodyType == CarProfileSync.BODY_SUV || bodyType == CarProfileSync.BODY_SUV_COUPE || bodyType == CarProfileSync.BODY_COUPE) {
                drawPart(unitBox, 0f, bodyCenterY + 0.12f, rearZ + 0.008f, carW * 0.50f, 0.045f, 0.04f, 0f, 0f, 0f,
                        0.88f, 0.08f, 0.10f, 0.92f, 0f, true);
            }
        }

        private void drawArticulatedDoor(float hingeX, float y, float hingeZ, float len, float h, float rotYDeg, float alpha) {
            Matrix.setIdentityM(modelM, 0);
            Matrix.translateM(modelM, 0, hingeX, y, hingeZ);
            Matrix.rotateM(modelM, 0, rotYDeg, 0f, 1f, 0f);
            Matrix.translateM(modelM, 0, 0f, 0f, len * 0.5f);
            Matrix.scaleM(modelM, 0, 0.07f, h, len);
            drawMeshWithCurrentModel(unitBox, paintR, paintG, paintB, alpha, 0.90f, false);

            // Upper glass window frame on open door
            Matrix.setIdentityM(modelM, 0);
            Matrix.translateM(modelM, 0, hingeX, y + h * 0.72f, hingeZ);
            Matrix.rotateM(modelM, 0, rotYDeg, 0f, 1f, 0f);
            Matrix.translateM(modelM, 0, 0f, 0f, len * 0.5f);
            Matrix.scaleM(modelM, 0, 0.04f, h * 0.58f, len * 0.82f);
            drawMeshWithCurrentModel(unitBox, 0.07f, 0.09f, 0.13f, alpha * 0.85f, 1.1f, false);
        }

        private void draw3dTexturedPlate(float cx, float cy, float cz, float pw, float ph, boolean isFront, float alpha) {
            if (plateTexId == 0 || spriteProg == 0) return;
            FloatBuffer vbo = isFront ? plate3dFrontVbo : plate3dRearVbo;
            if (vbo == null) return;
            Matrix.setIdentityM(modelM, 0);
            Matrix.translateM(modelM, 0, cx, cy, cz);
            Matrix.scaleM(modelM, 0, pw, ph, 1f);
            Matrix.multiplyMM(mvpM, 0, vpM, 0, modelM, 0);

            GLES20.glUseProgram(spriteProg);
            GLES20.glUniformMatrix4fv(shMVP, 1, false, mvpM, 0);
            GLES20.glUniform1f(shAlpha, alpha);
            GLES20.glUniform1f(shFlipX, 0f);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, plateTexId);
            GLES20.glUniform1i(shTex, 0);

            if (shPos >= 0 && shUv >= 0) {
                vbo.position(0);
                GLES20.glEnableVertexAttribArray(shPos);
                GLES20.glVertexAttribPointer(shPos, 3, GLES20.GL_FLOAT, false, 20, vbo);
                vbo.position(3);
                GLES20.glEnableVertexAttribArray(shUv);
                GLES20.glVertexAttribPointer(shUv, 2, GLES20.GL_FLOAT, false, 20, vbo);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                GLES20.glDisableVertexAttribArray(shPos);
                GLES20.glDisableVertexAttribArray(shUv);
            }
        }

        private void drawWheel(float x, float y, float z, float radius, float steerDeg) {
            // Rubber tire
            drawPart(wheelCyl, x, y, z, 0.22f, radius, radius, 0f, steerDeg, 0f,
                    0.09f, 0.09f, 0.10f, 1f, 0.15f, false);
            // Metallic silver alloy rim
            drawPart(wheelCyl, x, y, z, 0.24f, radius * 0.62f, radius * 0.62f, 0f, steerDeg, 0f,
                    0.78f, 0.82f, 0.86f, 1f, 1.1f, false);
            // Sport cross spokes rotating smoothly
            drawPart(unitBox, x, y, z, 0.255f, radius * 1.15f, radius * 0.16f, wheelSpinDeg, steerDeg, 0f,
                    0.22f, 0.25f, 0.30f, 1f, 0.9f, false);
            drawPart(unitBox, x, y, z, 0.255f, radius * 0.16f, radius * 1.15f, wheelSpinDeg, steerDeg, 0f,
                    0.22f, 0.25f, 0.30f, 1f, 0.9f, false);
        }

        private void drawPart(Mesh mesh, float tx, float ty, float tz,
                              float sx, float sy, float sz,
                              float rx, float ry, float rz,
                              float r, float g, float b, float a,
                              float shiny, boolean unlit) {
            Matrix.setIdentityM(modelM, 0);
            Matrix.translateM(modelM, 0, tx, ty, tz);
            if (ry != 0f) Matrix.rotateM(modelM, 0, ry, 0f, 1f, 0f);
            if (rx != 0f) Matrix.rotateM(modelM, 0, rx, 1f, 0f, 0f);
            if (rz != 0f) Matrix.rotateM(modelM, 0, rz, 0f, 0f, 1f);
            Matrix.scaleM(modelM, 0, sx, sy, sz);
            drawMeshWithCurrentModel(mesh, r, g, b, a, shiny, unlit);
        }

        private void drawMeshWithCurrentModel(Mesh mesh, float r, float g, float b, float a, float shiny, boolean unlit) {
            Matrix.multiplyMM(mvpM, 0, vpM, 0, modelM, 0);
            GLES20.glUniformMatrix4fv(hMVP, 1, false, mvpM, 0);
            GLES20.glUniformMatrix4fv(hModel, 1, false, modelM, 0);
            GLES20.glUniform4f(hColor, r, g, b, a);
            GLES20.glUniform1f(hShiny, shiny);
            GLES20.glUniform1f(hUnlit, unlit ? 1f : 0f);

            mesh.vbo.position(0);
            GLES20.glEnableVertexAttribArray(hPos);
            GLES20.glVertexAttribPointer(hPos, 3, GLES20.GL_FLOAT, false, 24, mesh.vbo);

            mesh.vbo.position(3);
            GLES20.glEnableVertexAttribArray(hNorm);
            GLES20.glVertexAttribPointer(hNorm, 3, GLES20.GL_FLOAT, false, 24, mesh.vbo);

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, mesh.vertCount);
            GLES20.glDisableVertexAttribArray(hPos);
            GLES20.glDisableVertexAttribArray(hNorm);
        }

        private static float lerpAngle(float cur, float tgt, float k) {
            float diff = ((tgt - cur + 540f) % 360f) - 180f;
            return cur + diff * k;
        }

        private static int buildProgram(String vs, String fs) {
            int v = compileShader(GLES20.GL_VERTEX_SHADER, vs);
            int f = compileShader(GLES20.GL_FRAGMENT_SHADER, fs);
            int p = GLES20.glCreateProgram();
            GLES20.glAttachShader(p, v);
            GLES20.glAttachShader(p, f);
            GLES20.glLinkProgram(p);
            return p;
        }

        private static int compileShader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        // ---- PROCEDURAL 3D MESH BUILDERS ----
        private static class Mesh {
            final FloatBuffer vbo;
            final int vertCount;
            Mesh(float[] data) {
                vertCount = data.length / 6;
                ByteBuffer bb = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder());
                vbo = bb.asFloatBuffer();
                vbo.put(data).position(0);
            }
        }

        private static Mesh createBoxMesh() {
            return createTrapezoidMesh(1f, 1f);
        }

        /** Smoothly chamfered/rounded automotive body shell with tapered nose & rounded fenders. */
        private static Mesh createRoundedCarBodyMesh() {
            // 16-point rounded rectangle contour in XZ, lofted across 4 vertical levels (sill, belt, shoulder, top)
            float[][] ring = makeRoundedRectRing(0.50f, 0.50f, 0.11f, 3);
            float[] ys = new float[]{-0.50f, -0.15f, 0.32f, 0.50f};
            float[] sx = new float[]{ 0.92f,  1.00f, 0.96f, 0.84f};
            float[] sz = new float[]{ 0.94f,  1.00f, 0.97f, 0.88f};
            return loftRings(ring, ys, sx, sz);
        }

        /** Smoothly rounded automotive greenhouse dome with sloped windshield & curved pillars. */
        private static Mesh createRoundedCabinMesh() {
            float[][] ring = makeRoundedRectRing(0.50f, 0.50f, 0.12f, 3);
            float[] ys = new float[]{-0.50f, 0.15f, 0.45f, 0.50f};
            float[] sx = new float[]{ 1.00f, 0.86f, 0.76f, 0.72f};
            float[] sz = new float[]{ 1.00f, 0.78f, 0.64f, 0.60f};
            return loftRings(ring, ys, sx, sz);
        }

        private static float[][] makeRoundedRectRing(float hx, float hz, float rad, int cornerSteps) {
            List<float[]> pts = new ArrayList<float[]>();
            float[][] centers = new float[][]{
                    { hx - rad,  hz - rad,   0f,  90f},
                    {-hx + rad,  hz - rad,  90f, 180f},
                    {-hx + rad, -hz + rad, 180f, 270f},
                    { hx - rad, -hz + rad, 270f, 360f}
            };
            for (float[] c : centers) {
                for (int s = 0; s <= cornerSteps; s++) {
                    double ang = Math.toRadians(c[2] + (c[3] - c[2]) * s / cornerSteps);
                    float x = c[0] + (float) Math.cos(ang) * rad;
                    float z = c[1] + (float) Math.sin(ang) * rad;
                    pts.add(new float[]{x, z});
                }
            }
            return pts.toArray(new float[0][]);
        }

        private static Mesh loftRings(float[][] ring, float[] ys, float[] sx, float[] sz) {
            List<Float> out = new ArrayList<Float>();
            int n = ring.length;
            // Side strips
            for (int lv = 0; lv < ys.length - 1; lv++) {
                for (int i = 0; i < n; i++) {
                    int j = (i + 1) % n;
                    float[] a = {ring[i][0] * sx[lv], ys[lv], ring[i][1] * sz[lv]};
                    float[] b = {ring[j][0] * sx[lv], ys[lv], ring[j][1] * sz[lv]};
                    float[] c = {ring[j][0] * sx[lv + 1], ys[lv + 1], ring[j][1] * sz[lv + 1]};
                    float[] d = {ring[i][0] * sx[lv + 1], ys[lv + 1], ring[i][1] * sz[lv + 1]};
                    addQuad(out, a, b, c, d);
                }
            }
            // Top cap
            int top = ys.length - 1;
            float[] topCenter = {0f, ys[top], 0f};
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float[] p0 = {ring[i][0] * sx[top], ys[top], ring[i][1] * sz[top]};
                float[] p1 = {ring[j][0] * sx[top], ys[top], ring[j][1] * sz[top]};
                addTri(out, topCenter, p1, p0);
            }
            // Bottom cap
            float[] botCenter = {0f, ys[0], 0f};
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float[] p0 = {ring[i][0] * sx[0], ys[0], ring[i][1] * sz[0]};
                float[] p1 = {ring[j][0] * sx[0], ys[0], ring[j][1] * sz[0]};
                addTri(out, botCenter, p0, p1);
            }
            return toMesh(out);
        }

        /** Unit [-0.5..0.5] cube whose top face is tapered by topScaleX / topScaleZ for sleek automotive cabin slopes. */
        private static Mesh createTrapezoidMesh(float topScaleX, float topScaleZ) {
            float bx = 0.5f, bz = 0.5f;
            float tx = 0.5f * topScaleX, tz = 0.5f * topScaleZ;
            float y0 = -0.5f, y1 = 0.5f;

            float[][] v = new float[][]{
                    {-bx, y0,  bz}, { bx, y0,  bz}, { bx, y0, -bz}, {-bx, y0, -bz}, // bottom 0..3
                    {-tx, y1,  tz}, { tx, y1,  tz}, { tx, y1, -tz}, {-tx, y1, -tz}  // top 4..7
            };
            int[][] quads = new int[][]{
                    {4, 5, 6, 7}, // Top
                    {3, 2, 1, 0}, // Bottom
                    {0, 1, 5, 4}, // +Z (Rear)
                    {2, 3, 7, 6}, // -Z (Front)
                    {1, 2, 6, 5}, // +X (Right)
                    {3, 0, 4, 7}  // -X (Left)
            };
            List<Float> out = new ArrayList<Float>();
            for (int[] q : quads) {
                addQuad(out, v[q[0]], v[q[1]], v[q[2]], v[q[3]]);
            }
            return toMesh(out);
        }

        /** Cylinder along X-axis (width [-0.5..0.5], radius 1 in YZ) for realistic 3D car wheels. */
        private static Mesh createWheelCylinderMesh(int segs) {
            List<Float> out = new ArrayList<Float>();
            float xL = -0.5f, xR = 0.5f;
            for (int i = 0; i < segs; i++) {
                double a0 = 2.0 * Math.PI * i / segs;
                double a1 = 2.0 * Math.PI * (i + 1) / segs;
                float y0 = (float) Math.cos(a0), z0 = (float) Math.sin(a0);
                float y1 = (float) Math.cos(a1), z1 = (float) Math.sin(a1);

                // Tread quad
                addQuad(out,
                        new float[]{xL, y0, z0}, new float[]{xR, y0, z0},
                        new float[]{xR, y1, z1}, new float[]{xL, y1, z1});
                // Left disc tri
                addTri(out, new float[]{xL, 0, 0}, new float[]{xL, y1, z1}, new float[]{xL, y0, z0});
                // Right disc tri
                addTri(out, new float[]{xR, 0, 0}, new float[]{xR, y0, z0}, new float[]{xR, y1, z1});
            }
            return toMesh(out);
        }

        private static void addQuad(List<Float> out, float[] a, float[] b, float[] c, float[] d) {
            addTri(out, a, b, c);
            addTri(out, a, c, d);
        }

        private static void addTri(List<Float> out, float[] a, float[] b, float[] c) {
            float ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
            float vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
            float nx = uy * vz - uz * vy;
            float ny = uz * vx - ux * vz;
            float nz = ux * vy - uy * vx;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-6f) len = 1f;
            nx /= len; ny /= len; nz /= len;
            float[][] pts = new float[][]{a, b, c};
            for (float[] p : pts) {
                out.add(p[0]); out.add(p[1]); out.add(p[2]);
                out.add(nx); out.add(ny); out.add(nz);
            }
        }

        private static Mesh toMesh(List<Float> list) {
            float[] arr = new float[list.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = list.get(i);
            return new Mesh(arr);
        }
    }
}
