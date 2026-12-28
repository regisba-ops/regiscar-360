package com.regiscar.cam360;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.util.ArrayList;
import java.util.List;

/**
 * Realistic metallic paint recolorer for transparent RGBA studio car sprites (e.g. Honda Fit 2007).
 * Uses the exact same 13 automotive color IDs as REGISCAR Launcher's Garage so the car color
 * chosen in the Launcher automatically matches all 8 photorealistic angles, top-down view,
 * Stitch calibration overlay, and 3D model inside RegisCar 360!
 */
public class RealisticCarRecolorer {
    public static final String COLOR_ORIGINAL = "original";

    public static class PaintColorOption {
        public final String id;
        public final String name;
        public final int swatchColor;
        public final float r, g, b;
        public final float lumScale;
        public final float gamma;
        public final float specBoost;

        public PaintColorOption(String id, String name, String swatchHex,
                                float r, float g, float b,
                                float lumScale, float gamma, float specBoost) {
            this.id = id;
            this.name = name;
            this.swatchColor = Color.parseColor(swatchHex);
            this.r = r;
            this.g = g;
            this.b = b;
            this.lumScale = lumScale;
            this.gamma = gamma;
            this.specBoost = specBoost;
        }
    }

    private static final List<PaintColorOption> OPTIONS = new ArrayList<PaintColorOption>();

    static {
        OPTIONS.add(new PaintColorOption(COLOR_ORIGINAL, "Original", "#BCC6D4", 1f, 1f, 1f, 1f, 1f, 0f));
        OPTIONS.add(new PaintColorOption("branco", "Branco Pérola", "#F0F3F8", 0.96f, 0.97f, 1.00f, 1.24f, 0.85f, 0.44f));
        OPTIONS.add(new PaintColorOption("prata", "Prata Metálico", "#BCC6D4", 0.85f, 0.88f, 0.92f, 1.00f, 1.00f, 0.40f));
        OPTIONS.add(new PaintColorOption("grafite", "Cinza Grafite", "#4C5563", 0.43f, 0.47f, 0.54f, 0.56f, 1.22f, 0.52f));
        OPTIONS.add(new PaintColorOption("preto", "Preto Ônix", "#1E242E", 0.19f, 0.21f, 0.26f, 0.30f, 1.42f, 0.66f));
        OPTIONS.add(new PaintColorOption("vermelho", "Vermelho Rubi", "#C61C26", 0.90f, 0.13f, 0.17f, 0.92f, 1.10f, 0.46f));
        OPTIONS.add(new PaintColorOption("azul", "Azul Metálico", "#1E66B8", 0.14f, 0.45f, 0.88f, 0.94f, 1.10f, 0.48f));
        OPTIONS.add(new PaintColorOption("azul_marinho", "Azul Marinho", "#18305E", 0.12f, 0.23f, 0.48f, 0.62f, 1.22f, 0.54f));
        OPTIONS.add(new PaintColorOption("vinho", "Vinho / Bordô", "#7A162C", 0.58f, 0.10f, 0.20f, 0.68f, 1.20f, 0.52f));
        OPTIONS.add(new PaintColorOption("verde", "Verde Esmeralda", "#1D6F4B", 0.13f, 0.54f, 0.34f, 0.78f, 1.12f, 0.48f));
        OPTIONS.add(new PaintColorOption("bege", "Bege Champagne", "#C6B089", 0.86f, 0.76f, 0.58f, 0.98f, 1.02f, 0.40f));
        OPTIONS.add(new PaintColorOption("laranja", "Laranja Cobre", "#DA5D18", 0.94f, 0.40f, 0.10f, 0.98f, 1.06f, 0.44f));
        OPTIONS.add(new PaintColorOption("amarelo", "Amarelo Esportivo", "#E0AE16", 0.96f, 0.76f, 0.11f, 1.04f, 1.00f, 0.38f));
    }

