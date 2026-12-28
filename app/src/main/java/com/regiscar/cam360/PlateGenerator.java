package com.regiscar.cam360;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Environment;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Generates a crisp Brazilian Mercosul or Classic license plate texture aligned to the exact
 * UV mapping expected by com.ivicar.avm (/sdcard/3603D/plate.jpg — square image with plate
 * occupying the top 32.5% strip).
 */
public class PlateGenerator {
    public static final int STYLE_MERCOSUL = 0;
    public static final int STYLE_CLASSIC = 1;

    public static File getPlateFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "3603D");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "plate.jpg");
    }

    public static File getBackupPlateFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "3603D");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "plate_backup_original.jpg");
    }

    public static File getStyleSyncFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "plate_style.json");
    }

    public static void saveSharedPlateConfig(String rawPlate, String citySubtitle, int style) {
        try {
            String clean = rawPlate == null ? "" : rawPlate.trim().toUpperCase(Locale.US);
            JSONObject o = new JSONObject();
            o.put("plate", clean);
            o.put("city", citySubtitle == null ? "" : citySubtitle.trim().toUpperCase(Locale.US));
            o.put("style", style);
            o.put("updatedAt", System.currentTimeMillis());
            FileOutputStream fos = new FileOutputStream(getStyleSyncFile());
            fos.write(o.toString(2).getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }

    public static int readSavedPlateStyle() {
        try {
            File f = getStyleSyncFile();
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                return new JSONObject(sb.toString()).optInt("style", STYLE_MERCOSUL);
            }
        } catch (Exception ignored) {}
        return STYLE_MERCOSUL;
    }

    public static String readSavedPlateCity() {
        try {
            File f = getStyleSyncFile();
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                String c = new JSONObject(sb.toString()).optString("city", "").trim();
                if (!c.isEmpty()) return c;
            }
        } catch (Exception ignored) {}
        return "GOIANIA - GO";
    }

    public static String readSavedRegisCarPlate() {
        // 1. Primary source: RegisCar Launcher Trip Computer (/sdcard/RegisCar/veiculo.json)
        try {
            File f = new File(Environment.getExternalStorageDirectory(), "RegisCar/veiculo.json");
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject obj = new JSONObject(sb.toString());
                String p = obj.optString("plate", "").trim().toUpperCase(Locale.US);
                if (!p.isEmpty()) return p;
            }
        } catch (Exception ignored) {}

        // 2. Fallback: explicitly applied plate in /sdcard/RegisCar/plate_style.json
        try {
            File f = getStyleSyncFile();
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                String p = new JSONObject(sb.toString()).optString("plate", "").trim().toUpperCase(Locale.US);
                if (!p.isEmpty()) return p;
            }
        } catch (Exception ignored) {}

        // 2. Legacy fallback: /sdcard/RegisCar/trip_computer.json
        try {
            File f = new File(Environment.getExternalStorageDirectory(), "RegisCar/trip_computer.json");
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject obj = new JSONObject(sb.toString());
                JSONObject v = obj.optJSONObject("vehicle");
                if (v != null) {
                    String p = v.optString("plate", "").trim().toUpperCase(Locale.US);
                    if (!p.isEmpty()) return p;
                }
            }
        } catch (Exception ignored) {}
        return "ABC1D23";
    }

    public static boolean hasSyncedPlateFromTripComputer() {
        try {
            File f = new File(Environment.getExternalStorageDirectory(), "RegisCar/veiculo.json");
            if (f.exists() && f.length() > 5) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONObject obj = new JSONObject(sb.toString());
                return !obj.optString("plate", "").trim().isEmpty();
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Renders ONLY the rectangular plate graphic (for big preview inside RegisCar 360 UI).
     */
    public static Bitmap renderPlateBanner(String rawPlate, String citySubtitle, int style, int widthPx, int heightPx) {
        String plate = normalizePlate(rawPlate, style);
        Bitmap bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        drawPlateIntoRect(c, new RectF(0, 0, widthPx, heightPx), plate, citySubtitle, style);
        return bmp;
    }

    /**
     * Renders the exact square UV texture expected by com.ivicar.avm (plate in top 32.5% band).
     */
    public static Bitmap renderAvmUvTexture(String rawPlate, String citySubtitle, int style) {
        String plate = normalizePlate(rawPlate, style);
        int size = 284; // 2x crisp resolution of original 142x142 square UV texture
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        float plateH = size * 0.325f;
        drawPlateIntoRect(c, new RectF(2, 2, size - 2, plateH), plate, citySubtitle, style);
        return bmp;
    }

    private static void drawPlateIntoRect(Canvas c, RectF r, String plate, String citySubtitle, int style) {
        float w = r.width();
        float h = r.height();
        float rad = h * 0.08f;

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Math.max(2f, h * 0.035f));

        if (style == STYLE_MERCOSUL) {
            // Crisp white Mercosul plate
            bg.setColor(Color.WHITE);
            c.drawRoundRect(r, rad, rad, bg);

            // Top Mercosul royal blue header strip
            float bandH = h * 0.27f;
            Paint blue = new Paint(Paint.ANTI_ALIAS_FLAG);
            blue.setColor(Color.parseColor("#003399"));
            c.drawRoundRect(new RectF(r.left, r.top, r.right, r.top + bandH + rad), rad, rad, blue);
            c.drawRect(r.left, r.top + bandH * 0.55f, r.right, r.top + bandH, blue);

            // "BRASIL" centered in blue band
            Paint hdr = new Paint(Paint.ANTI_ALIAS_FLAG);
            hdr.setColor(Color.WHITE);
            hdr.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            hdr.setTextAlign(Paint.Align.CENTER);
            hdr.setTextSize(bandH * 0.68f);
            c.drawText("BRASIL", r.centerX(), r.top + bandH * 0.78f, hdr);

            // "BR" bottom-left mini badge
            Paint br = new Paint(Paint.ANTI_ALIAS_FLAG);
            br.setColor(Color.parseColor("#003399"));
            br.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            br.setTextSize(h * 0.16f);
            c.drawText("BR", r.left + w * 0.035f, r.bottom - h * 0.09f, br);

            // Mini green/yellow Brazil flag top-right
            float fw = w * 0.085f;
            float fh = bandH * 0.58f;
            float fx = r.right - fw - w * 0.035f;
            float fy = r.top + (bandH - fh) * 0.5f;
            Paint green = new Paint(Paint.ANTI_ALIAS_FLAG);
            green.setColor(Color.parseColor("#009C3B"));
            c.drawRect(fx, fy, fx + fw, fy + fh, green);
            Paint yellow = new Paint(Paint.ANTI_ALIAS_FLAG);
            yellow.setColor(Color.parseColor("#FFDF00"));
            c.drawCircle(fx + fw * 0.5f, fy + fh * 0.5f, fh * 0.34f, yellow);

            // Main plate characters
            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setColor(Color.parseColor("#111111"));
            txt.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            txt.setTextAlign(Paint.Align.CENTER);
            float ts = h * 0.60f;
            txt.setTextSize(ts);
            while (txt.measureText(plate) > w * 0.84f && ts > 10f) {
                ts -= 1f;
                txt.setTextSize(ts);
            }
            c.drawText(plate, r.centerX() + w * 0.02f, r.top + bandH + (h - bandH) * 0.78f, txt);

            border.setColor(Color.parseColor("#003399"));
            c.drawRoundRect(r, rad, rad, border);
        } else {
            // Classic Brazilian gray plate
            bg.setColor(Color.parseColor("#C8CED6"));
            c.drawRoundRect(r, rad, rad, bg);

            String sub = (citySubtitle == null || citySubtitle.trim().isEmpty()) ? "BRASIL" : citySubtitle.trim().toUpperCase(Locale.US);
            Paint hdr = new Paint(Paint.ANTI_ALIAS_FLAG);
            hdr.setColor(Color.parseColor("#2B3038"));
            hdr.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            hdr.setTextAlign(Paint.Align.CENTER);
            hdr.setTextSize(h * 0.16f);
            c.drawText(sub, r.centerX(), r.top + h * 0.24f, hdr);

            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setColor(Color.parseColor("#14171A"));
            txt.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            txt.setTextAlign(Paint.Align.CENTER);
            float ts = h * 0.60f;
            txt.setTextSize(ts);
            while (txt.measureText(plate) > w * 0.88f && ts > 10f) {
                ts -= 1f;
                txt.setTextSize(ts);
            }
            c.drawText(plate, r.centerX(), r.bottom - h * 0.15f, txt);

            border.setColor(Color.parseColor("#3B424D"));
            c.drawRoundRect(r, rad, rad, border);
        }
    }

    private static String normalizePlate(String raw, int style) {
        String clean = raw == null ? "" : raw.toUpperCase(Locale.US).replaceAll("[^A-Z0-9]", "");
        if (clean.isEmpty()) clean = "ABC1D23";
        if (clean.length() > 7) clean = clean.substring(0, 7);
        if (style == STYLE_CLASSIC && clean.length() == 7) {
            return clean.substring(0, 3) + "-" + clean.substring(3);
        }
        return clean;
    }

    public static void saveToAvm360(String rawPlate, String citySubtitle, int style) throws Exception {
        saveSharedPlateConfig(rawPlate, citySubtitle, style);
        File target = getPlateFile();
        File backup = getBackupPlateFile();
        if (target.exists() && !backup.exists()) {
            copyFile(target, backup);
        }
        Bitmap tex = renderAvmUvTexture(rawPlate, citySubtitle, style);
        FileOutputStream fos = new FileOutputStream(target);
        try {
            tex.compress(Bitmap.CompressFormat.JPEG, 95, fos);
            fos.flush();
        } finally {
            try { fos.close(); } catch (Exception ignored) {}
            tex.recycle();
        }
    }

    public static boolean restoreOriginalPlate() {
        File backup = getBackupPlateFile();
        File target = getPlateFile();
        if (!backup.exists()) return false;
        try {
            copyFile(backup, target);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        FileInputStream fis = new FileInputStream(src);
        FileOutputStream fos = new FileOutputStream(dst);
        byte[] buf = new byte[16384];
        int r;
        try {
            while ((r = fis.read(buf)) != -1) fos.write(buf, 0, r);
            fos.flush();
        } finally {
            try { fis.close(); } catch (Exception ignored) {}
            try { fos.close(); } catch (Exception ignored) {}
        }
    }
}
