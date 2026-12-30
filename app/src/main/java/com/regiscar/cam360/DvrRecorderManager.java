package com.regiscar.cam360;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real-time H.264 MP4 Dashcam / DVR Recorder for RegisCar 360 (v2.3.0).
 *
 * Capabilities:
 *  - Encodes clean H.264 MP4 clips using Android MediaCodec (Surface input) + MediaMuxer (zero external deps!)
 *  - Supports 5 organized recording modes saved in separate folders:
 *      * dvr-full  -> 4 cameras arranged 2-on-top (Front | Rear) + 2-on-bottom (Left | Right)
 *      * dvr-front -> Front camera only (cropped/full-frame)
 *      * dvr-rear  -> Rear camera only
 *      * dvr-left  -> Left camera only
 *      * dvr-right -> Right camera only
 *  - Burns crisp automotive OSD watermark (REGISCAR DVR, camera badge, date/time, REC dot) onto every frame
 *  - Auto-rotates segments every 1/3/5 min & runs DvrConfig.enforceRetentionAndSpaceQuota() (10% loop recycling,
 *    strictly preserving files marked KEEP / "Manter"!)
 *  - Instant 1-tap "Protect Current Clip" (SOS lock) marks the active recording as KEEP immediately!
 */
public class DvrRecorderManager {

    public interface FrameProvider {
        /**
         * Supplies a fresh source bitmap representing the live camera feed:
         * - 2x2 grid or 1x4 vertical stack or single camera snapshot (may be null if camera idle -> recorder draws live HUD fallback).
         */
        Bitmap grabLatestCameraBitmap();
        boolean isSourceVertical1x4();
    }

    public interface Listener {
        void onDvrStateChanged(boolean recording, String statusText, File currentFile, long elapsedSec);
        void onSegmentSaved(File savedFile, DvrConfig.CleanupReport cleanupReport);
    }

    private static final int OUT_W = 1280;
    private static final int OUT_H = 720;
    private static final int FPS = 12;
    private static final int BITRATE = 3_200_000;

    private final Context ctx;
    private final DvrConfig config;
    private final FrameProvider frameProvider;
    private final Listener listener;

    private final AtomicBoolean recording = new AtomicBoolean(false);
    private volatile boolean protectCurrentClip = false;
    private volatile File activeFile = null;
    private volatile long recordStartMs = 0L;
    private Thread workerThread;

    public DvrRecorderManager(Context ctx, DvrConfig config, FrameProvider frameProvider, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.config = config;
        this.frameProvider = frameProvider;
        this.listener = listener;
    }

    public boolean isRecording() {
        return recording.get();
    }

    public File getActiveFile() {
        return activeFile;
    }

    public boolean isCurrentClipProtected() {
        return protectCurrentClip;
    }

    public void protectActiveClipNow() {
        protectCurrentClip = true;
        File f = activeFile;
        if (f != null) {
            DvrConfig.setFileKept(f, true);
        }
    }

    public synchronized boolean startRecording() {
        if (recording.get()) return true;
        recording.set(true);
        protectCurrentClip = false;
        recordStartMs = System.currentTimeMillis();

        workerThread = new Thread(new Runnable() {
            @Override public void run() {
                runRecordingLoop();
            }
        }, "RegisCar-DVR-Encoder");
        workerThread.start();
        return true;
    }

    public synchronized void stopRecording() {
        if (!recording.getAndSet(false)) return;
        if (workerThread != null) {
            try { workerThread.join(2500); } catch (InterruptedException ignored) {}
            workerThread = null;
        }
        notifyState(false, "DVR parado", null, 0);
    }

