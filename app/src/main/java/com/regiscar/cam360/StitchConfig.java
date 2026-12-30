package com.regiscar.cam360;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Persistent Image Stitching 360° (AVM) calibration & live source settings.
 * Supports BOTH K4811 native 1x4 vertical stack (1280x2880: Band 0=Rear, 1=Left, 2=Right, 3=Front)
 * AND 2x2 quad-grid recordings (USB DVR MP4: TL=Front, TR=Right, BL=Rear, BR=Left).
 *
 * v1.5.0: Per-camera 4-corner projective Homography (X, Y of the 4 vertices / edges per camera)
 * with interactive drag handles, fine X/Y tuning, and camera isolation (e.g. Front + Left).
 */
public class StitchConfig {
    private static final String PREF = "regiscar360_stitch_v2";

    public static final int SRC_AUTO = 0;         // Auto: Camera2 -> AVM AMapService -> DVR 2x2 -> Studio
    public static final int SRC_CAMERA2 = 1;      // Direct Android Camera2 (K4811 1x4 1280x2880 or 2x2)
    public static final int SRC_AVM_AMAP = 2;     // OEM com.ivicar.avm exported AIDL (com.nwd.360.ACTION_GDCAMERA_SERVICE)
    public static final int SRC_DVR_2X2 = 3;      // Real 2x2 quad-fisheye USB DVR video
    public static final int SRC_DEMO_2X2 = 4;     // Built-in synthetic 4-camera fisheye grid
    public static final int SRC_STUDIO = 5;       // Pure 3D studio floor

    public static final int LAYOUT_AUTO = 0;      // Auto-detect: 1x4 for 1280x2880, 2x2 for DVR/Demo, Single for 1-cam
    public static final int LAYOUT_1X4_VERT = 1;  // Force 1x4 Vertical Stack (K4811 native 1280x2880)
    public static final int LAYOUT_2X2_GRID = 2;  // Force 2x2 Quad Grid (USB DVR MP4)
    public static final int LAYOUT_SINGLE = 3;    // Full uncropped single camera (no 4-way split)

    // Camera indices: 0=Front, 1=Rear, 2=Left, 3=Right
    public static final int CAM_FRONT = 0;
    public static final int CAM_REAR  = 1;
    public static final int CAM_LEFT  = 2;
    public static final int CAM_RIGHT = 3;

    public static final int MASK_FRONT = 1;
    public static final int MASK_REAR  = 2;
    public static final int MASK_LEFT  = 4;
    public static final int MASK_RIGHT = 8;
    public static final int MASK_FRONT_LEFT = MASK_FRONT | MASK_LEFT;
    public static final int MASK_FRONT_RIGHT = MASK_FRONT | MASK_RIGHT;
    public static final int MASK_REAR_LEFT = MASK_REAR | MASK_LEFT;
    public static final int MASK_REAR_RIGHT = MASK_REAR | MASK_RIGHT;
    public static final int MASK_ALL = MASK_FRONT | MASK_REAR | MASK_LEFT | MASK_RIGHT;

    // World half-span of the Bird's-Eye calibration plane (comfortable margin around ±5.20 corners)
    public static final float CALIB_WORLD_SPAN = 6.2f;

    public int sourceMode = SRC_AUTO;
    public int layoutMode = LAYOUT_AUTO;
    public int quadPreset = 0;
    public boolean mirrorRear = true;
    public boolean flipVertical = false;
    public boolean useRealisticCar = true;     // true = Photorealistic car sprites (Honda Fit 2007 Prata), false = 3D model
    public boolean autoOpenOnReverse = true;   // Auto-open RegisCar 360 on K4811 reverse gear (R)
    public int reverseExitFrontSec = 0;        // 0 = exit immediately when leaving R, 5 = show Front camera 5s then exit
    public boolean turnSignalCameraOnLauncher = false; // Default OFF — user enables in 360 settings!
    public int turnSignalHoldMs = 2000;        // 12V blinking wire hold/debounce window (1500 / 2000 / 3000 ms)
    public boolean turnSignalSuppressOem = true; // Dismiss OEM 360 fullscreen popup when turn signal fires

