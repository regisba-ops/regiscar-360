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
 * Discovers all 360 DVR recordings (.mp4/.ts) and snapshots (.jpg/.png) across:
 *  - Internal SDCard (/sdcard/RegisCar/DVR/dvr-full, dvr-front, dvr-rear, dvr-left, dvr-right)
 *  - Up to 2 mounted USB pendrives (<usb>/RegisCar/DVR/dvr-full, dvr-front, ..., and ivicar/video)
 *  - Protected evidence files (/sdcard/RegisCar/360_evidencias) + KEEP ("Manter") lock registry
 */
public class DvrScanner {

    public static class MediaEntry {
        public final String id;
        public final File file;
        public final String name;
        public final String dateFolder; // e.g. "2026-12-30"
        public final String timeLabel;  // e.g. "14:22:10"
        public final long sizeBytes;
        public final long lastModified;
        public final boolean isVideo;
        public final boolean isProtected; // true when marked MANTER / protected evidence
        public final String sourceTag;    // "SDCard", "USB 1", "USB 2", "Evidência"
        public final String folderTag;    // "dvr-full", "dvr-front", "dvr-rear", "dvr-left", "dvr-right", "ivicar", "evidencia"

        public MediaEntry(File file, String dateFolder, String timeLabel, boolean isVideo,
                          boolean isProtected, String sourceTag, String folderTag) {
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
            this.folderTag = folderTag == null ? "dvr-full" : folderTag;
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
        Set<String> keepPaths = DvrConfig.loadKeepPaths();

        File sd = Environment.getExternalStorageDirectory();
        // 1. Protected evidences directory
        scanDir(getEvidenceDir(), seenPaths, keepPaths, res, true, "Evidência", "evidencia");

        // 2. REGISCAR 360 organized DVR folders on Internal SDCard (dvr-full, dvr-front, dvr-rear, dvr-left, dvr-right)
        for (String mode : DvrConfig.ALL_MODES) {
            scanDir(new File(sd, "RegisCar/DVR/" + mode), seenPaths, keepPaths, res, false, "SDCard", mode);
        }

        // Legacy internal folders
        scanDir(new File(sd, "ivicar/video"), seenPaths, keepPaths, res, false, "SDCard", "ivicar");
        scanDir(new File(sd, "Video"), seenPaths, keepPaths, res, false, "SDCard", "dvr-full");
        scanDir(new File(sd, "RegisCar/videos"), seenPaths, keepPaths, res, false, "SDCard", "dvr-full");
        scanDir(new File(sd, "ivicar/picture"), seenPaths, keepPaths, res, false, "SDCard", "fotos");

        // 3. All mounted USB pendrives (USB 1, USB 2...) — both RegisCar/DVR/* AND ivicar/video!
        List<File> usbVolumes = DvrConfig.findMountedUsbVolumes();
        for (int i = 0; i < usbVolumes.size(); i++) {
            File usb = usbVolumes.get(i);
            String uTag = "USB " + (i + 1);
            for (String mode : DvrConfig.ALL_MODES) {
                scanDir(new File(usb, "RegisCar/DVR/" + mode), seenPaths, keepPaths, res, false, uTag, mode);
            }
            scanDir(new File(usb, "ivicar/video"), seenPaths, keepPaths, res, false, uTag, "ivicar");
            scanDir(new File(usb, "ivicar/picture"), seenPaths, keepPaths, res, false, uTag, "fotos");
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

    private static void scanDir(File dir, Set<String> seen, Set<String> keepPaths, ScanResult out,
                                boolean forceProtected, String sourceTag, String folderTag) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                scanDir(f, seen, keepPaths, out, forceProtected, sourceTag, folderTag);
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

            boolean kept = forceProtected
                    || keepPaths.contains(f.getAbsolutePath())
                    || new File(f.getAbsolutePath() + ".keep").exists();

            String dateLabel = extractDateLabel(f);
            String timeLabel = extractTimeLabel(f);
            MediaEntry entry = new MediaEntry(f, dateLabel, timeLabel, isVid, kept, sourceTag, folderTag);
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
        // Match yyyyMMdd anywhere in name (e.g. dvr-full_20261230_142210.mp4)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{4})(\\d{2})(\\d{2})").matcher(fn);
        if (m.find()) {
            return m.group(1) + "-" + m.group(2) + "-" + m.group(3);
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
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d{8}_(\\d{2})(\\d{2})(\\d{2})").matcher(base);
        if (m.find()) {
            return m.group(1) + ":" + m.group(2) + ":" + m.group(3);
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
