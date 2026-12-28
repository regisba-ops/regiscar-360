package com.regiscar.cam360;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persistent Image Stitching 360° (AVM) calibration & live source settings.
 * Controls Fisheye Undistortion (k1), IPM ground scale, 4-corner Seam Blending feather width,
 * 3D Bowl curvature height, exposure gain, quadrant layout mapping, and video source selection.
 */
public class StitchConfig {
    private static final String PREF = "regiscar360_stitch_v1";

    public static final int SRC_AUTO = 0;         // Auto: Camera2 2x2 -> AVM AMapService -> DVR 2x2 -> Studio
    public static final int SRC_CAMERA2 = 1;      // Direct Android Camera2 (2x2 GridCamera)
    public static final int SRC_AVM_AMAP = 2;     // OEM com.ivicar.avm exported AIDL (com.nwd.360.ACTION_GDCAMERA_SERVICE)
    public static final int SRC_DVR_2X2 = 3;      // Real 2x2 quad-fisheye USB DVR video (great for calibration!)
    public static final int SRC_DEMO_2X2 = 4;     // Built-in synthetic 4-camera fisheye grid to preview stitching live
    public static final int SRC_STUDIO = 5;       // Pure 3D studio floor (no camera feed)

    // Quadrant indices inside a 2x2 Grid frame: 0=TopLeft, 1=TopRight, 2=BottomLeft, 3=BottomRight
    // Preset 0 (K4811 standard): Front=TL(0), Rear=TR(1), Left=BL(2), Right=BR(3)
    // Preset 1: Front=TL(0), Left=TR(1), Right=BL(2), Rear=BR(3)
    // Preset 2: Front=TL(0), Rear=BL(2), Left=TR(1), Right=BR(3)
    public int quadPreset = 0;

    public int sourceMode = SRC_AUTO;
    public float fisheyeK1 = 0.34f;       // Radial fisheye undistortion strength (0.0 .. 0.75)
    public float ipmScale = 1.00f;        // Bird's-Eye IPM projection zoom (0.60 .. 1.60)
    public float seamBlend = 0.18f;       // Alpha feathering overlap width at the 4 diagonals (0.04 .. 0.36)
    public float bowlHeight = 1.20f;      // 3D Bowl outer wall curvature height (0.40 .. 2.20)
    public float exposureGain = 1.04f;    // Brightness / gain balance (0.70 .. 1.45)
    public float cropMargin = 0.04f;      // Inner black border trim per quadrant (0.00 .. 0.14)

    public static StitchConfig load(Context ctx) {
        StitchConfig c = new StitchConfig();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            c.sourceMode = sp.getInt("sourceMode", SRC_AUTO);
            c.quadPreset = sp.getInt("quadPreset", 0);
            c.fisheyeK1 = sp.getFloat("fisheyeK1", 0.34f);
            c.ipmScale = sp.getFloat("ipmScale", 1.00f);
            c.seamBlend = sp.getFloat("seamBlend", 0.18f);
            c.bowlHeight = sp.getFloat("bowlHeight", 1.20f);
            c.exposureGain = sp.getFloat("exposureGain", 1.04f);
            c.cropMargin = sp.getFloat("cropMargin", 0.04f);
        } catch (Exception ignored) {}
        return c;
    }

    public void save(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit()
                    .putInt("sourceMode", sourceMode)
                    .putInt("quadPreset", quadPreset)
                    .putFloat("fisheyeK1", fisheyeK1)
                    .putFloat("ipmScale", ipmScale)
                    .putFloat("seamBlend", seamBlend)
                    .putFloat("bowlHeight", bowlHeight)
                    .putFloat("exposureGain", exposureGain)
                    .putFloat("cropMargin", cropMargin)
                    .apply();
        } catch (Exception ignored) {}
    }

    public void resetDefaults() {
        quadPreset = 0;
        fisheyeK1 = 0.34f;
        ipmScale = 1.00f;
        seamBlend = 0.18f;
        bowlHeight = 1.20f;
        exposureGain = 1.04f;
        cropMargin = 0.04f;
    }

    /** Returns quadrant mapping [frontQ, rearQ, leftQ, rightQ] where 0=TL, 1=TR, 2=BL, 3=BR. */
    public int[] getQuadMap() {
        if (quadPreset == 1) return new int[]{0, 3, 1, 2};
        if (quadPreset == 2) return new int[]{0, 2, 1, 3};
        if (quadPreset == 3) return new int[]{1, 0, 3, 2};
        return new int[]{0, 1, 2, 3};
    }

    public String getQuadPresetLabel() {
        if (quadPreset == 1) return "Frente/Esq/Dir/Trás";
        if (quadPreset == 2) return "Frente/Esq/Trás/Dir";
        if (quadPreset == 3) return "Invertido (T/F/D/E)";
        return "Padrão K4811 (F/T/E/D)";
    }

    public static String getSourceLabel(int mode) {
        switch (mode) {
            case SRC_CAMERA2: return "Câm. 2×2 (Camera2)";
            case SRC_AVM_AMAP: return "AVM Ao Vivo (Bridge)";
            case SRC_DVR_2X2: return "DVR 4-Câm (USB)";
            case SRC_DEMO_2X2: return "Teste Fisheye 2×2";
            case SRC_STUDIO: return "Estúdio 3D";
            default: return "Automático";
        }
    }
}