    public float fisheyeK1 = 0.36f;       // Global radial fisheye undistortion strength (0.0 .. 0.75)
    public float ipmScale = 1.00f;        // Bird's-Eye IPM projection zoom (0.60 .. 1.60)
    public float seamBlend = 0.16f;       // Alpha feathering overlap width (0.04 .. 0.36)
    public float bowlHeight = 1.15f;      // 3D Bowl outer wall curvature height (0.40 .. 2.20)
    public float exposureGain = 1.02f;    // Brightness / gain balance (0.70 .. 1.45)
    public float cropMargin = 0.04f;      // Edge trim per camera slice (0.00 .. 0.14)

    // Per-camera 4-corner Homography calibration:
    // Each camera has 4 vertices (P0=TL, P1=TR, P2=BR, P3=BL) in Bird's-Eye world coords (X, Y):
    //   X: negative = left of car, positive = right of car
    //   Y: positive = front of car (top of screen), negative = rear of car (bottom of screen)
    // Stored as 8 floats: [x0, y0, x1, y1, x2, y2, x3, y3]
    public boolean useQuadHomography = true;
    public final float[][] camQuads = new float[4][8];
    public final float[] camFisheyeK1 = new float[]{0.36f, 0.36f, 0.36f, 0.36f};
    public final boolean[] camFlipX = new boolean[]{false, false, false, false};
    public final boolean[] camFlipY = new boolean[]{false, false, false, false};

    // Calibration Lab UI state (supports all 4 cameras + all 4 diagonal junctions!)
    public int calibCamMask = MASK_ALL;
    public boolean calibXrayBlend = true;  // 50/50 overlap transparency to align lines easily
    public boolean calibShowGrid = true;
    public boolean calibShowHandles = true;

    public StitchConfig() {
        resetAllQuads();
    }

    public void resetAllQuads() {
        for (int c = 0; c < 4; c++) {
            resetCameraQuad(c);
        }
    }

    /**
     * Sensible initial trapezoids around the car (car body occupies ~X in [-0.90, +0.90], Y in [-1.95, +1.95]).
     * Front & Left overlap generously on the front-left diagonal so the user can immediately align them!
     */
    public void resetCameraQuad(int cam) {
        if (cam == CAM_FRONT) {
            // P0=Far-Left (u=0,v=0), P1=Far-Right (u=1,v=0), P2=Near-Right (u=1,v=1), P3=Near-Left (u=0,v=1)
            setQuad(CAM_FRONT, -4.60f, 5.20f, 4.60f, 5.20f, 1.55f, 1.70f, -1.55f, 1.70f);
            camFisheyeK1[CAM_FRONT] = 0.36f;
            camFlipX[CAM_FRONT] = false;
            camFlipY[CAM_FRONT] = false;
        } else if (cam == CAM_REAR) {
            // P0=Far-Right (u=0,v=0), P1=Far-Left (u=1,v=0), P2=Near-Left (u=1,v=1), P3=Near-Right (u=0,v=1)
            setQuad(CAM_REAR, 4.60f, -5.20f, -4.60f, -5.20f, -1.55f, -1.70f, 1.55f, -1.70f);
            camFisheyeK1[CAM_REAR] = 0.36f;
            camFlipX[CAM_REAR] = false;
            camFlipY[CAM_REAR] = false;
        } else if (cam == CAM_LEFT) {
            // P0=Far-Rear-Left (u=0,v=0), P1=Far-Front-Left (u=1,v=0), P2=Near-Front-Left (u=1,v=1), P3=Near-Rear-Left (u=0,v=1)
            setQuad(CAM_LEFT, -4.80f, -4.50f, -4.80f, 4.50f, -0.82f, 2.25f, -0.82f, -2.25f);
            camFisheyeK1[CAM_LEFT] = 0.36f;
            camFlipX[CAM_LEFT] = false;
            camFlipY[CAM_LEFT] = false;
        } else if (cam == CAM_RIGHT) {
            // P0=Far-Front-Right (u=0,v=0), P1=Far-Rear-Right (u=1,v=0), P2=Near-Rear-Right (u=1,v=1), P3=Near-Front-Right (u=0,v=1)
            setQuad(CAM_RIGHT, 4.80f, 4.50f, 4.80f, -4.50f, 0.82f, -2.25f, 0.82f, 2.25f);
            camFisheyeK1[CAM_RIGHT] = 0.36f;
            camFlipX[CAM_RIGHT] = false;
            camFlipY[CAM_RIGHT] = false;
        }
    }