    private void runRecordingLoop() {
        final Paint osdBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        osdBg.setColor(Color.argb(175, 8, 14, 22));
        final Paint osdTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        osdTxt.setColor(Color.WHITE);
        osdTxt.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        osdTxt.setTextSize(22f);
        final Paint recDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        recDot.setColor(Color.parseColor("#FF3B30"));
        final Paint gridLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        gridLine.setColor(Color.parseColor("#00D4FF"));
        gridLine.setStrokeWidth(3f);
        final Paint camTagPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        camTagPaint.setColor(Color.parseColor("#00D4FF"));
        camTagPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        camTagPaint.setTextSize(20f);
        final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        SimpleDateFormat fileFmt = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        SimpleDateFormat osdFmt = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US);

        while (recording.get()) {
            // 1. Run retention + 10% free space loop cleanup before starting every new clip!
            DvrConfig.CleanupReport cleanup = config.enforceRetentionAndSpaceQuota();
            String mode = config.getRecordMode();
            int segSec = Math.max(30, config.getSegmentMinutes() * 60);
            File outDir = config.resolveOutputFolder(mode);
            if (!outDir.exists()) outDir.mkdirs();

            String stamp = fileFmt.format(new Date());
            File outFile = new File(outDir, mode + "_" + stamp + ".mp4");
            activeFile = outFile;
            protectCurrentClip = false;

            MediaCodec encoder = null;
            MediaMuxer muxer = null;
            Surface inputSurface = null;
            boolean muxerStarted = false;
            int videoTrackIdx = -1;

            try {
                MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, OUT_W, OUT_H);
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                format.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);

                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                inputSurface = encoder.createInputSurface();
                encoder.start();

                muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                MediaCodec.BufferInfo bufInfo = new MediaCodec.BufferInfo();

                long segStartMs = System.currentTimeMillis();
                long frameIntervalMs = 1000L / FPS;
                long frameIndex = 0;

                notifyState(true, "● GRAVANDO " + DvrConfig.getModeShortBadge(mode) + " (" + outFile.getName() + ")",
                        outFile, (System.currentTimeMillis() - recordStartMs) / 1000L);

                while (recording.get()) {
                    long loopStart = System.currentTimeMillis();
                    long segElapsedSec = (loopStart - segStartMs) / 1000L;
                    if (segElapsedSec >= segSec) break;

                    // Draw frame onto MediaCodec input surface
                    Canvas canvas = inputSurface.lockCanvas(null);
                    try {
                        drawComposedFrame(canvas, mode, osdFmt.format(new Date()),
                                frameIndex, osdBg, osdTxt, recDot, gridLine, camTagPaint, bmpPaint);
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas);
                    }
                    frameIndex++;

