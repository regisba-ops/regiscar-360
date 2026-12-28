package com.regiscar.cam360;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class UpdateManager {
    public static final String GITHUB_OWNER = "regisba-ops";
    public static final String GITHUB_REPO = "regiscar-360";

    public static class ReleaseInfo {
        public String tagName = "";
        public String title = "";
        public String notes = "";
        public String publishedAt = "";
        public String apkName = "";
        public String apkDownloadUrl = "";
        public long apkSizeBytes = 0;
        public int compareToCurrent = 0;
    }

    public interface DownloadProgress {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
    }

    private final Context ctx;

    public UpdateManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public String getInstalledVersionName() {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0.0";
        } catch (Exception e) {
            return "1.0.0";
        }
    }

    public List<ReleaseInfo> fetchReleases() {
        List<ReleaseInfo> list = new ArrayList<ReleaseInfo>();
        String currentVer = getInstalledVersionName();
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO + "/releases?per_page=15");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "RegisCar360/" + currentVer);
            if (conn.getResponseCode() != 200) return list;

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();

            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o.optBoolean("draft", false)) continue;
                ReleaseInfo r = new ReleaseInfo();
                r.tagName = o.optString("tag_name", "");
                r.title = o.optString("name", r.tagName);
                r.notes = o.optString("body", "");
                r.publishedAt = o.optString("published_at", "");
                if (r.publishedAt.length() >= 10) r.publishedAt = r.publishedAt.substring(0, 10);

                JSONArray assets = o.optJSONArray("assets");
                if (assets != null) {
                    for (int j = 0; j < assets.length(); j++) {
                        JSONObject a = assets.getJSONObject(j);
                        String nm = a.optString("name", "");
                        if (nm.toLowerCase(Locale.US).endsWith(".apk")) {
                            r.apkName = nm;
                            r.apkDownloadUrl = a.optString("browser_download_url", "");
                            r.apkSizeBytes = a.optLong("size", 0);
                            break;
                        }
                    }
                }
                if (!TextUtils.isEmpty(r.apkDownloadUrl)) {
                    r.compareToCurrent = compareSemver(r.tagName, currentVer);
                    list.add(r);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return list;
    }

    public File downloadApk(ReleaseInfo rel, DownloadProgress cb) {
        if (rel == null || TextUtils.isEmpty(rel.apkDownloadUrl)) return null;
        HttpURLConnection conn = null;
        try {
            File dir = new File(ctx.getCacheDir(), "updates");
            if (!dir.exists()) dir.mkdirs();
            String safeName = TextUtils.isEmpty(rel.apkName) ? ("regiscar_360_" + rel.tagName + ".apk") : rel.apkName;
            File out = new File(dir, safeName);

            URL url = new URL(rel.apkDownloadUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "RegisCar360-OTA");
            if (conn.getResponseCode() != 200) return null;

            long total = conn.getContentLength();
            if (total <= 0) total = rel.apkSizeBytes;

            InputStream is = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            long done = 0;
            int r;
            int lastPct = -1;
            while ((r = is.read(buf)) != -1) {
                fos.write(buf, 0, r);
                done += r;
                if (cb != null && total > 0) {
                    int pct = (int) Math.min(100, (done * 100L) / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        cb.onProgress(pct, done, total);
                    }
                }
            }
            fos.flush();
            fos.close();
            is.close();
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public void launchInstaller(File apkFile) {
        if (apkFile == null || !apkFile.exists()) return;
        Uri uri = (Build.VERSION.SDK_INT >= 24)
                ? ApkContentProvider.getUriForFile(apkFile)
                : Uri.fromFile(apkFile);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ctx.startActivity(i);
    }

    public static int compareSemver(String a, String b) {
        int[] pa = parseVer(a);
        int[] pb = parseVer(b);
        for (int i = 0; i < 3; i++) {
            if (pa[i] != pb[i]) return Integer.compare(pa[i], pb[i]);
        }
        return 0;
    }

    private static int[] parseVer(String s) {
        int[] out = new int[]{0, 0, 0};
        if (s == null) return out;
        String clean = s.trim();
        if (clean.startsWith("v") || clean.startsWith("V")) clean = clean.substring(1);
        int dash = clean.indexOf('-');
        if (dash >= 0) clean = clean.substring(0, dash);
        String[] parts = clean.split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try { out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
        }
        return out;
    }
}