    public void setQuad(int cam, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3) {
        if (cam < 0 || cam > 3) return;
        float[] q = camQuads[cam];
        q[0] = x0; q[1] = y0;
        q[2] = x1; q[3] = y1;
        q[4] = x2; q[5] = y2;
        q[6] = x3; q[7] = y3;
    }

    public void translateCameraQuad(int cam, float dx, float dy) {
        if (cam < 0 || cam > 3) return;
        float[] q = camQuads[cam];
        for (int i = 0; i < 4; i++) {
            q[i * 2] = clampCoord(q[i * 2] + dx);
            q[i * 2 + 1] = clampCoord(q[i * 2 + 1] + dy);
        }
    }

    public void scaleCameraQuad(int cam, float factor) {
        if (cam < 0 || cam > 3) return;
        float[] q = camQuads[cam];
        float cx = (q[0] + q[2] + q[4] + q[6]) * 0.25f;
        float cy = (q[1] + q[3] + q[5] + q[7]) * 0.25f;
        for (int i = 0; i < 4; i++) {
            q[i * 2] = clampCoord(cx + (q[i * 2] - cx) * factor);
            q[i * 2 + 1] = clampCoord(cy + (q[i * 2 + 1] - cy) * factor);
        }
    }

    /**
     * Symmetrically mirrors Left camera corners (X -> -X) onto Right camera!
     * Left:  P0=RearOuter, P1=FrontOuter, P2=FrontInner, P3=RearInner
     * Right: P0=FrontOuter, P1=RearOuter, P2=RearInner, P3=FrontInner
     */
    public void mirrorLeftToRight() {
        float[] l = camQuads[CAM_LEFT];
        setQuad(CAM_RIGHT,
                clampCoord(-l[2]), clampCoord(l[3]),   // P0 FrtExt <- L.P1
                clampCoord(-l[0]), clampCoord(l[1]),   // P1 TrásExt <- L.P0
                clampCoord(-l[6]), clampCoord(l[7]),   // P2 TrásCar <- L.P3
                clampCoord(-l[4]), clampCoord(l[5]));  // P3 FrtCar <- L.P2
        camFisheyeK1[CAM_RIGHT] = camFisheyeK1[CAM_LEFT];
    }

    /** Symmetrically mirrors Right camera corners (X -> -X) onto Left camera! */
    public void mirrorRightToLeft() {
        float[] r = camQuads[CAM_RIGHT];
        setQuad(CAM_LEFT,
                clampCoord(-r[2]), clampCoord(r[3]),
                clampCoord(-r[0]), clampCoord(r[1]),
                clampCoord(-r[6]), clampCoord(r[7]),
                clampCoord(-r[4]), clampCoord(r[5]));
        camFisheyeK1[CAM_LEFT] = camFisheyeK1[CAM_RIGHT];
    }

    /**
     * Symmetrically mirrors Front camera corners (X -> -X, Y -> -Y) onto Rear camera!
     * Front: P0=FarLeft, P1=FarRight, P2=NearRight, P3=NearLeft
     * Rear:  P0=FarRight, P1=FarLeft, P2=NearLeft, P3=NearRight
     */
    public void mirrorFrontToRear() {
        float[] f = camQuads[CAM_FRONT];
        setQuad(CAM_REAR,
                clampCoord(-f[0]), clampCoord(-f[1]),
                clampCoord(-f[2]), clampCoord(-f[3]),
                clampCoord(-f[4]), clampCoord(-f[5]),
                clampCoord(-f[6]), clampCoord(-f[7]));
        camFisheyeK1[CAM_REAR] = camFisheyeK1[CAM_FRONT];
    }

