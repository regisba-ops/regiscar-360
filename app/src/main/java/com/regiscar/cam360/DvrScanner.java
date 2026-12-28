package com.regiscar.cam360;

import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Discovers all 360 DVR recordings (.ts/.mp4) and snapshots (.jpg/.png) across USB drives
 * (/storage/udisk/ivicar/video, /storage/udiskh/ivicar/video, etc.) and internal storage,
 * plus protected evidence files in /sdcard/RegisCar/360_evidencias/.
 */
public class DvrScanner {

    public static class MediaEntry {
        public final String id;
        public final File file;
        public final String name;
        public final String dateFolder; // e.g. "2026-12-26"
        public final String timeLabel;  // e.g. "08:14:19"
        public final long sizeBytes;
        public final long lastModified;
        public final boolean isVideo;
        public final boolean isProtected;
        public final String sourceTag;  // "USB", "Interno", "Evidência"

        public MediaEntry(File file, String dateFolder, String timeLabel, boolean isVideo, boolean isProtected, String sourceTag) {
            this.file = file;
            this.id = Integer.toHexString(file.getAbsolutePath().hashCode());
            this.name = file.getName();
            this.dateFolder = dateFolder;
            this.timeLabel = timeLabel;
            this.sizeBytes = file.length();
            this.lastModified = file.lastModified();
            this.isVideo = isVideo;
            this.isProtected = isProtected;
            this.sourceTag = sourceTag;
        }

        public String getSizeDisplay() {
            if (sizeBytes >= 1024L * 1024L) {
                return String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0));
            }
            return Math.max(1, sizeBytes / 1024L) + " KB";
        }
    }

    public static class ScanResult {
        public final List<MediaEntry> videos = new ArrayList<MediaEntry>();
        public final List<MediaEntry> photos = new ArrayList<MediaEntry>();
        public final List<String> videoDates = new ArrayList<String>();
        public long totalVideoBytes = 0;
        public int protectedCount = 0;
    }

    public static File getEvidenceDir() {
        File dir = new File(Environment.getExternalStorageDirectory(), "RegisCar/360_evidencias");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static ScanResult scanAll() {
        ScanResult res = new ScanResult();
        Set<String> seenPaths = new HashSet<String>();
        List<File> videoRoots = new ArrayList<File>();
        List<File> photoRoots = new ArrayList<File>();

        File sd = Environment.getExternalStorageDirectory();
        // Protected evidences directory
        File evDir = getEvidenceDir();
        scanDir(evDir, seenPaths, res, true, "Evidência");

        // Internal ivicar folders
        videoRoots.add(new File(sd, "ivicar/video"));
        videoRoots.add(new File(sd, "Video"));
        videoRoots.add(new File(sd, "RegisCar/videos"));
        photoRoots.add(new File(sd, "ivicar/picture"));

        // Scan all mounted USB / SD volumes under /storage and /mnt/media_rw
        String[] mountBases = new String[]{"/storage", "/mnt/media_rw"};
        for (String base : mountBases) {
            File bDir = new File(base);
            File[] kids = bDir.listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                String n = k.getName().toLowerCase(Locale.US);
                if (n.equals("emulated") || n.equals("self") || n.equals("sdcard") || n.equals("user") || n.equals("pass_through")) {
                    continue;
                }
                if (k.isDirectory() && k.canRead()) {
                    videoRoots.add(new File(k, "ivicar/video"));
                    photoRoots.add(new File(k, "ivicar/picture"));
                }
            }
        }

        for (File vr : videoRoots) {
            String tag = vr.getAbsolutePath().contains("udisk") || vr.getAbsolutePath().contains("media_rw") ? "USB" : "Interno";
            scanDir(vr, seenPaths, res, false, tag);
        }
        for (File pr : photoRoots) {
            String tag = pr.getAbsolutePath().contains("udisk") || pr.getAbsolutePath().contains("media_rw") ? "USB" : "Interno";
            scanDir(pr, seenPaths, res, false, tag);
        }

        Comparator<MediaEntry> newestFirst = new Comparator<MediaEntry>() {
            @Override
            public int compare(MediaEntry a, MediaEntry b) {
                int c = b.dateFolder.compareTo(a.dateFolder);
                if (c != 0) return c;
                c = b.timeLabel.compareTo(a.timeLabel);
                if (c != 0) return c;
                return Long.compare(b.lastModified, a.lastModified);
            }
        };
        Collections.sort(res.videos, newestFirst);
        Collections.sort(res.photos, newestFirst);

        LinkedHashSet<String> dateSet = new LinkedHashSet<String>();
        for (MediaEntry v : res.videos) {
            res.totalVideoBytes += v.sizeBytes;
            if (v.isProtected) res.protectedCount++;
            dateSet.add(v.dateFolder);
        }
        res.videoDates.addAll(dateSet);
        return res;
    }

    private static void scanDir(File dir, Set<String> seen, ScanResult out, boolean isProtected, String sourceTag) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                scanDir(f, seen, out, isProtected, sourceTag);
                continue;
            }
            if (f.length() < 1024) continue;
            String canonical;
            try { canonical = f.getCanonicalPath(); } catch (Exception e) { canonical = f.getAbsolutePath(); }
            if (seen.contains(canonical)) continue;
            seen.add(canonical);

            String low = f.getName().toLowerCase(Locale.US);
            boolean isVid = low.endsWith(".ts") || low.endsWith(".mp4") || low.endsWith(".mkv") || low.endsWith(".mov");
            boolean isPic = low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png");
            if (!isVid && !isPic) continue;

            String dateLabel = extractDateLabel(f);
            String timeLabel = extractTimeLabel(f);
            MediaEntry entry = new MediaEntry(f, dateLabel, timeLabel, isVid, isProtected, sourceTag);
            if (isVid) out.videos.add(entry);
            else out.photos.add(entry);
        }
    }

    private static String extractDateLabel(File f) {
        File parent = f.getParentFile();
        if (parent != null) {
            String pn = parent.getName();
            if (pn.matches("\\d{8}")) {
                return pn.substring(0, 4) + "-" + pn.substring(4, 6) + "-" + pn.substring(6, 8);
            }
        }
        String fn = f.getName();
        if (fn.length() >= 10 && fn.substring(0, 8).matches("\\d{8}")) {
            return fn.substring(0, 4) + "-" + fn.substring(4, 6) + "-" + fn.substring(6, 8);
        }
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(f.lastModified()));
    }

    private static String extractTimeLabel(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        if (base.matches("\\d{2}-\\d{2}-\\d{2}")) {
            return base.replace('-', ':');
        }
        if (base.length() >= 15 && base.substring(0, 15).matches("\\d{8}_\\d{6}")) {
            return base.substring(9, 11) + ":" + base.substring(11, 13) + ":" + base.substring(13, 15);
        }
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(f.lastModified()));
    }

    public static File copyToEvidence(MediaEntry entry) throws Exception {
        File evDir = getEvidenceDir();
        String cleanDate = entry.dateFolder.replace("-", "");
        String targetName = cleanDate + "_" + entry.name;
        File dst = new File(evDir, targetName);
        if (dst.exists() && dst.length() == entry.sizeBytes) {
            return dst;
        }
        FileInputStream fis = new FileInputStream(entry.file);
        FileOutputStream fos = new FileOutputStream(dst);
        byte[] buf = new byte[65536];
        int r;
        try {
            while ((r = fis.read(buf)) != -1) {
                fos.write(buf, 0, r);
            }
            fos.flush();
        } finally {
            try { fis.close(); } catch (Exception ignored) {}
            try { fos.close(); } catch (Exception ignored) {}
        }
        return dst;
    }
}
