package com.regiscar.cam360;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.StatFs;
import android.text.TextUtils;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Persistent configuration, storage volume discovery (SDCard + USB 1 + USB 2),
 * folder organization (dvr-full / dvr-front / dvr-rear / dvr-left / dvr-right),
 * retention time policy, 10% low-space loop cleanup, and KEEP ("Manter") lock registry
 * for RegisCar 360 DVR Dashcam (v2.3.0).
 */
public class DvrConfig {
    private static final String PREFS = "regiscar_360_dvr_cfg";

    public static final String MODE_FULL_2X2 = "dvr-full";
    public static final String MODE_FRONT    = "dvr-front";
    public static final String MODE_REAR     = "dvr-rear";
    public static final String MODE_LEFT     = "dvr-left";
    public static final String MODE_RIGHT    = "dvr-right";

    public static final String[] ALL_MODES = new String[]{
            MODE_FULL_2X2, MODE_FRONT, MODE_REAR, MODE_LEFT, MODE_RIGHT
    };

    public static final String STORAGE_INTERNAL = "internal";
    public static final String STORAGE_USB1     = "usb1";
    public static final String STORAGE_USB2     = "usb2";

    public static class StorageOption {
        public final String slotId;     // internal, usb1, usb2
        public final String label;      // e.g. "Memória Interna (SDCard)", "Pendrive USB 1 (udisk)"
        public final File rootDir;
        public final boolean available;
        public final long totalBytes;
        public final long freeBytes;

        public StorageOption(String slotId, String label, File rootDir, boolean available, long totalBytes, long freeBytes) {
            this.slotId = slotId;
            this.label = label;
            this.rootDir = rootDir;
            this.available = available;
            this.totalBytes = totalBytes;
            this.freeBytes = freeBytes;
        }

        public int getFreePercent() {
            if (totalBytes <= 0) return 0;
            return (int) Math.round((freeBytes * 100.0) / totalBytes);
        }

        public String getSpaceSummary() {
            if (!available || totalBytes <= 0) return "Não conectado";
            return String.format(Locale.US, "Livre: %.1f GB / %.1f GB (%d%%)",
                    freeBytes / (1024.0 * 1024.0 * 1024.0),
                    totalBytes / (1024.0 * 1024.0 * 1024.0),
                    getFreePercent());
        }
    }

    private final SharedPreferences prefs;