    /** Applies built-in vehicle geometry presets (0=Honda Fit Hatch, 1=SUV, 2=Sedan, 3=Picape). */
    public void applyVehiclePreset(int presetIdx) {
        if (presetIdx == 1) {
            // SUV Compacto / Médio (câmeras mais altas, visão mais ampla)
            setQuad(CAM_FRONT, -5.00f, 5.60f,  5.00f, 5.60f,  1.75f, 1.85f, -1.75f, 1.85f);
            setQuad(CAM_REAR,   5.00f,-5.60f, -5.00f,-5.60f, -1.75f,-1.85f,  1.75f,-1.85f);
            setQuad(CAM_LEFT,  -5.20f,-4.80f, -5.20f, 4.80f, -0.92f, 2.35f, -0.92f,-2.35f);
            setQuad(CAM_RIGHT,  5.20f, 4.80f,  5.20f,-4.80f,  0.92f,-2.35f,  0.92f, 2.35f);
            seamBlend = 0.18f;
        } else if (presetIdx == 2) {
            // Sedan Médio (comprimento maior frente/traseira)
            setQuad(CAM_FRONT, -4.70f, 5.40f,  4.70f, 5.40f,  1.60f, 1.95f, -1.60f, 1.95f);
            setQuad(CAM_REAR,   4.70f,-5.40f, -4.70f,-5.40f, -1.60f,-1.95f,  1.60f,-1.95f);
            setQuad(CAM_LEFT,  -4.85f,-4.90f, -4.85f, 4.90f, -0.84f, 2.50f, -0.84f,-2.50f);
            setQuad(CAM_RIGHT,  4.85f, 4.90f,  4.85f,-4.90f,  0.84f,-2.50f,  0.84f, 2.50f);
            seamBlend = 0.16f;
        } else if (presetIdx == 3) {
            // Picape Média (caçamba longa + distância lateral maior)
            setQuad(CAM_FRONT, -5.20f, 5.80f,  5.20f, 5.80f,  1.80f, 2.05f, -1.80f, 2.05f);
            setQuad(CAM_REAR,   5.20f,-5.80f, -5.20f,-5.80f, -1.80f,-2.15f,  1.80f,-2.15f);
            setQuad(CAM_LEFT,  -5.30f,-5.30f, -5.30f, 5.20f, -0.96f, 2.60f, -0.96f,-2.70f);
            setQuad(CAM_RIGHT,  5.30f, 5.20f,  5.30f,-5.30f,  0.96f,-2.70f,  0.96f, 2.60f);
            seamBlend = 0.20f;
        } else {
            // 0: Honda Fit 2007 / Hatch Compacto
            resetAllQuads();
            seamBlend = 0.16f;
        }
        for (int c = 0; c < 4; c++) {
            camFisheyeK1[c] = 0.36f;
            camFlipX[c] = false;
            camFlipY[c] = false;
        }
        useQuadHomography = true;
    }