                    // Drain encoded H.264 packets into MP4 muxer
                    int outIdx = encoder.dequeueOutputBuffer(bufInfo, 15000);
                    while (outIdx >= 0 || outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            if (!muxerStarted) {
                                videoTrackIdx = muxer.addTrack(encoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                        } else if (outIdx >= 0) {
                            ByteBuffer encoded = encoder.getOutputBuffer(outIdx);
                            if (encoded != null && muxerStarted && (bufInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufInfo.size > 0) {
                                encoded.position(bufInfo.offset);
                                encoded.limit(bufInfo.offset + bufInfo.size);
                                muxer.writeSampleData(videoTrackIdx, encoded, bufInfo);
                            }
                            encoder.releaseOutputBuffer(outIdx, false);
                        }
                        outIdx = encoder.dequeueOutputBuffer(bufInfo, 0);
                    }

                    if (frameIndex % FPS == 0) {
                        long totalElapsed = (System.currentTimeMillis() - recordStartMs) / 1000L;
                        String lockBadge = protectCurrentClip ? " 🔒MANTER" : "";
                        notifyState(true,
                                "● REC " + DvrConfig.getModeShortBadge(mode) + lockBadge + " • " + fmtDuration(totalElapsed),
                                outFile, totalElapsed);
                    }

                    long spent = System.currentTimeMillis() - loopStart;
                    if (spent < frameIntervalMs) {
                        try { Thread.sleep(frameIntervalMs - spent); } catch (InterruptedException ignored) {}
                    }
                }

                // Signal end of stream & flush final frames cleanly
                try { encoder.signalEndOfInputStream(); } catch (Throwable ignored) {}
                long drainDeadline = System.currentTimeMillis() + 900;
                while (System.currentTimeMillis() < drainDeadline) {
                    int outIdx = encoder.dequeueOutputBuffer(bufInfo, 30000);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && !muxerStarted) {
                        videoTrackIdx = muxer.addTrack(encoder.getOutputFormat());
                        muxer.start();
                        muxerStarted = true;
                    } else if (outIdx >= 0) {
                        ByteBuffer encoded = encoder.getOutputBuffer(outIdx);
                        if (encoded != null && muxerStarted && (bufInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufInfo.size > 0) {
                            encoded.position(bufInfo.offset);
                            encoded.limit(bufInfo.offset + bufInfo.size);
                            muxer.writeSampleData(videoTrackIdx, encoded, bufInfo);
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        if ((bufInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                    } else {
                        break;
                    }
                }
            } catch (Throwable err) {
                notifyState(false, "Erro DVR: " + err.getMessage(), null, 0);
                recording.set(false);
            } finally {
                try { if (encoder != null) { encoder.stop(); encoder.release(); } } catch (Throwable ignored) {}
                try { if (inputSurface != null) inputSurface.release(); } catch (Throwable ignored) {}
                try { if (muxer != null) { if (muxerStarted) muxer.stop(); muxer.release(); } } catch (Throwable ignored) {}
            }

            if (outFile.exists() && outFile.length() > 4096) {
                if (protectCurrentClip) {
                    DvrConfig.setFileKept(outFile, true);
                }
                if (listener != null) listener.onSegmentSaved(outFile, cleanup);
            } else {
                try { outFile.delete(); } catch (Throwable ignored) {}
            }
        }
        activeFile = null;
    }

    private void drawComposedFrame(Canvas c, String mode, String dateTimeStr, long frameIdx,
                                   Paint osdBg, Paint osdTxt, Paint recDot, Paint gridLine,
                                   Paint camTagPaint, Paint bmpPaint) {
        c.drawColor(Color.parseColor("#0A0E14"));
        Bitmap src = null;
        boolean vert1x4 = false;
        try {
            if (frameProvider != null) {
                src = frameProvider.grabLatestCameraBitmap();
                vert1x4 = frameProvider.isSourceVertical1x4();
            }
        } catch (Throwable ignored) {}

        int halfW = OUT_W / 2;
        int halfH = OUT_H / 2;

        if (DvrConfig.MODE_FULL_2X2.equals(mode)) {
            // 2 on top (Front | Rear) + 2 on bottom (Left | Right)
            Rect dstTL = new Rect(0, 0, halfW, halfH);
            Rect dstTR = new Rect(halfW, 0, OUT_W, halfH);
            Rect dstBL = new Rect(0, halfH, halfW, OUT_H);
            Rect dstBR = new Rect(halfW, halfH, OUT_W, OUT_H);

            if (src != null && !src.isRecycled()) {
                int sw = src.getWidth(), sh = src.getHeight();
                if (vert1x4 || sh >= sw * 2) {
                    // K4811 1x4 vertical stack -> recompose cleanly into 2x2 grid!
                    int qh = sh / 4;
                    c.drawBitmap(src, new Rect(0, 0, sw, qh), dstTL, bmpPaint);
                    c.drawBitmap(src, new Rect(0, qh, sw, qh * 2), dstTR, bmpPaint);
                    c.drawBitmap(src, new Rect(0, qh * 2, sw, qh * 3), dstBL, bmpPaint);
                    c.drawBitmap(src, new Rect(0, qh * 3, sw, sh), dstBR, bmpPaint);
                } else {
                    // Already 2x2 or single frame -> draw full 2x2
                    c.drawBitmap(src, new Rect(0, 0, sw, sh), new Rect(0, 0, OUT_W, OUT_H), bmpPaint);
                }
            }
            // Crisp cyan divider lines + quadrant labels
            c.drawLine(halfW, 0, halfW, OUT_H, gridLine);
            c.drawLine(0, halfH, OUT_W, halfH, gridLine);
            drawQuadLabel(c, "FRENTE", 14, 62, osdBg, camTagPaint);
            drawQuadLabel(c, "TRASEIRA", halfW + 14, 62, osdBg, camTagPaint);
            drawQuadLabel(c, "ESQUERDA", 14, halfH + 34, osdBg, camTagPaint);
            drawQuadLabel(c, "DIREITA", halfW + 14, halfH + 34, osdBg, camTagPaint);
        } else {
            // Single camera full-screen crop from 1x4 or 2x2 source
            int camIdx = 0; // 0=front, 1=rear, 2=left, 3=right
            String camName = "CÂMERA FRONTAL";
            if (DvrConfig.MODE_REAR.equals(mode)) { camIdx = 1; camName = "CÂMERA TRASEIRA"; }
            else if (DvrConfig.MODE_LEFT.equals(mode)) { camIdx = 2; camName = "CÂMERA ESQUERDA"; }
            else if (DvrConfig.MODE_RIGHT.equals(mode)) { camIdx = 3; camName = "CÂMERA DIREITA"; }

            if (src != null && !src.isRecycled()) {
                int sw = src.getWidth(), sh = src.getHeight();
                Rect crop;
                if (vert1x4 || sh >= sw * 2) {
                    int qh = sh / 4;
                    crop = new Rect(0, camIdx * qh, sw, (camIdx + 1) * qh);
                } else if (sw >= 1600 && sh >= 900) {
                    int cw = sw / 2, ch = sh / 2;
                    int gx = (camIdx == 1 || camIdx == 3) ? cw : 0;
                    int gy = (camIdx >= 2) ? ch : 0;
                    crop = new Rect(gx, gy, gx + cw, gy + ch);
                } else {
                    crop = new Rect(0, 0, sw, sh);
                }
                c.drawBitmap(src, crop, new Rect(0, 0, OUT_W, OUT_H), bmpPaint);
            }
            drawQuadLabel(c, camName, 16, OUT_H - 18, osdBg, camTagPaint);
        }

        if (src != null && !src.isRecycled()) {
            try { src.recycle(); } catch (Throwable ignored) {}
        }

        // Top OSD strip: Blinking REC dot + REGISCAR DVR + Folder + Date/Time + Keep lock
        c.drawRect(0, 0, OUT_W, 44, osdBg);
        if ((frameIdx / 6) % 2 == 0) {
            c.drawCircle(24, 22, 8, recDot);
        }
        String hdr = "REC  REGISCAR 360 DVR  •  " + DvrConfig.getModeShortBadge(mode).toUpperCase(Locale.US)
                + (protectCurrentClip ? "  [MANTER]" : "");
        c.drawText(hdr, 44, 30, osdTxt);
        float timeW = osdTxt.measureText(dateTimeStr);
        c.drawText(dateTimeStr, OUT_W - timeW - 18, 30, osdTxt);
    }

    private void drawQuadLabel(Canvas c, String label, float x, float y, Paint bg, Paint txt) {
        float tw = txt.measureText(label);
        c.drawRoundRect(new RectF(x - 6, y - 22, x + tw + 10, y + 6), 6, 6, bg);
        c.drawText(label, x + 2, y - 2, txt);
    }

    private void notifyState(boolean isRec, String status, File file, long elapsedSec) {
        if (listener != null) {
            listener.onDvrStateChanged(isRec, status, file, elapsedSec);
        }
    }

    public static String fmtDuration(long sec) {
        long m = sec / 60;
        long s = sec % 60;
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
}