    public static List<PaintColorOption> getColorOptions() {
        return OPTIONS;
    }

    public static PaintColorOption getColorById(String colorId) {
        if (colorId == null || colorId.isEmpty()) return OPTIONS.get(0);
        for (PaintColorOption o : OPTIONS) {
            if (o.id.equalsIgnoreCase(colorId)) return o;
        }
        return OPTIONS.get(0);
    }

    /**
     * Recolors a mutable ARGB_8888 silver car studio sprite in place, preserving:
     * - Transparent background (alpha)
     * - Dark tinted windows, tires, rubber trim & grille
     * - Red tail lights & amber turn signals
     * - Studio clear-coat specular highlights
     */
    public static void recolorSpriteInPlace(Bitmap argb, String colorId) {
        if (argb == null || argb.isRecycled()) return;
        if (colorId == null || colorId.isEmpty()
                || COLOR_ORIGINAL.equalsIgnoreCase(colorId)
                || "prata".equalsIgnoreCase(colorId)) {
            return;
        }
        PaintColorOption opt = getColorById(colorId);
        if (COLOR_ORIGINAL.equals(opt.id)) return;

        int w = argb.getWidth();
        int h = argb.getHeight();
        int[] pixels = new int[w * h];
        argb.getPixels(pixels, 0, w, 0, 0, w, h);

        float[] hsv = new float[3];
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int a = (p >>> 24) & 0xFF;
            if (a < 18) continue;

            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;

            float rf = r / 255f;
            float gf = g / 255f;
            float bf = b / 255f;
            float lum = 0.299f * rf + 0.587f * gf + 0.114f * bf;

            // Protect dark tires, black rubber trim, grille, and dark tinted glass!
            float lumW = smoothstep(0.18f, 0.32f, lum);
            if (lumW <= 0.005f) continue;

            // Protect red tail lights, brake lights & amber turn signals!
            float redExcess = (r - Math.max(g, b)) / 255f;
            float warmExcess = ((r + g * 0.5f) / 1.5f - b) / 255f;
            float lightProtect = (1f - smoothstep(0.07f, 0.15f, redExcess))
                    * (1f - smoothstep(0.14f, 0.24f, warmExcess));
            if (lightProtect <= 0.005f) continue;

            Color.RGBToHSV(r, g, b, hsv);
            float neutralW = 1f - smoothstep(0.17f, 0.30f, hsv[1]);
            float weight = lumW * lightProtect * neutralW;
            if (weight <= 0.008f) continue;

            // Studio sprites are brighter than night-road photos (body midtone ~0.64 vs ~0.48)
            float baseL = clamp(lum * 0.88f, 0f, 1.05f);
            float curvedL = (float) Math.pow(clamp(baseL, 0f, 1f), opt.gamma) * opt.lumScale;
            float spec = smoothstep(0.64f, 0.96f, lum) * opt.specBoost;

            float nr = clamp(curvedL * opt.r * 1.48f + spec * 0.86f, 0.03f, 1f);
            float ng = clamp(curvedL * opt.g * 1.48f + spec * 0.89f, 0.03f, 1f);
            float nb = clamp(curvedL * opt.b * 1.48f + spec * 0.95f, 0.03f, 1f);

            float outR = rf * (1f - weight) + nr * weight;
            float outG = gf * (1f - weight) + ng * weight;
            float outB = bf * (1f - weight) + nb * weight;

            int ir = (int) (clamp(outR, 0f, 1f) * 255f + 0.5f);
            int ig = (int) (clamp(outG, 0f, 1f) * 255f + 0.5f);
            int ib = (int) (clamp(outB, 0f, 1f) * 255f + 0.5f);
            pixels[i] = (a << 24) | (ir << 16) | (ig << 8) | ib;
        }
        argb.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float smoothstep(float e0, float e1, float x) {
        if (e1 <= e0) return x >= e1 ? 1f : 0f;
        float t = clamp((x - e0) / (e1 - e0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }
}