    private static File getPresetsFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "stitch_presets.json");
    }

    public boolean saveCustomPreset(String presetName) {
        if (presetName == null || presetName.trim().isEmpty()) return false;
        try {
            JSONObject all = readAllCustomPresets();
            all.put(presetName.trim(), new JSONObject(toQuadsJson()));
            FileOutputStream fos = new FileOutputStream(getPresetsFile());
            fos.write(all.toString(2).getBytes("UTF-8"));
            fos.flush();
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean loadCustomPreset(String presetName) {
        try {
            JSONObject all = readAllCustomPresets();
            JSONObject obj = all.optJSONObject(presetName);
            if (obj == null) return false;
            applyQuadsJson(obj.toString());
            if (obj.has("seamBlend")) {
                seamBlend = (float) obj.optDouble("seamBlend", seamBlend);
            }
            useQuadHomography = true;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean deleteCustomPreset(String presetName) {
        try {
            JSONObject all = readAllCustomPresets();
            if (!all.has(presetName)) return false;
            all.remove(presetName);
            FileOutputStream fos = new FileOutputStream(getPresetsFile());
            fos.write(all.toString(2).getBytes("UTF-8"));
            fos.flush();
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public java.util.List<String> listCustomPresetNames() {
        java.util.List<String> names = new java.util.ArrayList<String>();
        JSONObject all = readAllCustomPresets();
        java.util.Iterator<String> it = all.keys();
        while (it.hasNext()) {
            names.add(it.next());
        }
        java.util.Collections.sort(names);
        return names;
    }

    private static JSONObject readAllCustomPresets() {
        try {
            File f = getPresetsFile();
            if (!f.exists() || f.length() < 2) return new JSONObject();
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public static float clampCoord(float v) {
        return Math.max(-7.5f, Math.min(7.5f, Math.round(v * 100f) / 100f));
    }

    /**
     * Computes exact 3x3 Projective Homography mapping world Bird's-Eye quad (x0,y0..x3,y3)
     * into normalized camera UV square (0,0), (1,0), (1,1), (0,1).
     * Returns float[9] in OpenGL ES 2.0 COLUMN-MAJOR order, or null if degenerate.
     */
    public static float[] computeWorldToUvHomography(float[] quad8) {
        if (quad8 == null || quad8.length < 8) return null;
        double[] dstU = new double[]{0.0, 1.0, 1.0, 0.0};
        double[] dstV = new double[]{0.0, 0.0, 1.0, 1.0};

        double[][] a = new double[8][9];
        for (int i = 0; i < 4; i++) {
            double x = quad8[i * 2];
            double y = quad8[i * 2 + 1];
            double u = dstU[i];
            double v = dstV[i];

            int r0 = i * 2;
            a[r0][0] = x;  a[r0][1] = y;  a[r0][2] = 1.0;
            a[r0][3] = 0;  a[r0][4] = 0;  a[r0][5] = 0;
            a[r0][6] = -u * x; a[r0][7] = -u * y; a[r0][8] = u;

            int r1 = r0 + 1;
            a[r1][0] = 0;  a[r1][1] = 0;  a[r1][2] = 0;
            a[r1][3] = x;  a[r1][4] = y;  a[r1][5] = 1.0;
            a[r1][6] = -v * x; a[r1][7] = -v * y; a[r1][8] = v;
        }

        // Gaussian elimination with partial pivoting
        for (int col = 0; col < 8; col++) {
            int pivot = col;
            double maxAbs = Math.abs(a[col][col]);
            for (int r = col + 1; r < 8; r++) {
                double av = Math.abs(a[r][col]);
                if (av > maxAbs) {
                    maxAbs = av;
                    pivot = r;
                }
            }
            if (maxAbs < 1e-9) return null;
            if (pivot != col) {
                double[] tmp = a[col];
                a[col] = a[pivot];
                a[pivot] = tmp;
            }
            double div = a[col][col];
            for (int j = col; j <= 8; j++) a[col][j] /= div;
            for (int r = 0; r < 8; r++) {
                if (r == col) continue;
                double factor = a[r][col];
                if (Math.abs(factor) < 1e-12) continue;
                for (int j = col; j <= 8; j++) {
                    a[r][j] -= factor * a[col][j];
                }
            }
        }

        float h00 = (float) a[0][8], h01 = (float) a[1][8], h02 = (float) a[2][8];
        float h10 = (float) a[3][8], h11 = (float) a[4][8], h12 = (float) a[5][8];
        float h20 = (float) a[6][8], h21 = (float) a[7][8], h22 = 1.0f;

        // OpenGL ES 2.0 column-major layout!
        return new float[]{
                h00, h10, h20,
                h01, h11, h21,
                h02, h12, h22
        };
    }

    public static StitchConfig load(Context ctx) {
        StitchConfig c = new StitchConfig();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            c.sourceMode = sp.getInt("sourceMode", SRC_AUTO);
            c.layoutMode = sp.getInt("layoutMode", LAYOUT_AUTO);
            c.quadPreset = sp.getInt("quadPreset", 0);
            c.mirrorRear = sp.getBoolean("mirrorRear", true);
            c.flipVertical = sp.getBoolean("flipVertical", false);
            c.useRealisticCar = sp.getBoolean("useRealisticCar", true);
            c.autoOpenOnReverse = sp.getBoolean("autoOpenOnReverse", true);
            c.reverseExitFrontSec = sp.getInt("reverseExitFrontSec", 0);
            c.turnSignalCameraOnLauncher = sp.getBoolean("turnSignalCameraOnLauncher", false);
            c.turnSignalHoldMs = sp.getInt("turnSignalHoldMs", 2000);
            c.turnSignalSuppressOem = sp.getBoolean("turnSignalSuppressOem", true);
            c.fisheyeK1 = sp.getFloat("fisheyeK1", 0.36f);
            c.ipmScale = sp.getFloat("ipmScale", 1.00f);
            c.seamBlend = sp.getFloat("seamBlend", 0.16f);
            c.bowlHeight = sp.getFloat("bowlHeight", 1.15f);
            c.exposureGain = sp.getFloat("exposureGain", 1.02f);
            c.cropMargin = sp.getFloat("cropMargin", 0.04f);
            c.useQuadHomography = sp.getBoolean("useQuadHomography", true);
            c.calibCamMask = sp.getInt("calibCamMask", MASK_ALL);
            c.calibXrayBlend = sp.getBoolean("calibXrayBlend", true);
            c.calibShowGrid = sp.getBoolean("calibShowGrid", true);
            c.calibShowHandles = sp.getBoolean("calibShowHandles", true);

            String quadJson = sp.getString("camQuadsJson", null);
            if (quadJson == null || quadJson.isEmpty()) {
                quadJson = readQuadsFile();
            }
            if (quadJson != null && !quadJson.isEmpty()) {
                c.applyQuadsJson(quadJson);
            }
        } catch (Exception ignored) {}
        return c;
    }

    public void save(Context ctx) {
        try {
            String quadJson = toQuadsJson();
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit()
                    .putInt("sourceMode", sourceMode)
                    .putInt("layoutMode", layoutMode)
                    .putInt("quadPreset", quadPreset)
                    .putBoolean("mirrorRear", mirrorRear)
                    .putBoolean("flipVertical", flipVertical)
                    .putBoolean("useRealisticCar", useRealisticCar)
                    .putBoolean("autoOpenOnReverse", autoOpenOnReverse)
                    .putInt("reverseExitFrontSec", reverseExitFrontSec)
                    .putBoolean("turnSignalCameraOnLauncher", turnSignalCameraOnLauncher)
                    .putInt("turnSignalHoldMs", turnSignalHoldMs)
                    .putBoolean("turnSignalSuppressOem", turnSignalSuppressOem)
                    .putFloat("fisheyeK1", fisheyeK1)
                    .putFloat("ipmScale", ipmScale)
                    .putFloat("seamBlend", seamBlend)
                    .putFloat("bowlHeight", bowlHeight)
                    .putFloat("exposureGain", exposureGain)
                    .putFloat("cropMargin", cropMargin)
                    .putBoolean("useQuadHomography", useQuadHomography)
                    .putInt("calibCamMask", calibCamMask)
                    .putBoolean("calibXrayBlend", calibXrayBlend)
                    .putBoolean("calibShowGrid", calibShowGrid)
                    .putBoolean("calibShowHandles", calibShowHandles)
                    .putString("camQuadsJson", quadJson)
                    .apply();
            syncReverseFlagFile(autoOpenOnReverse, reverseExitFrontSec);
            syncTurnSignalConfigFile(ctx, turnSignalCameraOnLauncher, turnSignalHoldMs, turnSignalSuppressOem, quadPreset, layoutMode);
            writeQuadsFile(quadJson);
        } catch (Exception ignored) {}
    }

    public String toQuadsJson() {
        try {
            String[] names = new String[]{"front", "rear", "left", "right"};
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("seamBlend", Math.round(seamBlend * 1000.0) / 1000.0);
            root.put("cropMargin", Math.round(cropMargin * 1000.0) / 1000.0);
            JSONObject cams = new JSONObject();
            for (int c = 0; c < 4; c++) {
                JSONObject o = new JSONObject();
                o.put("fisheyeK1", Math.round(camFisheyeK1[c] * 1000.0) / 1000.0);
                o.put("flipX", camFlipX[c]);
                o.put("flipY", camFlipY[c]);
                JSONArray pts = new JSONArray();
                for (int p = 0; p < 4; p++) {
                    JSONObject pt = new JSONObject();
                    pt.put("x", Math.round(camQuads[c][p * 2] * 100.0) / 100.0);
                    pt.put("y", Math.round(camQuads[c][p * 2 + 1] * 100.0) / 100.0);
                    pts.put(pt);
                }
                o.put("corners", pts);
                cams.put(names[c], o);
            }
            root.put("cameras", cams);
            return root.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    public void applyQuadsJson(String json) {
        try {
            String[] names = new String[]{"front", "rear", "left", "right"};
            JSONObject root = new JSONObject(json);
            if (root.has("seamBlend")) {
                seamBlend = (float) root.optDouble("seamBlend", seamBlend);
            }
            JSONObject cams = root.optJSONObject("cameras");
            if (cams == null) return;
            for (int c = 0; c < 4; c++) {
                JSONObject o = cams.optJSONObject(names[c]);
                if (o == null) continue;
                camFisheyeK1[c] = (float) o.optDouble("fisheyeK1", camFisheyeK1[c]);
                camFlipX[c] = o.optBoolean("flipX", camFlipX[c]);
                camFlipY[c] = o.optBoolean("flipY", camFlipY[c]);
                JSONArray pts = o.optJSONArray("corners");
                if (pts != null && pts.length() == 4) {
                    for (int p = 0; p < 4; p++) {
                        JSONObject pt = pts.optJSONObject(p);
                        if (pt != null) {
                            camQuads[c][p * 2] = (float) pt.optDouble("x", camQuads[c][p * 2]);
                            camQuads[c][p * 2 + 1] = (float) pt.optDouble("y", camQuads[c][p * 2 + 1]);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    public String formatMagicNumbersSummary() {
        String[] labels = new String[]{"FRONTAL (F)", "TRASEIRA (T)", "LATERAL ESQ. (E)", "LATERAL DIR. (D)"};
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c < 4; c++) {
            float[] q = camQuads[c];
            sb.append(labels[c]).append(String.format(Locale.US, " [k1=%.2f%s%s]\n",
                    camFisheyeK1[c], camFlipX[c] ? " FlipX" : "", camFlipY[c] ? " FlipY" : ""));
            sb.append(String.format(Locale.US, "  P0(SupEsq): X=%+.2f  Y=%+.2f\n", q[0], q[1]));
            sb.append(String.format(Locale.US, "  P1(SupDir): X=%+.2f  Y=%+.2f\n", q[2], q[3]));
            sb.append(String.format(Locale.US, "  P2(InfDir): X=%+.2f  Y=%+.2f\n", q[4], q[5]));
            sb.append(String.format(Locale.US, "  P3(InfEsq): X=%+.2f  Y=%+.2f\n\n", q[6], q[7]));
        }
        return sb.toString().trim();
    }

    private static void writeQuadsFile(String payload) {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "stitch_quads.json");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(payload.getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }

    private static String readQuadsFile() {
        try {
            File f = new File(Environment.getExternalStorageDirectory(), "RegisCar/stitch_quads.json");
            if (!f.exists() || f.length() < 10) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes a shared JSON config so REGISCAR Launcher (Home & Cockpit) respects the 360 turn-signal camera setting! */
    public static void syncTurnSignalConfigFile(Context ctx, boolean enabled, int holdMs, boolean suppressOem,
                                                int quadPreset, int layoutMode) {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "360_turn_signal.json");
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("holdMs", Math.max(1000, Math.min(5000, holdMs)));
            o.put("suppressOem", suppressOem);
            o.put("quadPreset", quadPreset);
            o.put("layoutMode", layoutMode);
            o.put("updatedAt", System.currentTimeMillis());
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(o.toString().getBytes("UTF-8"));
            fos.flush();
            fos.close();
            if (ctx != null) {
                android.content.Intent b = new android.content.Intent("com.regiscar.cam360.TURN_SIGNAL_CFG_CHANGED");
                b.putExtra("enabled", enabled);
                b.putExtra("holdMs", holdMs);
                b.putExtra("suppressOem", suppressOem);
                b.putExtra("quadPreset", quadPreset);
                ctx.sendBroadcast(b);
            }
        } catch (Exception ignored) {}
    }

    /** Writes a tiny shared flag file ("1:0" or "1:5") so RegisCar Launcher knows auto-reverse + front delay! */
    public static void syncReverseFlagFile(boolean enabled, int frontDelaySec) {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "reverse_360.flag");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(((enabled ? "1" : "0") + ":" + Math.max(0, frontDelaySec)).getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {}
    }

    public void resetDefaults() {
        layoutMode = LAYOUT_AUTO;
        quadPreset = 0;
        mirrorRear = true;
        flipVertical = false;
        fisheyeK1 = 0.36f;
        ipmScale = 1.00f;
        seamBlend = 0.16f;
        bowlHeight = 1.15f;
        exposureGain = 1.02f;
        cropMargin = 0.04f;
        useQuadHomography = true;
        resetAllQuads();
    }

    /**
     * Returns camera slot indices [frontSlot, rearSlot, leftSlot, rightSlot] in 0..3.
     */
    public int[] getSlotMap(boolean is1x4Vertical, boolean isDemo) {
        if (isDemo) {
            return new int[]{0, 1, 2, 3};
        }
        if (is1x4Vertical) {
            if (quadPreset == 1) return new int[]{0, 1, 2, 3};
            if (quadPreset == 2) return new int[]{3, 0, 2, 1};
            if (quadPreset == 3) return new int[]{0, 3, 1, 2};
            return new int[]{3, 0, 1, 2}; // Exact K4811 CameraFilter: 0=Rear, 1=Left, 2=Right, 3=Front
        } else {
            if (quadPreset == 1) return new int[]{0, 1, 2, 3};
            if (quadPreset == 2) return new int[]{0, 2, 1, 3};
            if (quadPreset == 3) return new int[]{1, 0, 3, 2};
            return new int[]{0, 2, 3, 1}; // Exact K4811 DVR CameraFilter: TL=Front, TR=Right, BL=Rear, BR=Left
        }
    }

    public static String getCameraShortName(int cam) {
        switch (cam) {
            case CAM_FRONT: return "Frontal";
            case CAM_REAR:  return "Traseira";
            case CAM_LEFT:  return "Esquerda";
            case CAM_RIGHT: return "Direita";
            default: return "Câmera";
        }
    }

    public static String getCornerLabel(int cam, int pIdx) {
        if (cam == CAM_LEFT) {
            String[] l = new String[]{"P0 TrásExt", "P1 FrtExt", "P2 FrtCar", "P3 TrásCar"};
            return l[pIdx & 3];
        } else if (cam == CAM_RIGHT) {
            String[] l = new String[]{"P0 FrtExt", "P1 TrásExt", "P2 TrásCar", "P3 FrtCar"};
            return l[pIdx & 3];
        } else if (cam == CAM_REAR) {
            String[] l = new String[]{"P0 ExtDir", "P1 ExtEsq", "P2 CarEsq", "P3 CarDir"};
            return l[pIdx & 3];
        }
        String[] l = new String[]{"P0 SupEsq", "P1 SupDir", "P2 InfDir", "P3 InfEsq"};
        return l[pIdx & 3];
    }

    public String getLayoutModeLabel() {
        if (layoutMode == LAYOUT_1X4_VERT) return "1×4 Vertical (K4811)";
        if (layoutMode == LAYOUT_2X2_GRID) return "2×2 Grade (DVR)";
        if (layoutMode == LAYOUT_SINGLE) return "Câmera Inteira (Sem Corte)";
        return "Auto (Detecta 4-Câm / 1-Câm)";
    }

    public String getQuadPresetLabel() {
        if (quadPreset == 1) return "Ordem Alt. 1 (F/T/E/D)";
        if (quadPreset == 2) return "Ordem Alt. 2 (E/D Inv.)";
        if (quadPreset == 3) return "Ordem Alt. 3 (F/T Inv.)";
        return "Padrão K4811 Original";
    }

    public static String getSourceLabel(int mode) {
        switch (mode) {
            case SRC_CAMERA2: return "Câm. 360 (Camera2)";
            case SRC_AVM_AMAP: return "AVM Ao Vivo (Bridge)";
            case SRC_DVR_2X2: return "DVR 4-Câm (USB)";
            case SRC_DEMO_2X2: return "Teste Fisheye 2×2";
            case SRC_STUDIO: return "Estúdio 3D";
            default: return "Automático";
        }
    }
}