    public DvrConfig(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- STORAGE UNIT (SDCARD / USB 1 / USB 2) ----
    public String getStorageSlot() {
        return prefs.getString("storage_slot", STORAGE_INTERNAL);
    }

    public void setStorageSlot(String slot) {
        prefs.edit().putString("storage_slot", slot == null ? STORAGE_INTERNAL : slot).apply();
    }

    // ---- RECORDING CAMERA MODE (4 CAMS 2x2 vs SINGLE CAM) ----
    public String getRecordMode() {
        return prefs.getString("record_mode", MODE_FULL_2X2);
    }

    public void setRecordMode(String mode) {
        prefs.edit().putString("record_mode", mode == null ? MODE_FULL_2X2 : mode).apply();
    }

    public static String getModeDisplayLabel(String mode) {
        if (MODE_FRONT.equals(mode)) return "⬆ Frontal (dvr-front)";
        if (MODE_REAR.equals(mode))  return "⬇ Traseira (dvr-rear)";
        if (MODE_LEFT.equals(mode))  return "⬅ Esquerda (dvr-left)";
        if (MODE_RIGHT.equals(mode)) return "➡ Direita (dvr-right)";
        return "🌐 4 Câmeras 2×2 (dvr-full)";
    }

    public static String getModeShortBadge(String mode) {
        if (MODE_FRONT.equals(mode)) return "dvr-front";
        if (MODE_REAR.equals(mode))  return "dvr-rear";
        if (MODE_LEFT.equals(mode))  return "dvr-left";
        if (MODE_RIGHT.equals(mode)) return "dvr-right";
        return "dvr-full";
    }

    // ---- SEGMENT DURATION (MINUTES: 1, 3, 5) ----
    public int getSegmentMinutes() {
        return prefs.getInt("segment_minutes", 3);
    }

    public void setSegmentMinutes(int mins) {
        prefs.edit().putInt("segment_minutes", Math.max(1, Math.min(10, mins))).apply();
    }

    // ---- RETENTION PERIOD (HOURS: 24, 72, 168=7d, 360=15d, 720=30d, 0=unlimited) ----
    public int getRetentionHours() {
        return prefs.getInt("retention_hours", 168); // default 7 days
    }

    public void setRetentionHours(int hours) {
        prefs.edit().putInt("retention_hours", Math.max(0, hours)).apply();
    }

    public static String getRetentionLabel(int hours) {
        if (hours <= 0) return "Sem limite de dias";
        if (hours <= 24) return "24 horas";
        if (hours <= 72) return "3 dias";
        if (hours <= 168) return "7 dias";
        if (hours <= 360) return "15 dias";
        return "30 dias";
    }

    // ---- LOW-SPACE LOOP THRESHOLD (DEFAULT 10% FREE) ----
    public int getMinFreePercent() {
        return prefs.getInt("min_free_percent", 10);
    }

    public void setMinFreePercent(int pct) {
        prefs.edit().putInt("min_free_percent", Math.max(5, Math.min(30, pct))).apply();
    }

    // ---- AUTO RECORD ON APP OPEN ----
    public boolean isAutoRecordEnabled() {
        return prefs.getBoolean("auto_record_on_start", false);
    }

    public void setAutoRecordEnabled(boolean enabled) {
        prefs.edit().putBoolean("auto_record_on_start", enabled).apply();
    }

    // ---- STORAGE DISCOVERY (SDCARD + UP TO 2 USB PENDRIVES) ----
    public static List<StorageOption> discoverStorageOptions() {
        List<StorageOption> list = new ArrayList<StorageOption>();

        File sd = Environment.getExternalStorageDirectory();
        long[] sdStats = querySpace(sd);
        list.add(new StorageOption(STORAGE_INTERNAL, "📱 Memória Interna (SDCard)",
                sd, sd != null && sd.exists() && sd.canWrite(), sdStats[0], sdStats[1]));

        List<File> usbVolumes = findMountedUsbVolumes();
        if (usbVolumes.size() >= 1) {
            File u1 = usbVolumes.get(0);
            long[] st = querySpace(u1);
            list.add(new StorageOption(STORAGE_USB1, "💾 Pendrive USB 1 (" + u1.getName() + ")",
                    u1, true, st[0], st[1]));
        } else {
            list.add(new StorageOption(STORAGE_USB1, "💾 Pendrive USB 1", null, false, 0, 0));
        }

        if (usbVolumes.size() >= 2) {
            File u2 = usbVolumes.get(1);
            long[] st = querySpace(u2);
            list.add(new StorageOption(STORAGE_USB2, "💾 Pendrive USB 2 (" + u2.getName() + ")",
                    u2, true, st[0], st[1]));
        } else {
            list.add(new StorageOption(STORAGE_USB2, "💾 Pendrive USB 2", null, false, 0, 0));
        }

        return list;
    }

    public StorageOption resolveActiveStorage() {
        List<StorageOption> opts = discoverStorageOptions();
        String wanted = getStorageSlot();
        for (StorageOption o : opts) {
            if (o.slotId.equals(wanted) && o.available && o.rootDir != null) return o;
        }
        // Fallback to internal SDCard if chosen USB drive is currently unplugged
        return opts.get(0);
    }

    public File resolveOutputFolder(String mode) {
        StorageOption st = resolveActiveStorage();
        File base = st.rootDir != null ? st.rootDir : Environment.getExternalStorageDirectory();
        String folderName = getModeShortBadge(mode);
        File dir = new File(new File(base, "RegisCar/DVR"), folderName);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static List<File> findMountedUsbVolumes() {
        List<File> found = new ArrayList<File>();
        Set<String> seen = new HashSet<String>();
        String[] bases = new String[]{"/storage", "/mnt/media_rw", "/mnt/usb_storage", "/mnt"};
        for (String b : bases) {
            File bd = new File(b);
            File[] kids = bd.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k == null || !k.isDirectory()) continue;
                String n = k.getName().toLowerCase(Locale.US);
                if (n.equals("emulated") || n.equals("self") || n.equals("sdcard") || n.equals("user")
                        || n.equals("pass_through") || n.equals("runtime") || n.equals("obb")
                        || n.equals("asec") || n.equals("secure") || n.equals("shell")
                        || n.equals("media_rw") || n.equals("vendor") || n.equals("appfuse")
                        || n.equals("expand") || n.equals("installer") || n.equals("shm")) {
                    continue;
                }
                if (k.canRead() && k.canWrite()) {
                    long[] sp = querySpace(k);
                    if (sp[0] > 64L * 1024L * 1024L) { // real mounted volume (>64 MB)
                        String key;
                        try { key = k.getCanonicalPath(); } catch (Exception e) { key = k.getAbsolutePath(); }
                        if (!seen.contains(key)) {
                            seen.add(key);
                            found.add(k);
                        }
                    }
                }
            }
        }
        return found;
    }

    public static long[] querySpace(File dir) {
        if (dir == null || !dir.exists()) return new long[]{0, 0};
        try {
            StatFs sf = new StatFs(dir.getAbsolutePath());
            long total = sf.getTotalBytes();
            long avail = sf.getAvailableBytes();
            return new long[]{total, avail};
        } catch (Throwable e) {
            return new long[]{0, 0};
        }
    }

