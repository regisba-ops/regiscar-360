package com.regiscar.cam360;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persistent Image Stitching 360° (AVM) calibration & live source settings.
 * Supports BOTH K4811 native 1x4 vertical stack (1280x2880: Band 0=Rear, 1=Left, 2=Right, 3=Front)
 * AND 2x2 quad-grid recordings (USB DVR MP4: TL=Front, TR=Right, BL=Rear, BR=Left).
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

    public int sourceMode = SRC_AUTO;
    public int layoutMode = LAYOUT_AUTO;
    public int quadPreset = 0;
    public boolean mirrorRear = true;
    public boolean flipVertical = false;
    public boolean autoOpenOnReverse = true;   // Auto-open RegisCar 360 on K4811 reverse gear (R)
    public int reverseExitFrontSec = 0;        // 0 = exit immediately when leaving R, 5 = show Front camera 5s then exit

    public float fisheyeK1 = 0.36f;       // Radial fisheye undistortion strength (0.0 .. 0.75)
    public float ipmScale = 1.00f;        // Bird's-Eye IPM projection zoom (0.60 .. 1.60)
    public float seamBlend = 0.16f;       // Alpha feathering overlap width at the 4 diagonals (0.04 .. 0.36)
    public float bowlHeight = 1.15f;      // 3D Bowl outer wall curvature height (0.40 .. 2.20)
    public float exposureGain = 1.02f;    // Brightness / gain balance (0.70 .. 1.45)
    public float cropMargin = 0.04f;      // Edge trim per camera slice (0.00 .. 0.14)

    public static StitchConfig load(Context ctx) {
        StitchConfig c = new StitchConfig();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            c.sourceMode = sp.getInt("sourceMode", SRC_AUTO);
            c.layoutMode = sp.getInt("layoutMode", LAYOUT_AUTO);
            c.quadPreset = sp.getInt("quadPreset", 0);
            c.mirrorRear = sp.getBoolean("mirrorRear", true);
            c.flipVertical = sp.getBoolean("flipVertical", false);
            c.autoOpenOnReverse = sp.getBoolean("autoOpenOnReverse", true);
            c.reverseExitFrontSec = sp.getInt("reverseExitFrontSec", 0);
            c.fisheyeK1 = sp.getFloat("fisheyeK1", 0.36f);
            c.ipmScale = sp.getFloat("ipmScale", 1.00f);
            c.seamBlend = sp.getFloat("seamBlend", 0.16f);
            c.bowlHeight = sp.getFloat("bowlHeight", 1.15f);
            c.exposureGain = sp.getFloat("exposureGain", 1.02f);
            c.cropMargin = sp.getFloat("cropMargin", 0.04f);
        } catch (Exception ignored) {}
        return c;
    }

    public void save(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit()
                    .putInt("sourceMode", sourceMode)
                    .putInt("layoutMode", layoutMode)
                    .putInt("quadPreset", quadPreset)
                    .putBoolean("mirrorRear", mirrorRear)
                    .putBoolean("flipVertical", flipVertical)
                    .putBoolean("autoOpenOnReverse", autoOpenOnReverse)
                    .putInt("reverseExitFrontSec", reverseExitFrontSec)
                    .putFloat("fisheyeK1", fisheyeK1)
                    .putFloat("ipmScale", ipmScale)
                    .putFloat("seamBlend", seamBlend)
                    .putFloat("bowlHeight", bowlHeight)
                    .putFloat("exposureGain", exposureGain)
                    .putFloat("cropMargin", cropMargin)
                    .apply();
            syncReverseFlagFile(autoOpenOnReverse, reverseExitFrontSec);
        } catch (Exception ignored) {}
    }

    /** Writes a tiny shared flag file ("1:0" or "1:5") so RegisCar Launcher knows auto-reverse + front delay! */
    public static void syncReverseFlagFile(boolean enabled, int frontDelaySec) {
        try {
            java.io.File dir = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "RegisCar");
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, "reverse_360.flag");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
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
    }

    /**
     * Returns camera slot indices [frontSlot, rearSlot, leftSlot, rightSlot] in 0..3.
     * - For 1x4 vertical stack (K4811 native 1280x2880, extracted from com.ivicar.avm CameraFilter):
     *     Band 0 (top 0.00..0.25) = Rear, Band 1 (0.25..0.50) = Left,
     *     Band 2 (0.50..0.75) = Right, Band 3 (bottom 0.75..1.00) = Front.
     * - For 2x2 DVR grid (written by com.ivicar.avm CameraFilter):
     *     0=TL(Front), 1=TR(Right), 2=BL(Rear), 3=BR(Left).
     * - For Demo 2x2 grid:
     *     0=TL(Front), 1=TR(Rear), 2=BL(Left), 3=BR(Right).
     */
    public int[] getSlotMap(boolean is1x4Vertical, boolean isDemo) {
        if (isDemo) {
            return new int[]{0, 1, 2, 3};
        }
        if (is1x4Vertical) {
            if (quadPreset == 1) return new int[]{0, 1, 2, 3}; // Top->Bottom: F, T, E, D
            if (quadPreset == 2) return new int[]{3, 0, 2, 1}; // K4811 swapped L/R
            if (quadPreset == 3) return new int[]{0, 3, 1, 2}; // Top=F, Bottom=T, E, D
            return new int[]{3, 0, 1, 2}; // Exact K4811 CameraFilter: 0=Rear, 1=Left, 2=Right, 3=Front!
        } else {
            // 2x2 DVR MP4 grid
            if (quadPreset == 1) return new int[]{0, 1, 2, 3}; // TL=F, TR=T, BL=E, BR=D
            if (quadPreset == 2) return new int[]{0, 2, 1, 3}; // TL=F, TR=E, BL=T, BR=D
            if (quadPreset == 3) return new int[]{1, 0, 3, 2};
            return new int[]{0, 2, 3, 1}; // Exact K4811 DVR CameraFilter: TL=Front, TR=Right, BL=Rear, BR=Left!
        }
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