    // =========================================================================
    // KEEP / "MANTER" PROTECTION REGISTRY (NEVER AUTO-DELETED AT 10% OR BY AGE!)
    // =========================================================================
    public static File getKeepRegistryFile() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar/DVR");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "keep_list.json");
    }

    public static synchronized Set<String> loadKeepPaths() {
        Set<String> set = new HashSet<String>();
        try {
            File f = getKeepRegistryFile();
            if (f.exists() && f.length() > 2) {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                JSONArray arr = new JSONArray(sb.toString());
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "");
                    if (!TextUtils.isEmpty(p)) set.add(p);
                }
            }
        } catch (Throwable ignored) {}
        return set;
    }

    private static synchronized void saveKeepPaths(Set<String> set) {
        try {
            JSONArray arr = new JSONArray();
            for (String p : set) arr.put(p);
            FileOutputStream fos = new FileOutputStream(getKeepRegistryFile());
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();
        } catch (Throwable ignored) {}
    }

    public static boolean isFileKept(File f) {
        if (f == null) return false;
        String abs = f.getAbsolutePath();
        if (abs.contains("360_evidencias")) return true;
        if (new File(abs + ".keep").exists()) return true;
        return loadKeepPaths().contains(abs);
    }

    public static synchronized boolean toggleKeepFile(File f) {
        if (f == null) return false;
        boolean nowKept = !isFileKept(f);
        setFileKept(f, nowKept);
        return nowKept;
    }

    public static synchronized void setFileKept(File f, boolean keep) {
        if (f == null) return;
        String abs = f.getAbsolutePath();
        Set<String> set = loadKeepPaths();
        File marker = new File(abs + ".keep");
        if (keep) {
            set.add(abs);
            try { if (!marker.exists()) marker.createNewFile(); } catch (Throwable ignored) {}
        } else {
            set.remove(abs);
            try { if (marker.exists()) marker.delete(); } catch (Throwable ignored) {}
        }
        saveKeepPaths(set);
    }

    // =========================================================================
    // AUTOMATIC RETENTION & 10% FREE SPACE LOOP CLEANUP (SKIPS KEPT FILES!)
    // =========================================================================
    public static class CleanupReport {
        public int deletedByAge = 0;
        public int deletedBySpace = 0;
        public int skippedProtected = 0;
        public int freePercentAfter = 100;
    }

    public CleanupReport enforceRetentionAndSpaceQuota() {
        CleanupReport rep = new CleanupReport();
        StorageOption st = resolveActiveStorage();
        File root = st.rootDir != null ? st.rootDir : Environment.getExternalStorageDirectory();
        File dvrRoot = new File(root, "RegisCar/DVR");
        if (!dvrRoot.exists()) {
            long[] sp = querySpace(root);
            rep.freePercentAfter = sp[0] > 0 ? (int) Math.round((sp[1] * 100.0) / sp[0]) : 100;
            return rep;
        }

        List<File> allMedia = new ArrayList<File>();
        collectDvrMedia(dvrRoot, allMedia);

        // Sort OLDEST first so oldest unprotected recordings are always recycled first!
        java.util.Collections.sort(allMedia, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });

        int retHours = getRetentionHours();
        long cutoffMs = retHours > 0 ? (System.currentTimeMillis() - retHours * 3600L * 1000L) : 0L;

        // 1. Delete files older than configured retention period (preserving KEPT/protected files)
        List<File> remaining = new ArrayList<File>();
        for (File f : allMedia) {
            if (isFileKept(f)) {
                rep.skippedProtected++;
                continue;
            }
            if (cutoffMs > 0 && f.lastModified() < cutoffMs) {
                if (f.delete()) rep.deletedByAge++;
                else remaining.add(f);
            } else {
                remaining.add(f);
            }
        }

        // 2. If available storage is at or below minFreePercent (default 10%), delete oldest unprotected files until > minFreePercent!
        int minFreePct = getMinFreePercent();
        long[] sp = querySpace(root);
        int freePct = sp[0] > 0 ? (int) Math.round((sp[1] * 100.0) / sp[0]) : 100;

        int idx = 0;
        while (freePct <= minFreePct && idx < remaining.size()) {
            File oldest = remaining.get(idx++);
            if (oldest.exists() && !isFileKept(oldest)) {
                if (oldest.delete()) {
                    rep.deletedBySpace++;
                    sp = querySpace(root);
                    freePct = sp[0] > 0 ? (int) Math.round((sp[1] * 100.0) / sp[0]) : 100;
                }
            }
        }
        rep.freePercentAfter = freePct;
        return rep;
    }

    private static void collectDvrMedia(File dir, List<File> out) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) {
                collectDvrMedia(f, out);
            } else if (f.isFile()) {
                String n = f.getName().toLowerCase(Locale.US);
                if (n.endsWith(".mp4") || n.endsWith(".ts") || n.endsWith(".jpg") || n.endsWith(".png")) {
                    out.add(f);
                }
            }
        }
    }
}
