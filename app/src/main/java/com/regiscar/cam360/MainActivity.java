package com.regiscar.cam360;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BG = Color.parseColor("#0A0E14");
    private static final int CARD = Color.parseColor("#131A24");
    private static final int STROKE = Color.parseColor("#223044");
    private static final int BTN = Color.parseColor("#1B2433");
    private static final int ACCENT = Color.parseColor("#00D4FF");
    private static final int GREEN = Color.parseColor("#2EE59D");
    private static final int AMBER = Color.parseColor("#FF9500");
    private static final int RED = Color.parseColor("#FF5252");
    private static final int TXT1 = Color.WHITE;
    private static final int TXT2 = Color.parseColor("#8B9BB4");

    private static final int TAB_360 = 0;
    private static final int TAB_CALIB = 1;
    private static final int TAB_DVR = 2;
    private static final int TAB_PHOTOS = 3;
    private static final int TAB_PLATE = 4;
    private static final int TAB_LIVE = 5;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newFixedThreadPool(2);

    private int activeTab = TAB_360;
    private volatile DvrScanner.ScanResult scanResult = new DvrScanner.ScanResult();
    private DvrTransferServer transferServer;
    private UpdateManager updateManager;
    private LiveCameraController liveCam;
    private AvmSharedCameraClient avmBridge;
    private Bitmap lastLiveAvmBitmap = null;
    private StitchConfig stitchConfig;

    // 360 3D Simulator + GPU Image Stitching state (synced with Garage)
    private CarProfileSync.Car3DProfile activeCarProfile;
    private Car3DGlView car3dView;
    private StitchCalibGlView calibGlView;
    private StitchHandlesOverlayView calibOverlayView;
    private SurfaceTexture stitchOesTexture;
    private SurfaceTexture calibOesTexture;
    private Surface stitchDvrSurface;
    private MediaPlayer bgDvrPlayer;
    private TextView tvCalibFeedBadge;
    private LinearLayout calibPanelContainer;
    private int calibSelectedCam = StitchConfig.CAM_FRONT;
    private int calibSelectedCorner = 0;
    private float calibStepSize = 0.05f;
    private TextView[] tvCalibCornerBtns = new TextView[4];
    private TextView tvCalibValX, tvCalibValY, tvCalibValK1, tvCalibActiveHeader, tvCalibMagicPreview;
    private SeekBar sbCalibX, sbCalibY, sbCalibK1;
    private boolean updatingCalibSliders = false;
    private int active360ViewMode = Car3DGlView.VIEW_3D_FRONT;
    private boolean doorsOpen360 = false;
    private boolean transparentChassis360 = false;
    private boolean hazardLights360 = false;
    private boolean calibDrawerOpen = false;
    private LinearLayout dock360Bar;
    private FrameLayout calibDrawerHolder;
    private TextView tv360CarHud;
    private TextView tv360FeedBadge;
    private TextView tv360ReverseBanner;
    private String lastFeedBadgeText = "Conectando câmeras 360°...";
    private boolean lastFeedBadgeLive = false;
    private int selected360CamIdx = 0;
    private boolean autoFallbackTriedAvm = false;
    private boolean inReverseMode = false;
    private boolean openedByReverse = false;
    private int camInUseRetryCount = 0;
    private ReverseGearReceiver reverseReceiver;
    private final Runnable camFastRetryTask = new Runnable() {
        @Override public void run() {
            if (activeTab == TAB_360 && stitchOesTexture != null && stitchConfig != null
                    && (stitchConfig.sourceMode == StitchConfig.SRC_AUTO || stitchConfig.sourceMode == StitchConfig.SRC_CAMERA2)) {
                startCamera2StitchFeed(stitchConfig.sourceMode == StitchConfig.SRC_AUTO);
            }
        }
    };
    private final Runnable reverseExitTask = new Runnable() {
        @Override public void run() {
            inReverseMode = false;
            updateReverseBannerUi(null);
            if (openedByReverse) {
                openedByReverse = false;
                // Dismiss OEM 360 if it is sitting underneath in the backstack, then go straight to REGISCAR Launcher!
                // Keep Activity warm in background (moveTaskToBack) instead of finish() so the NEXT reverse shift opens in < 250ms!
                try { sendBroadcast(new Intent(ReverseGearReceiver.ACTION_NWD_360_OUT)); } catch (Exception ignored) {}
                returnStraightToLauncher();
                try { moveTaskToBack(true); } catch (Exception ignored) {}
                overridePendingTransition(0, 0);
            }
        }
    };

    private void returnStraightToLauncher() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(home);
        } catch (Exception ignored) {}
    }
    private final Runnable avmAutoTimeoutTask = new Runnable() {
        @Override public void run() {
            if (activeTab == TAB_360 && stitchConfig != null
                    && stitchConfig.sourceMode == StitchConfig.SRC_AUTO
                    && (avmBridge == null || !avmBridge.isStreaming())) {
                fallbackAfterLiveUnavailable();
            }
        }
    };

    // Top bar views
    private LinearLayout tabsBar;
    private TextView tvQrPill;
    private TextView tvRecPill;
    private FrameLayout contentFrame;

    // DVR Recorder & Storage Management (v2.3.0)
    private DvrConfig dvrConfig;
    private DvrRecorderManager dvrRecorder;
    private volatile byte[] latestAvmNv21 = null;
    private volatile int latestAvmW = 0, latestAvmH = 0;
    private Button btnDvrTabRec;
    private Button btnDvrTabLockActive;
    private TextView tvDvrRecBanner;

    // DVR tab state
    private boolean filterEvidenceOnly = false;
    private String selectedFolderFilter = "all"; // all, kept, dvr-full, dvr-front, dvr-rear, dvr-left, dvr-right
    private String selectedDate = "";
    private DvrScanner.MediaEntry currentVideo = null;
    private int currentZoomMode = 0; // 0=4Cams, 1=Front(TL), 2=Rear(TR), 3=Left(BL), 4=Right(BR)
    private float playbackSpeed = 1.0f;
    private TextureView videoTexture;
    private MediaPlayer mediaPlayer;
    private Surface videoSurface;
    private boolean isDraggingSeek = false;
    private SeekBar seekBar;
    private TextView tvVideoMeta, tvTimeInfo, tvVideoEmpty;
    private Button btnPlayPause, btnSpeed, btnDvrKeepToggle;
    private LinearLayout zoomBar, dateChipsRow, videoListContainer;

    // Plate tab state
    private int plateStyle = PlateGenerator.STYLE_MERCOSUL;
    private String plateText = "ABC1D23";
    private String plateCity = "GOIANIA - GO";

    // Live camera tab state
    private TextureView liveTexture;
    private ImageView liveAvmImage;
    private TextView tvLiveStatus;
    private List<LiveCameraController.CameraInfo> detectedCams = new ArrayList<LiveCameraController.CameraInfo>();
    private int selectedCamIdx = 0;
    private volatile boolean convertingLiveAvm = false;

    private final Runnable seekTicker = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && !isDraggingSeek) {
                try {
                    if (mediaPlayer.isPlaying()) {
                        int pos = mediaPlayer.getCurrentPosition();
                        int dur = Math.max(1, mediaPlayer.getDuration());
                        if (seekBar != null) {
                            seekBar.setMax(dur);
                            seekBar.setProgress(pos);
                        }
                        if (tvTimeInfo != null) {
                            tvTimeInfo.setText(fmtTime(pos) + " / " + fmtTime(dur));
                        }
                    }
                } catch (Exception ignored) {}
            }
            ui.postDelayed(this, 400);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        updateManager = new UpdateManager(this);
        dvrConfig = new DvrConfig(this);
        dvrRecorder = new DvrRecorderManager(this, dvrConfig, new DvrRecorderManager.FrameProvider() {
            @Override public Bitmap grabLatestCameraBitmap() {
                return grabBitmapForDvrRecorder();
            }
            @Override public boolean isSourceVertical1x4() {
                return latestAvmH >= latestAvmW * 2 && latestAvmW > 0;
            }
        }, new DvrRecorderManager.Listener() {
            @Override public void onDvrStateChanged(final boolean recording, final String statusText, final File currentFile, final long elapsedSec) {
                ui.post(new Runnable() {
                    @Override public void run() { updateDvrRecButtonsUi(recording, statusText, elapsedSec); }
                });
            }
            @Override public void onSegmentSaved(final File savedFile, final DvrConfig.CleanupReport cleanup) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        String extra = "";
                        if (cleanup != null && (cleanup.deletedByAge > 0 || cleanup.deletedBySpace > 0)) {
                            extra = " (Reciclados: " + (cleanup.deletedByAge + cleanup.deletedBySpace) + " antigos)";
                        }
                        Toast.makeText(MainActivity.this, "🎬 Clipe salvo: " + savedFile.getName() + extra, Toast.LENGTH_SHORT).show();
                        rescanMediaAsync();
                    }
                });
            }
        });
        stitchConfig = StitchConfig.load(this);
        StitchConfig.syncReverseFlagFile(stitchConfig.autoOpenOnReverse, stitchConfig.reverseExitFrontSec);
        StitchConfig.syncTurnSignalConfigFile(this, stitchConfig.turnSignalCameraOnLauncher,
                stitchConfig.turnSignalHoldMs, stitchConfig.turnSignalSuppressOem,
                stitchConfig.quadPreset, stitchConfig.layoutMode);
        plateText = PlateGenerator.readSavedRegisCarPlate();
        plateCity = PlateGenerator.readSavedPlateCity();
        plateStyle = PlateGenerator.readSavedPlateStyle();
        activeCarProfile = CarProfileSync.loadActiveCarProfile();
        transferServer = new DvrTransferServer(new DvrTransferServer.DataDelegate() {
            @Override public DvrScanner.ScanResult getCurrentScan() { return scanResult; }
        });
        liveCam = new LiveCameraController(this, new LiveCameraController.StatusListener() {
            @Override public void onCameraStatus(final String status, final boolean active, final boolean inUseError) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (activeTab == TAB_LIVE && tvLiveStatus != null) {
                            tvLiveStatus.setText(status);
                            tvLiveStatus.setTextColor(active ? GREEN : AMBER);
                            if (inUseError && avmBridge != null) {
                                tvLiveStatus.setText("Camera2 em uso pelo 360 original • conectando AVM Bridge ao vivo...");
                                avmBridge.connect();
                            }
                        } else if (activeTab == TAB_360) {
                            update360FeedBadge(status, active);
                            if (active && car3dView != null) {
                                camInUseRetryCount = 0;
                                ui.removeCallbacks(camFastRetryTask);
                                car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_OES_2X2);
                            } else if (!active && inUseError && camInUseRetryCount < 2) {
                                // Fast retry (180ms) while OEM 360 finishes closing from ACTION_NWD_360_OUT!
                                camInUseRetryCount++;
                                try { sendBroadcast(new Intent(ReverseGearReceiver.ACTION_NWD_360_OUT)); } catch (Exception ignored) {}
                                ui.removeCallbacks(camFastRetryTask);
                                ui.postDelayed(camFastRetryTask, 180);
                            } else if (!active && (inUseError || (status != null && !status.startsWith("Abrindo")))
                                    && stitchConfig.sourceMode == StitchConfig.SRC_AUTO && !autoFallbackTriedAvm) {
                                autoFallbackTriedAvm = true;
                                startAvmBridgeFor360();
                            }
                        } else if (activeTab == TAB_CALIB) {
                            updateCalibFeedBadge(status, active);
                            if (active && calibGlView != null) {
                                calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_OES_2X2);
                            } else if (!active && (inUseError || (status != null && !status.startsWith("Abrindo")))
                                    && stitchConfig.sourceMode == StitchConfig.SRC_AUTO) {
                                fallbackCalibToDemoOrDvr();
                            }
                        }
                    }
                });
            }
        });
        avmBridge = new AvmSharedCameraClient(this, new AvmSharedCameraClient.FrameListener() {
            @Override public void onAvmStatus(final String status, final boolean live) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (activeTab == TAB_LIVE && tvLiveStatus != null) {
                            tvLiveStatus.setText(status);
                            tvLiveStatus.setTextColor(live ? GREEN : AMBER);
                        } else if (activeTab == TAB_360) {
                            update360FeedBadge(status, live);
                            if (live) {
                                ui.removeCallbacks(avmAutoTimeoutTask);
                                if (car3dView != null) {
                                    car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_YUV_SINGLE);
                                }
                            }
                        }
                    }
                });
            }

            @Override public void onAvmYuvFrame(byte[] nv21Data, int width, int height) {
                // Keep latest camera frame cached for real-time DVR recording across all tabs!
                if (nv21Data != null && nv21Data.length > 0 && (dvrRecorder != null && dvrRecorder.isRecording())) {
                    if (latestAvmNv21 == null || latestAvmNv21.length != nv21Data.length) {
                        latestAvmNv21 = new byte[nv21Data.length];
                    }
                    System.arraycopy(nv21Data, 0, latestAvmNv21, 0, nv21Data.length);
                    latestAvmW = width;
                    latestAvmH = height;
                }
                if (activeTab == TAB_360 && car3dView != null) {
                    car3dView.pushAvmYuvFrame(nv21Data, width, height);
                } else if (activeTab == TAB_LIVE && liveAvmImage != null && !convertingLiveAvm) {
                    convertingLiveAvm = true;
                    final byte[] copy = new byte[nv21Data.length];
                    System.arraycopy(nv21Data, 0, copy, 0, nv21Data.length);
                    final int fw = width, fh = height;
                    bg.execute(new Runnable() {
                        @Override public void run() {
                            try {
                                android.graphics.YuvImage yuv = new android.graphics.YuvImage(copy, android.graphics.ImageFormat.NV21, fw, fh, null);
                                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                                yuv.compressToJpeg(new android.graphics.Rect(0, 0, fw, fh), 75, baos);
                                byte[] jpg = baos.toByteArray();
                                BitmapFactory.Options decOpts = new BitmapFactory.Options();
                                decOpts.inPreferredConfig = Bitmap.Config.RGB_565;
                                decOpts.inSampleSize = (fw > 960 || fh > 960) ? 2 : 1;
                                final Bitmap bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.length, decOpts);
                                if (bmp != null) {
                                    ui.post(new Runnable() {
                                        @Override public void run() {
                                            if (liveAvmImage != null && activeTab == TAB_LIVE) {
                                                liveAvmImage.setVisibility(View.VISIBLE);
                                                liveAvmImage.setImageBitmap(bmp);
                                                if (lastLiveAvmBitmap != null && lastLiveAvmBitmap != bmp && !lastLiveAvmBitmap.isRecycled()) {
                                                    lastLiveAvmBitmap.recycle();
                                                }
                                                lastLiveAvmBitmap = bmp;
                                            } else {
                                                bmp.recycle();
                                            }
                                            convertingLiveAvm = false;
                                        }
                                    });
                                    return;
                                }
                            } catch (Exception ignored) {}
                            convertingLiveAvm = false;
                        }
                    });
                }
            }
        });

        buildRootUi();
        registerReverseReceiver();
        handleReverseIntentIfPresent(getIntent());
        requestPermissionsIfNeeded();
        if (openedByReverse) {
            // TURBO REVERSE: defer heavy USB/SD DVR scan by 8s so disk I/O NEVER slows down live camera opening!
            overridePendingTransition(0, 0);
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!isFinishing()) rescanMediaAsync();
                }
            }, 8000);
        } else {
            rescanMediaAsync();
            if (dvrConfig != null && dvrConfig.isAutoRecordEnabled()) {
                ui.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!isFinishing() && dvrRecorder != null && !dvrRecorder.isRecording()) {
                            toggleDvrRecording();
                        }
                    }
                }, 1500);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleReverseIntentIfPresent(intent);
        if (openedByReverse) overridePendingTransition(0, 0);
    }

    private void registerReverseReceiver() {
        try {
            reverseReceiver = new ReverseGearReceiver(new ReverseGearReceiver.ReverseCallback() {
                @Override public void onReverseStateChanged(final boolean engaged) {
                    ui.post(new Runnable() {
                        @Override public void run() { applyReverseGearState(engaged); }
                    });
                }

                @Override public void onTurnSignalChanged(final int signalState) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (inReverseMode || activeTab != TAB_360) return;
                            if (signalState == 1) {
                                active360ViewMode = Car3DGlView.VIEW_LEFT;
                                if (car3dView != null) car3dView.setViewMode(active360ViewMode);
                                rebuild360BottomDock();
                                update360HudLabel();
                            } else if (signalState == 2) {
                                active360ViewMode = Car3DGlView.VIEW_RIGHT;
                                if (car3dView != null) car3dView.setViewMode(active360ViewMode);
                                rebuild360BottomDock();
                                update360HudLabel();
                            } else if (signalState == 3) {
                                hazardLights360 = true;
                                if (car3dView != null) car3dView.setHazardLights(true);
                                rebuild360BottomDock();
                            }
                        }
                    });
                }
            });
            IntentFilter f = new IntentFilter();
            f.addAction(ReverseGearReceiver.ACTION_NWD_BACKCAR);
            f.addAction(ReverseGearReceiver.ACTION_NWD_LIGHTSIGNALS);
            f.addAction(ReverseGearReceiver.ACTION_CAN_360);
            f.addAction(ReverseGearReceiver.ACTION_TEST_REVERSE);
            f.addAction(ReverseGearReceiver.ACTION_REVERSE_EXIT);
            registerReceiver(reverseReceiver, f);
        } catch (Exception ignored) {}
    }

    private void handleReverseIntentIfPresent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra(ReverseGearReceiver.EXTRA_REVERSE_TRIGGER, false)) {
            openedByReverse = true;
            applyReverseGearState(true);
        } else if (intent.getBooleanExtra(ReverseGearReceiver.EXTRA_REVERSE_EXIT, false)) {
            applyReverseGearState(false);
        }
    }

    private void applyReverseGearState(boolean engaged) {
        ui.removeCallbacks(reverseExitTask);
        if (engaged) {
            inReverseMode = true;
            // Politely tell OEM 360 window to close if it popped up
            try { sendBroadcast(new Intent(ReverseGearReceiver.ACTION_NWD_360_OUT)); } catch (Exception ignored) {}
            if (activeTab != TAB_360) {
                activeTab = TAB_360;
                rebuildTabsBar();
                renderActiveTab();
            }
            active360ViewMode = Car3DGlView.VIEW_REAR;
            if (car3dView != null) car3dView.setViewMode(Car3DGlView.VIEW_REAR);
            if (calibDrawerOpen) toggleCalibDrawer();
            rebuild360BottomDock();
            update360HudLabel();
            updateReverseBannerUi("● MARCHA RÉ (R) — CÂMERA TRASEIRA + 360°");
        } else {
            if (!inReverseMode && !openedByReverse) return;
            inReverseMode = false;
            if (stitchConfig != null && stitchConfig.reverseExitFrontSec > 0 && activeTab == TAB_360) {
                active360ViewMode = Car3DGlView.VIEW_FRONT;
                if (car3dView != null) car3dView.setViewMode(Car3DGlView.VIEW_FRONT);
                rebuild360BottomDock();
                update360HudLabel();
                updateReverseBannerUi("⬆ CÂMERA FRONTAL (" + stitchConfig.reverseExitFrontSec + "s) • SAINDO DA RÉ...");
                ui.postDelayed(reverseExitTask, stitchConfig.reverseExitFrontSec * 1000L);
            } else {
                reverseExitTask.run();
            }
        }
    }

    private void updateReverseBannerUi(String msg) {
        if (tv360ReverseBanner == null) return;
        if (TextUtils.isEmpty(msg)) {
            tv360ReverseBanner.setVisibility(View.GONE);
        } else {
            tv360ReverseBanner.setText(msg);
            tv360ReverseBanner.setVisibility(View.VISIBLE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(seekTicker);
        ui.post(seekTicker);
        // Re-sync active car & trip computer plate from RegisCar Launcher whenever returning to app
        CarProfileSync.Car3DProfile synced = CarProfileSync.loadActiveCarProfile();
        if (synced != null) {
            activeCarProfile = synced;
            if (car3dView != null) {
                car3dView.setCarProfile(activeCarProfile);
                car3dView.setRealisticCarMode(stitchConfig.useRealisticCar);
            }
            if (calibOverlayView != null) {
                calibOverlayView.setShowRealisticTopCar(hasRealisticPackForActiveCar());
                calibOverlayView.setRealisticCarSetId(getActiveRealisticSetId());
                calibOverlayView.setPaintColorId(activeCarProfile.paintColorId);
            }
            update360HudLabel();
        }
        String bordoPlate = PlateGenerator.readSavedRegisCarPlate();
        if (!TextUtils.isEmpty(bordoPlate) && PlateGenerator.hasSyncedPlateFromTripComputer()) {
            plateText = bordoPlate;
        }
        if (car3dView != null) {
            car3dView.setPlateConfig(plateText, plateCity, plateStyle);
        }
        if (car3dView != null) {
            try { car3dView.onResume(); } catch (Exception ignored) {}
            if (activeTab == TAB_360 && stitchOesTexture != null) {
                startStitchFeedFor360();
            }
        }
        if (calibGlView != null) {
            try { calibGlView.onResume(); } catch (Exception ignored) {}
            if (activeTab == TAB_CALIB && calibOesTexture != null) {
                startStitchFeedForCalib();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(seekTicker);
        ui.removeCallbacks(avmAutoTimeoutTask);
        ui.removeCallbacks(camFastRetryTask);
        stopBg360Feed();
        if (car3dView != null) { try { car3dView.onPause(); } catch (Exception ignored) {} }
        if (calibGlView != null) { try { calibGlView.onPause(); } catch (Exception ignored) {} }
        if (liveCam != null) liveCam.closeCamera();
        if (avmBridge != null) avmBridge.disconnect();
        try {
            if (mediaPlayer != null && mediaPlayer.isPlaying()) mediaPlayer.pause();
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(seekTicker);
        ui.removeCallbacks(avmAutoTimeoutTask);
        ui.removeCallbacks(camFastRetryTask);
        ui.removeCallbacks(reverseExitTask);
        if (reverseReceiver != null) {
            try { unregisterReceiver(reverseReceiver); } catch (Exception ignored) {}
            reverseReceiver = null;
        }
        stopBg360Feed();
        if (dvrRecorder != null && dvrRecorder.isRecording()) {
            dvrRecorder.stopRecording();
        }
        releaseMediaPlayer();
        if (liveCam != null) liveCam.release();
        if (avmBridge != null) avmBridge.disconnect();
        if (transferServer != null) transferServer.stop();
        bg.shutdownNow();
        super.onDestroy();
    }

    private void requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> req = new ArrayList<String>();
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.READ_EXTERNAL_STORAGE);
                req.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                req.add(Manifest.permission.CAMERA);
            }
            if (!req.isEmpty()) {
                requestPermissions(req.toArray(new String[0]), 360);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        rescanMediaAsync();
        if (activeTab == TAB_LIVE) renderActiveTab();
        else if (activeTab == TAB_360 && stitchOesTexture != null) startStitchFeedFor360();
        else if (activeTab == TAB_CALIB && calibOesTexture != null) startStitchFeedForCalib();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        buildRootUi();
    }

    // ---- ROOT UI ----
    private void buildRootUi() {
        ScreenOrientationHelper.applyToActivity(this);
        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(isPort ? 10 : 16), dp(10), dp(isPort ? 10 : 16), dp(10));

        // Top Bar (1 row in Landscape; 2 clean rows with scrollable tabs in Vertical Tesla!)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        TextView brand = new TextView(this);
        String camVer = "";
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (vn != null && !vn.trim().isEmpty()) camVer = " " + vn.trim();
        } catch (Exception ignored) {}
        brand.setText("REGISCAR 360" + camVer);
        brand.setTextColor(ACCENT);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        brand.setTypeface(null, Typeface.BOLD);
        top.addView(brand);

        tabsBar = new LinearLayout(this);
        tabsBar.setOrientation(LinearLayout.HORIZONTAL);

        tvRecPill = makePill("● REC", Color.parseColor("#3B1219"), Color.parseColor("#FF5252"));
        tvRecPill.setBackground(makeRounded(Color.parseColor("#3B1219"), Color.parseColor("#FF5252"), 12, 1));
        tvRecPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDvrRecording(); }
        });

        tvQrPill = makePill("QR Celular", CARD, ACCENT);
        addMarginStart(tvQrPill, 6);
        tvQrPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openQrTransferDialog(); }
        });

        TextView btnOpen360 = makePill("360° Ao Vivo", ACCENT, BG);
        addMarginStart(btnOpen360, 6);
        btnOpen360.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchNative360App(); }
        });

        TextView btnUpdate = makePill("Atualizar", CARD, TXT1);
        addMarginStart(btnUpdate, 6);
        btnUpdate.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openOtaDialog(); }
        });

        TextView btnHome = makePill("Home", CARD, TXT2);
        HomeButtonHelper.styleHomeButton(this, btnHome, "Home");
        btnHome.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        addMarginStart(btnHome, 6);
        btnHome.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent h = new Intent(Intent.ACTION_MAIN);
                    h.addCategory(Intent.CATEGORY_HOME);
                    h.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(h);
                } catch (Exception e) {
                    finish();
                }
            }
        });

        if (!isPort) {
            LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            tbLp.leftMargin = dp(14);
            tbLp.rightMargin = dp(10);
            tabsBar.setLayoutParams(tbLp);
            top.addView(tabsBar);
            top.addView(tvRecPill);
            top.addView(tvQrPill);
            top.addView(btnOpen360);
            top.addView(btnUpdate);
            top.addView(btnHome);
            root.addView(top);
        } else {
            View spTop = new View(this);
            spTop.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            top.addView(spTop);
            top.addView(tvRecPill);
            top.addView(tvQrPill);
            top.addView(btnOpen360);
            top.addView(btnUpdate);
            top.addView(btnHome);
            root.addView(top);

            HorizontalScrollView tabsScroll = new HorizontalScrollView(this);
            tabsScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            tsLp.topMargin = dp(6);
            tabsScroll.setLayoutParams(tsLp);
            tabsBar.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            tabsScroll.addView(tabsBar);
            root.addView(tabsScroll);
        }

        contentFrame = new FrameLayout(this);
        LinearLayout.LayoutParams cfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cfLp.topMargin = dp(10);
        contentFrame.setLayoutParams(cfLp);
        root.addView(contentFrame);

        setContentView(root);
        rebuildTabsBar();
        renderActiveTab();
    }

    private void rebuildTabsBar() {
        tabsBar.removeAllViews();
        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        String[] labels = new String[]{"Visão 360° 3D", "Calibrar Stitch", "DVR Vídeos", "Fotos", "Placa 3D", "Câmera Ao Vivo"};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            boolean sel = (activeTab == idx);
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(sel ? BG : TXT1);
            tv.setBackground(makeRounded(sel ? ACCENT : CARD, sel ? ACCENT : STROKE, 12, 1));
            if (isPort) tv.setPadding(dp(14), 0, dp(14), 0);
            LinearLayout.LayoutParams lp = isPort
                    ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36))
                    : new LinearLayout.LayoutParams(0, dp(38), 1f);
            lp.gravity = Gravity.CENTER_VERTICAL;
            if (i > 0) lp.leftMargin = dp(5);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (activeTab != idx) {
                        activeTab = idx;
                        rebuildTabsBar();
                        renderActiveTab();
                    }
                }
            });
            tabsBar.addView(tv);
        }
    }

    private void renderActiveTab() {
        ui.removeCallbacks(avmAutoTimeoutTask);
        stopBg360Feed();
        if (dvrRecorder != null && dvrRecorder.isRecording()) {
            dvrRecorder.stopRecording();
        }
        releaseMediaPlayer();
        if (car3dView != null) {
            try { car3dView.onPause(); } catch (Exception ignored) {}
            car3dView = null;
        }
        if (calibGlView != null) {
            try { calibGlView.onPause(); } catch (Exception ignored) {}
            calibGlView = null;
        }
        calibOverlayView = null;
        stitchOesTexture = null;
        calibOesTexture = null;
        if (liveCam != null) liveCam.closeCamera();
        if (avmBridge != null) avmBridge.disconnect();
        contentFrame.removeAllViews();

        if (activeTab == TAB_360) render360SimTab();
        else if (activeTab == TAB_CALIB) renderCalibStitchTab();
        else if (activeTab == TAB_DVR) renderDvrTab();
        else if (activeTab == TAB_PHOTOS) renderPhotosTab();
        else if (activeTab == TAB_PLATE) renderPlateTab();
        else renderLiveCameraTab();
    }

    // ---- TAB 0: 360° 3D PANORAMIC VIEW + REAL GPU IMAGE STITCHING (BIRD'S-EYE + 3D BOWL) ----
    private void render360SimTab() {
        if (activeCarProfile == null) activeCarProfile = CarProfileSync.loadActiveCarProfile();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Main Dual-Viewport OpenGL ES 2.0 3D Stage (with integrated GPU Image Stitching!)
        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(makeRounded(Color.BLACK, STROKE, 14, 1));
        stage.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        stage.setLayoutParams(stLp);

        car3dView = new Car3DGlView(this, true);
        car3dView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        car3dView.setCarProfile(activeCarProfile);
        car3dView.setRealisticCarMode(stitchConfig.useRealisticCar);
        car3dView.setPlateConfig(plateText, plateCity, plateStyle);
        car3dView.setViewMode(active360ViewMode);
        car3dView.setDoorsOpen(doorsOpen360);
        car3dView.setTransparentChassis(transparentChassis360);
        car3dView.setHazardLights(hazardLights360);
        car3dView.setStitchConfig(stitchConfig);
        car3dView.setInteractionListener(new Car3DGlView.ViewInteractionListener() {
            @Override public void onViewModeChanged(int newMode) {
                active360ViewMode = newMode;
                rebuild360BottomDock();
                update360HudLabel();
            }
        });
        car3dView.setSurfaceReadyListener(new Car3DGlView.SurfaceReadyListener() {
            @Override public void onOesSurfaceTextureReady(SurfaceTexture surfaceTexture) {
                stitchOesTexture = surfaceTexture;
                startStitchFeedFor360();
            }
        });
        stage.addView(car3dView);

        // Subtle crisp divider line between Bird's-Eye and Multi-Angle viewports (vertical in Landscape; horizontal in Portrait!)
        View divider = new View(this);
        divider.setBackgroundColor(Color.parseColor("#8000D4FF"));
        if (ScreenOrientationHelper.isPortrait(this)) {
            FrameLayout.LayoutParams divLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
            divLp.topMargin = Math.round((getResources().getDisplayMetrics().heightPixels - dp(185)) * 0.44f);
            divider.setLayoutParams(divLp);
        } else {
            FrameLayout.LayoutParams divLp = new FrameLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT);
            divLp.leftMargin = Math.round(getResources().getDisplayMetrics().widthPixels * 0.34f) - dp(16);
            divider.setLayoutParams(divLp);
        }
        stage.addView(divider);

        // Top-Left HUD Pill (Bird's-Eye instructions)
        TextView tvTopLeft = new TextView(this);
        tvTopLeft.setText("VISTA SUPERIOR 360° • Toque nos lados");
        tvTopLeft.setTextColor(ACCENT);
        tvTopLeft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvTopLeft.setTypeface(null, Typeface.BOLD);
        tvTopLeft.setPadding(dp(10), dp(5), dp(10), dp(5));
        tvTopLeft.setBackground(makeRounded(Color.parseColor("#CC0A0E14"), STROKE, 10, 1));
        FrameLayout.LayoutParams tlLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tlLp.leftMargin = dp(10);
        tlLp.topMargin = dp(10);
        tvTopLeft.setLayoutParams(tlLp);
        stage.addView(tvTopLeft);

        // Bottom-Left Live Camera / Stitching Status Badge (tap to switch source or calibrate!)
        tv360FeedBadge = new TextView(this);
        tv360FeedBadge.setText(lastFeedBadgeText);
        tv360FeedBadge.setTextColor(lastFeedBadgeLive ? GREEN : AMBER);
        tv360FeedBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv360FeedBadge.setTypeface(null, Typeface.BOLD);
        tv360FeedBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        tv360FeedBadge.setBackground(makeRounded(Color.parseColor("#D80A0E14"), lastFeedBadgeLive ? GREEN : STROKE, 10, 1));
        FrameLayout.LayoutParams blLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        blLp.leftMargin = dp(10);
        blLp.bottomMargin = dp(10);
        tv360FeedBadge.setLayoutParams(blLp);
        tv360FeedBadge.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleCalibDrawer(); }
        });
        stage.addView(tv360FeedBadge);

        // Top-Right HUD Pill (Active Garage Car + Angle + Orbit tip)
        tv360CarHud = new TextView(this);
        tv360CarHud.setTextColor(TXT1);
        tv360CarHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv360CarHud.setTypeface(null, Typeface.BOLD);
        tv360CarHud.setPadding(dp(12), dp(5), dp(12), dp(5));
        tv360CarHud.setBackground(makeRounded(Color.parseColor("#CC0A0E14"), ACCENT, 10, 1));
        FrameLayout.LayoutParams trLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        trLp.rightMargin = dp(10);
        trLp.topMargin = dp(10);
        tv360CarHud.setLayoutParams(trLp);
        tv360CarHud.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { open360CarPickerDialog(); }
        });
        stage.addView(tv360CarHud);
        update360HudLabel();

        // Top-Center Glowing Reverse Gear (R) Active Banner
        tv360ReverseBanner = new TextView(this);
        tv360ReverseBanner.setTextColor(TXT1);
        tv360ReverseBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv360ReverseBanner.setTypeface(null, Typeface.BOLD);
        tv360ReverseBanner.setPadding(dp(14), dp(6), dp(14), dp(6));
        tv360ReverseBanner.setBackground(makeRounded(Color.parseColor("#E6C62828"), Color.parseColor("#FF8A80"), 12, 2));
        FrameLayout.LayoutParams rbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        rbLp.topMargin = dp(10);
        tv360ReverseBanner.setLayoutParams(rbLp);
        tv360ReverseBanner.setVisibility(inReverseMode ? View.VISIBLE : View.GONE);
        if (inReverseMode) tv360ReverseBanner.setText("● MARCHA RÉ (R) — CÂMERA TRASEIRA + 360°");
        stage.addView(tv360ReverseBanner);

        // Compact Steering Angle Simulator Pill (bottom-right of 3D stage)
        LinearLayout steerBox = new LinearLayout(this);
        steerBox.setOrientation(LinearLayout.HORIZONTAL);
        steerBox.setGravity(Gravity.CENTER_VERTICAL);
        steerBox.setPadding(dp(10), dp(4), dp(10), dp(4));
        steerBox.setBackground(makeRounded(Color.parseColor("#CC0A0E14"), STROKE, 10, 1));
        FrameLayout.LayoutParams sbLp = new FrameLayout.LayoutParams(
                dp(250), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        sbLp.rightMargin = dp(10);
        sbLp.bottomMargin = dp(10);
        steerBox.setLayoutParams(sbLp);

        TextView lblSteer = new TextView(this);
        lblSteer.setText("Volante");
        lblSteer.setTextColor(TXT2);
        lblSteer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblSteer.setTypeface(null, Typeface.BOLD);
        steerBox.addView(lblSteer);

        SeekBar sbSteer = new SeekBar(this);
        sbSteer.setMax(64);
        sbSteer.setProgress(32);
        sbSteer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sbSteer.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (car3dView != null) car3dView.setSteerAngleDeg(progress - 32);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        steerBox.addView(sbSteer);
        stage.addView(steerBox);

        // Live Image Stitching Calibration & Video Source Overlay Drawer (Right side)
        calibDrawerHolder = new FrameLayout(this);
        FrameLayout.LayoutParams cdLp = new FrameLayout.LayoutParams(
                dp(390), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        cdLp.topMargin = dp(44);
        cdLp.bottomMargin = dp(48);
        cdLp.rightMargin = dp(10);
        calibDrawerHolder.setLayoutParams(cdLp);
        calibDrawerHolder.setVisibility(calibDrawerOpen ? View.VISIBLE : View.GONE);
        stage.addView(calibDrawerHolder);
        if (calibDrawerOpen) rebuildCalibDrawer();

        root.addView(stage);

        // DRIVE-SAFE 2.1 Bottom Camera Bar: 6 primary views (Frente, Trás, Esq., Dir., Rodas/Meio-Fio, Giro 360°) + ⚙ Opções
        // Horizontal: 1 spacious 68dp row; Vertical Tesla: 2 balanced 56dp rows so zero text clips!
        boolean isPortDock = ScreenOrientationHelper.isPortrait(this);
        dock360Bar = new LinearLayout(this);
        dock360Bar.setOrientation(isPortDock ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        dock360Bar.setGravity(Gravity.CENTER_VERTICAL);
        dock360Bar.setPadding(dp(8), dp(7), dp(8), dp(7));
        dock360Bar.setBackground(makeRounded(CARD, STROKE, 14, 1));
        LinearLayout.LayoutParams dkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, isPortDock ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(68));
        dkLp.topMargin = dp(8);
        dock360Bar.setLayoutParams(dkLp);
        root.addView(dock360Bar);

        contentFrame.addView(root);
        rebuild360BottomDock();
    }

    private String getActiveRealisticSetId() {
        String s = CarProfileSync.resolveRealisticSetId(activeCarProfile);
        return (s != null && !s.isEmpty()) ? s : "fit2007";
    }

    private boolean hasRealisticPackForActiveCar() {
        return CarProfileSync.hasRealisticPack(activeCarProfile);
    }

    private void update360HudLabel() {
        if (tv360CarHud == null || activeCarProfile == null) return;
        String modeName;
        switch (active360ViewMode) {
            case Car3DGlView.VIEW_FRONT: modeName = "Câmera Frontal"; break;
            case Car3DGlView.VIEW_REAR: modeName = "Câmera Traseira"; break;
            case Car3DGlView.VIEW_LEFT: modeName = "Lateral Esquerda"; break;
            case Car3DGlView.VIEW_RIGHT: modeName = "Lateral Direita"; break;
            case Car3DGlView.VIEW_3D_REAR: modeName = "3D Traseira"; break;
            case Car3DGlView.VIEW_DUAL_CURB: modeName = "Estreitamento / Rodas"; break;
            case Car3DGlView.VIEW_ORBIT_AUTO: modeName = "Giro 360° Automático"; break;
            default: modeName = "3D Frontal"; break;
        }
        String visualTag = (stitchConfig != null && stitchConfig.useRealisticCar && hasRealisticPackForActiveCar())
                ? "Foto Realista" : "Modelo 3D";
        String colorSuffix = "";
        if (!RealisticCarRecolorer.COLOR_ORIGINAL.equalsIgnoreCase(activeCarProfile.paintColorId)) {
            colorSuffix = " • " + RealisticCarRecolorer.getColorById(activeCarProfile.paintColorId).name;
        }
        tv360CarHud.setText(activeCarProfile.name + colorSuffix + " [" + visualTag + "]  •  " + modeName + "  •  Arraste 360°");
    }

    private void rebuild360BottomDock() {
        if (dock360Bar == null) return;
        dock360Bar.removeAllViews();

        // DRIVE-SAFE 2.1: 6 primary views distributed evenly (Frente, Trás, Esq., Dir., Rodas/Meio-Fio, Giro 360°) + ⚙ Opções
        final Object[][] angleBtns = new Object[][]{
                {"⬆ Frente", Car3DGlView.VIEW_FRONT},
                {"⬇ Trás", Car3DGlView.VIEW_REAR},
                {"⬅ Esq.", Car3DGlView.VIEW_LEFT},
                {"➡ Dir.", Car3DGlView.VIEW_RIGHT},
                {"◎ Rodas", Car3DGlView.VIEW_DUAL_CURB},
                {"🔄 Giro 360°", Car3DGlView.VIEW_ORBIT_AUTO}
        };

        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        dock360Bar.setOrientation(isPort ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);

        LinearLayout row1 = isPort ? new LinearLayout(this) : dock360Bar;
        LinearLayout row2 = isPort ? new LinearLayout(this) : dock360Bar;
        if (isPort) {
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
            row2.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
            r2lp.topMargin = dp(8);
            row2.setLayoutParams(r2lp);
            dock360Bar.addView(row1);
            dock360Bar.addView(row2);
        }

        for (int i = 0; i < angleBtns.length; i++) {
            String rawLabel = (String) angleBtns[i][0];
            if (isPort && i == 4) rawLabel = "◎ Rodas / Meio-Fio";
            final String label = rawLabel;
            final int mode = (Integer) angleBtns[i][1];
            boolean sel = (active360ViewMode == mode);
            Button b = makeBtn(label, sel ? ACCENT : BTN, sel ? BG : TXT1);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, isPort ? 13 : 14);
            b.setPadding(dp(4), 0, dp(4), 0);
            b.setSingleLine(true);

            LinearLayout targetRow = (isPort && i >= 4) ? row2 : row1;
            int marginStart = isPort ? ((i == 0 || i == 4) ? 0 : 8) : (i == 0 ? 0 : 8);
            b.setLayoutParams(lpWeight(1f, marginStart));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    active360ViewMode = mode;
                    if (car3dView != null) car3dView.setViewMode(mode);
                    rebuild360BottomDock();
                    update360HudLabel();
                }
            });
            targetRow.addView(b);
        }

        // 7th Button: ⚙ Opções (Studio 3D/Realista/Chassi/Portas/Alerta/Stitch/Carro)
        Button bMore = makeBtn(calibDrawerOpen ? "⚙ Stitch" : "⚙ Opções",
                calibDrawerOpen ? GREEN : Color.parseColor("#132A3E"),
                calibDrawerOpen ? BG : ACCENT);
        bMore.setTextSize(TypedValue.COMPLEX_UNIT_SP, isPort ? 13 : 14);
        bMore.setPadding(dp(4), 0, dp(4), 0);
        bMore.setSingleLine(true);
        bMore.setLayoutParams(lpWeight(1f, 8));
        bMore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (calibDrawerOpen) {
                    toggleCalibDrawer();
                } else {
                    open360DriveSafeOptionsModal();
                }
            }
        });
        row2.addView(bMore);
    }

    /**
     * DRIVE-SAFE 2.0: Giant 3x3 Options Modal for RegisCar 360 (82dp tall tiles, 12dp dead-zone gaps)
     * Keeps all 14 studio, angle, realistic/3D, Stitch & car-picker tools 1 tap away without cluttering driving view!
     */
    private void open360DriveSafeOptionsModal() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(18), dp(14), dp(18), dp(16));

        TextView ttl = new TextView(this);
        ttl.setText("⚙ OPÇÕES 360° — MODO DIREÇÃO 2.0");
        ttl.setTextColor(ACCENT);
        ttl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setPadding(0, 0, 0, dp(12));
        root.addView(ttl);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        boolean realOn = (stitchConfig != null && stitchConfig.useRealisticCar && hasRealisticPackForActiveCar());

        final Object[][] gridOpts = new Object[][]{
                {"3D Frente", active360ViewMode == Car3DGlView.VIEW_3D_FRONT ? ACCENT : TXT1, new Runnable() { @Override public void run() {
                    active360ViewMode = Car3DGlView.VIEW_3D_FRONT; if (car3dView != null) car3dView.setViewMode(active360ViewMode); update360HudLabel();
                } }},
                {"3D Trás", active360ViewMode == Car3DGlView.VIEW_3D_REAR ? ACCENT : TXT1, new Runnable() { @Override public void run() {
                    active360ViewMode = Car3DGlView.VIEW_3D_REAR; if (car3dView != null) car3dView.setViewMode(active360ViewMode); update360HudLabel();
                } }},
                {"Rodas / Meio-Fio", active360ViewMode == Car3DGlView.VIEW_DUAL_CURB ? ACCENT : TXT1, new Runnable() { @Override public void run() {
                    active360ViewMode = Car3DGlView.VIEW_DUAL_CURB; if (car3dView != null) car3dView.setViewMode(active360ViewMode); update360HudLabel();
                } }},
                {"🔄 Giro 360°", active360ViewMode == Car3DGlView.VIEW_ORBIT_AUTO ? ACCENT : TXT1, new Runnable() { @Override public void run() {
                    active360ViewMode = Car3DGlView.VIEW_ORBIT_AUTO; if (car3dView != null) car3dView.setViewMode(active360ViewMode); update360HudLabel();
                } }},
                {realOn ? "★ Realista: ON" : "◆ Modo 3D", realOn ? GREEN : ACCENT, new Runnable() { @Override public void run() {
                    if (!hasRealisticPackForActiveCar()) {
                        Toast.makeText(MainActivity.this, "Foto Realista ativa p/ SUVs, Hatches e packs /RegisCar/360_cars/.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    stitchConfig.useRealisticCar = !stitchConfig.useRealisticCar;
                    stitchConfig.save(MainActivity.this);
                    if (car3dView != null) car3dView.setRealisticCarMode(stitchConfig.useRealisticCar);
                    update360HudLabel();
                } }},
                {transparentChassis360 ? "Chassi Transp: ON" : "Chassi Transp.", transparentChassis360 ? GREEN : TXT1, new Runnable() { @Override public void run() {
                    transparentChassis360 = !transparentChassis360;
                    if (car3dView != null) car3dView.setTransparentChassis(transparentChassis360);
                } }},
                {doorsOpen360 ? "Portas: ABERTAS" : "Portas", doorsOpen360 ? AMBER : TXT1, new Runnable() { @Override public void run() {
                    doorsOpen360 = !doorsOpen360;
                    if (car3dView != null) car3dView.setDoorsOpen(doorsOpen360);
                } }},
                {hazardLights360 ? "⚠ Pisca-Alerta: ON" : "⚠ Pisca-Alerta", hazardLights360 ? RED : AMBER, new Runnable() { @Override public void run() {
                    hazardLights360 = !hazardLights360;
                    if (car3dView != null) car3dView.setHazardLights(hazardLights360);
                } }},
                {"⚙ Stitch & Câmeras", GREEN, new Runnable() { @Override public void run() { toggleCalibDrawer(); } }}
        };

        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(80));
            if (r > 0) rlp.topMargin = dp(10);
            row.setLayoutParams(rlp);
            for (int c = 0; c < 3; c++) {
                int idx = r * 3 + c;
                final String lbl = (String) gridOpts[idx][0];
                final int fg = (Integer) gridOpts[idx][1];
                final Runnable act = (Runnable) gridOpts[idx][2];
                Button b = makeBtn(lbl, CARD, fg);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) blp.leftMargin = dp(10);
                b.setLayoutParams(blp);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        act.run();
                        rebuild360BottomDock();
                    }
                });
                row.addView(b);
            }
            root.addView(row);
        }

        Button bCar = makeBtn("🚗 Trocar Carro da Garagem 360°", ACCENT, BG);
        bCar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        clp.topMargin = dp(12);
        bCar.setLayoutParams(clp);
        bCar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                open360CarPickerDialog();
            }
        });
        root.addView(bCar);

        dlgRef[0] = new AlertDialog.Builder(this)
                .setView(root)
                .setNegativeButton("Fechar", null)
                .show();
    }

    private void update360FeedBadge(String txt, boolean live) {
        lastFeedBadgeText = txt;
        lastFeedBadgeLive = live;
        if (tv360FeedBadge != null) {
            tv360FeedBadge.setText(txt);
            tv360FeedBadge.setTextColor(live ? GREEN : AMBER);
            tv360FeedBadge.setBackground(makeRounded(Color.parseColor("#D80A0E14"), live ? GREEN : STROKE, 10, 1));
        }
    }

    private void toggleCalibDrawer() {
        calibDrawerOpen = !calibDrawerOpen;
        if (calibDrawerHolder != null) {
            calibDrawerHolder.setVisibility(calibDrawerOpen ? View.VISIBLE : View.GONE);
            if (calibDrawerOpen) rebuildCalibDrawer();
        }
        rebuild360BottomDock();
    }

    private void rebuildCalibDrawer() {
        if (calibDrawerHolder == null) return;
        calibDrawerHolder.removeAllViews();

        ScrollView sv = new ScrollView(this);
        sv.setBackground(makeRounded(Color.parseColor("#EB0D131C"), ACCENT, 14, 1));
        sv.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        // Header
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView ttl = new TextView(this);
        ttl.setText("IMAGE STITCHING 360° & CÂMERAS");
        ttl.setTextColor(ACCENT);
        ttl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(ttl);

        TextView bClose = makePill("✕", BTN, TXT1);
        bClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleCalibDrawer(); }
        });
        hdr.addView(bClose);
        col.addView(hdr);

        // Quick jump to Interactive 4-Corner Homography Calibration Lab (Front + Left!)
        LinearLayout quadQuickRow = new LinearLayout(this);
        quadQuickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qqrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        qqrLp.topMargin = dp(8);
        quadQuickRow.setLayoutParams(qqrLp);

        Button bOpenCalib = makeBtn("⊞ Calibrar 4 Cantos (Handlers)", GREEN, BG);
        bOpenCalib.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bOpenCalib.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f));
        bOpenCalib.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                calibDrawerOpen = false;
                activeTab = TAB_CALIB;
                rebuildTabsBar();
                renderActiveTab();
            }
        });

        Button bMotor = makeBtn(stitchConfig.useQuadHomography ? "Motor: 4-Cantos" : "Motor: Clássico",
                stitchConfig.useQuadHomography ? ACCENT : BTN,
                stitchConfig.useQuadHomography ? BG : TXT1);
        bMotor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bMotor.setLayoutParams(lpWeight(0.95f, 5));
        bMotor.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.useQuadHomography = !stitchConfig.useQuadHomography;
                applyStitchConfigLive();
                rebuildCalibDrawer();
            }
        });
        quadQuickRow.addView(bOpenCalib);
        quadQuickRow.addView(bMotor);
        col.addView(quadQuickRow);

        TextView lblSrc = new TextView(this);
        lblSrc.setText("FONTE DE VÍDEO (AUTO CONECTA AO ABRIR)");
        lblSrc.setTextColor(TXT2);
        lblSrc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lblSrc.setTypeface(null, Typeface.BOLD);
        lblSrc.setPadding(0, dp(8), 0, dp(4));
        col.addView(lblSrc);

        // 2x3 Grid of Source Buttons
        int[][] srcRows = new int[][]{
                {StitchConfig.SRC_AUTO, StitchConfig.SRC_CAMERA2, StitchConfig.SRC_AVM_AMAP},
                {StitchConfig.SRC_DVR_2X2, StitchConfig.SRC_DEMO_2X2, StitchConfig.SRC_STUDIO}
        };
        for (int[] rowIds : srcRows) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
            rlp.bottomMargin = dp(5);
            r.setLayoutParams(rlp);
            for (int i = 0; i < rowIds.length; i++) {
                final int mode = rowIds[i];
                boolean sel = (stitchConfig.sourceMode == mode);
                Button b = makeBtn(StitchConfig.getSourceLabel(mode), sel ? ACCENT : BTN, sel ? BG : TXT1);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                b.setLayoutParams(lpWeight(1f, i == 0 ? 0 : 4));
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        stitchConfig.sourceMode = mode;
                        stitchConfig.save(MainActivity.this);
                        startStitchFeedFor360();
                        rebuildCalibDrawer();
                    }
                });
                r.addView(b);
            }
            col.addView(r);
        }

        // Direct Hardware Camera2 Selector (shows ALL detected cameras with exact ID & resolution, e.g. Câm #1 1280x2880 vs Câm #0 1920x1080!)
        final List<LiveCameraController.CameraInfo> hwCams = liveCam.enumerateCameras();
        if (!hwCams.isEmpty()) {
            TextView lblHw = new TextView(this);
            lblHw.setText("CÂMERAS FÍSICAS DETECTADAS (" + hwCams.size() + ") — K4811 360° = CÂM #1");
            lblHw.setTextColor(TXT2);
            lblHw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            lblHw.setTypeface(null, Typeface.BOLD);
            lblHw.setPadding(0, dp(4), 0, dp(4));
            col.addView(lblHw);

            LinearLayout camRow = new LinearLayout(this);
            camRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
            crLp.bottomMargin = dp(4);
            camRow.setLayoutParams(crLp);
            for (int i = 0; i < hwCams.size(); i++) {
                final int cIdx = i;
                final LiveCameraController.CameraInfo ci = hwCams.get(i);
                boolean isSel = (selected360CamIdx == cIdx && (stitchConfig.sourceMode == StitchConfig.SRC_CAMERA2 || stitchConfig.sourceMode == StitchConfig.SRC_AUTO));
                Button bc = makeBtn("Câm #" + ci.id + " (" + ci.bestSize.getWidth() + "×" + ci.bestSize.getHeight() + ")",
                        isSel ? GREEN : BTN, isSel ? BG : TXT1);
                bc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
                bc.setLayoutParams(lpWeight(1f, i == 0 ? 0 : 4));
                bc.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        selected360CamIdx = cIdx;
                        stitchConfig.sourceMode = StitchConfig.SRC_CAMERA2;
                        stitchConfig.save(MainActivity.this);
                        startStitchFeedFor360();
                        rebuildCalibDrawer();
                    }
                });
                camRow.addView(bc);
            }
            col.addView(camRow);
        }

        // Calibration Sliders (Real-time GPU Uniforms!)
        addStitchSlider(col, "Desdistorção Fisheye (k1)", Math.round(stitchConfig.fisheyeK1 * 100), 75,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.fisheyeK1 = p / 100f;
                        applyStitchConfigLive();
                        return String.format(Locale.US, "%.2f", stitchConfig.fisheyeK1);
                    }
                });

        addStitchSlider(col, "Escala IPM (Zoom Vista Aérea)", Math.round((stitchConfig.ipmScale - 0.60f) * 100), 100,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.ipmScale = 0.60f + p / 100f;
                        applyStitchConfigLive();
                        return String.format(Locale.US, "%.2fx", stitchConfig.ipmScale);
                    }
                });

        addStitchSlider(col, "Suavização de Costura (Seam Blend)", Math.round((stitchConfig.seamBlend - 0.04f) * 100), 32,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.seamBlend = 0.04f + p / 100f;
                        applyStitchConfigLive();
                        return Math.round(stitchConfig.seamBlend * 100) + "%";
                    }
                });

        addStitchSlider(col, "Curvatura Tigela 3D (Bowl)", Math.round((stitchConfig.bowlHeight - 0.40f) * 50), 90,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.bowlHeight = 0.40f + p / 50f;
                        applyStitchConfigLive();
                        return String.format(Locale.US, "%.2f", stitchConfig.bowlHeight);
                    }
                });

        addStitchSlider(col, "Brilho / Equalização", Math.round((stitchConfig.exposureGain - 0.70f) * 100), 75,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.exposureGain = 0.70f + p / 100f;
                        applyStitchConfigLive();
                        return String.format(Locale.US, "%.2fx", stitchConfig.exposureGain);
                    }
                });

        addStitchSlider(col, "Recorte Bordas das Lentes", Math.round(stitchConfig.cropMargin * 100), 14,
                new SliderCb() {
                    @Override public String onVal(int p) {
                        stitchConfig.cropMargin = p / 100f;
                        applyStitchConfigLive();
                        return p + "%";
                    }
                });

        // Bottom actions: Layout Mode (1x4 K4811 / 2x2 DVR) + Camera Order + Mirror/Flip + Reset
        LinearLayout layRow = new LinearLayout(this);
        layRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        llp.topMargin = dp(8);
        layRow.setLayoutParams(llp);

        Button bLay = makeBtn("Formato: " + stitchConfig.getLayoutModeLabel(), BTN, GREEN);
        bLay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bLay.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.45f));
        bLay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.layoutMode = (stitchConfig.layoutMode + 1) % 4;
                applyStitchConfigLive();
                rebuildCalibDrawer();
            }
        });

        Button bFlip = makeBtn(stitchConfig.flipVertical ? "Inverter V: ON" : "Inverter V",
                stitchConfig.flipVertical ? AMBER : BTN, stitchConfig.flipVertical ? BG : TXT1);
        bFlip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bFlip.setLayoutParams(lpWeight(0.85f, 6));
        bFlip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.flipVertical = !stitchConfig.flipVertical;
                applyStitchConfigLive();
                rebuildCalibDrawer();
            }
        });
        layRow.addView(bLay);
        layRow.addView(bFlip);
        col.addView(layRow);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        flp.topMargin = dp(6);
        foot.setLayoutParams(flp);

        Button bQuad = makeBtn(stitchConfig.getQuadPresetLabel(), BTN, ACCENT);
        bQuad.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bQuad.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.45f));
        bQuad.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.quadPreset = (stitchConfig.quadPreset + 1) % 4;
                applyStitchConfigLive();
                rebuildCalibDrawer();
            }
        });

        Button bReset = makeBtn("Resetar", BTN, AMBER);
        bReset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bReset.setLayoutParams(lpWeight(0.75f, 6));
        bReset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.resetDefaults();
                applyStitchConfigLive();
                rebuildCalibDrawer();
                Toast.makeText(MainActivity.this, "Calibração Image Stitching restaurada!", Toast.LENGTH_SHORT).show();
            }
        });

        foot.addView(bQuad);
        foot.addView(bReset);
        col.addView(foot);

        // Reverse Gear Automation (K4811 ACTION_BACKCAR_STATE_CHANGE)
        TextView lblRev = new TextView(this);
        lblRev.setText("ACIONAMENTO AUTOMÁTICO PELA MARCHA RÉ (K4811)");
        lblRev.setTextColor(AMBER);
        lblRev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lblRev.setTypeface(null, Typeface.BOLD);
        lblRev.setPadding(0, dp(10), 0, dp(4));
        col.addView(lblRev);

        LinearLayout revRow = new LinearLayout(this);
        revRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        revRow.setLayoutParams(rvLp);

        Button bRevOn = makeBtn(stitchConfig.autoOpenOnReverse ? "Abrir na Ré: ON" : "Abrir na Ré: OFF",
                stitchConfig.autoOpenOnReverse ? GREEN : BTN, stitchConfig.autoOpenOnReverse ? BG : TXT1);
        bRevOn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bRevOn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bRevOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.autoOpenOnReverse = !stitchConfig.autoOpenOnReverse;
                stitchConfig.save(MainActivity.this);
                rebuildCalibDrawer();
                Toast.makeText(MainActivity.this,
                        stitchConfig.autoOpenOnReverse ? "RegisCar 360 abrirá automaticamente na Ré!" : "Abertura automática na Ré desativada",
                        Toast.LENGTH_SHORT).show();
            }
        });

        Button bRevFront = makeBtn(stitchConfig.reverseExitFrontSec > 0 ? "Sair Ré: Frente 5s" : "Sair Ré: Voltar Já",
                BTN, ACCENT);
        bRevFront.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bRevFront.setLayoutParams(lpWeight(1.1f, 5));
        bRevFront.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.reverseExitFrontSec = (stitchConfig.reverseExitFrontSec > 0) ? 0 : 5;
                stitchConfig.save(MainActivity.this);
                rebuildCalibDrawer();
            }
        });

        Button bRevTest = makeBtn("Testar Ré", Color.parseColor("#3B161A"), RED);
        bRevTest.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bRevTest.setLayoutParams(lpWeight(0.8f, 5));
        bRevTest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openedByReverse = false;
                applyReverseGearState(!inReverseMode);
            }
        });

        revRow.addView(bRevOn);
        revRow.addView(bRevFront);
        revRow.addView(bRevTest);
        col.addView(revRow);

        // Turn-Signal & Hazard Side Cameras on Launcher Home & Cockpit (12V Trigger Wire & CANBUS!)
        TextView lblTurn = new TextView(this);
        lblTurn.setText("CÂMERAS NAS SETAS & PISCA-ALERTA (SINAL 12V / CANBUS → HOME & COCKPIT)");
        lblTurn.setTextColor(ACCENT);
        lblTurn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lblTurn.setTypeface(null, Typeface.BOLD);
        lblTurn.setPadding(0, dp(10), 0, dp(4));
        col.addView(lblTurn);

        LinearLayout turnRow1 = new LinearLayout(this);
        turnRow1.setOrientation(LinearLayout.HORIZONTAL);
        turnRow1.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        Button bTurnOn = makeBtn(stitchConfig.turnSignalCameraOnLauncher ? "Câm. nas Setas: ON" : "Câm. nas Setas: OFF",
                stitchConfig.turnSignalCameraOnLauncher ? GREEN : BTN, stitchConfig.turnSignalCameraOnLauncher ? BG : TXT1);
        bTurnOn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bTurnOn.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f));
        bTurnOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.turnSignalCameraOnLauncher = !stitchConfig.turnSignalCameraOnLauncher;
                stitchConfig.save(MainActivity.this);
                rebuildCalibDrawer();
                Toast.makeText(MainActivity.this,
                        stitchConfig.turnSignalCameraOnLauncher
                                ? "Câmeras laterais ATIVADAS nas setas e pisca-alerta (Home & Cockpit)!"
                                : "Câmeras nas setas desativadas na Launcher.",
                        Toast.LENGTH_LONG).show();
            }
        });

        String holdLbl = String.format(Locale.US, "Hold 12V: %.1fs", stitchConfig.turnSignalHoldMs / 1000.0);
        Button bTurnHold = makeBtn(holdLbl, BTN, ACCENT);
        bTurnHold.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bTurnHold.setLayoutParams(lpWeight(0.95f, 5));
        bTurnHold.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.turnSignalHoldMs = (stitchConfig.turnSignalHoldMs <= 1500) ? 2000
                        : (stitchConfig.turnSignalHoldMs <= 2000 ? 3000 : 1500);
                stitchConfig.save(MainActivity.this);
                rebuildCalibDrawer();
            }
        });

        Button bTurnOem = makeBtn(stitchConfig.turnSignalSuppressOem ? "Ocultar 360 Orig: ON" : "Ocultar 360 Orig: OFF",
                stitchConfig.turnSignalSuppressOem ? Color.parseColor("#113247") : BTN, ACCENT);
        bTurnOem.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        bTurnOem.setLayoutParams(lpWeight(1.1f, 5));
        bTurnOem.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.turnSignalSuppressOem = !stitchConfig.turnSignalSuppressOem;
                stitchConfig.save(MainActivity.this);
                rebuildCalibDrawer();
            }
        });
        turnRow1.addView(bTurnOn);
        turnRow1.addView(bTurnHold);
        turnRow1.addView(bTurnOem);
        col.addView(turnRow1);

        // Live test buttons for Left / Right / Hazard directly on Launcher Home!
        LinearLayout turnTestRow = new LinearLayout(this);
        turnTestRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams ttrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        ttrLp.topMargin = dp(5);
        turnTestRow.setLayoutParams(ttrLp);

        Button bTestL = makeBtn("◀ Testar Esq.", BTN, GREEN);
        bTestL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bTestL.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bTestL.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fireTurnSignalTestOnLauncher(1); }
        });

        Button bTestR = makeBtn("Testar Dir. ▶", BTN, GREEN);
        bTestR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bTestR.setLayoutParams(lpWeight(1f, 5));
        bTestR.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fireTurnSignalTestOnLauncher(2); }
        });

        Button bTestH = makeBtn("⚠ Pisca-Alerta", Color.parseColor("#2A2210"), AMBER);
        bTestH.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bTestH.setLayoutParams(lpWeight(1.1f, 5));
        bTestH.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { fireTurnSignalTestOnLauncher(3); }
        });

        turnTestRow.addView(bTestL);
        turnTestRow.addView(bTestR);
        turnTestRow.addView(bTestH);
        col.addView(turnTestRow);

        sv.addView(col);
        calibDrawerHolder.addView(sv);
    }

    private void fireTurnSignalTestOnLauncher(final int sigState) {
        if (!stitchConfig.turnSignalCameraOnLauncher) {
            stitchConfig.turnSignalCameraOnLauncher = true;
            stitchConfig.save(this);
        }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception ignored) {}
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    Intent i = new Intent("com.regiscar.action.TEST_TURN_SIGNAL");
                    i.putExtra("extra_turnsignals", sigState);
                    i.putExtra("duration_ms", 7000);
                    sendBroadcast(i);
                } catch (Exception ignored) {}
            }
        }, 450);
    }

    private interface SliderCb {
        String onVal(int progress);
    }

    private void addStitchSlider(LinearLayout parent, String title, int cur, int max, final SliderCb cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(4);
        row.setLayoutParams(rlp);

        TextView lbl = new TextView(this);
        lbl.setText(title);
        lbl.setTextColor(TXT1);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(lbl);

        final TextView val = new TextView(this);
        val.setTextColor(ACCENT);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        val.setTypeface(null, Typeface.BOLD);
        row.addView(val);
        parent.addView(row);

        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        int clamped = Math.max(0, Math.min(max, cur));
        sb.setProgress(clamped);
        val.setText(cb.onVal(clamped));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) val.setText(cb.onVal(progress));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(sb);
    }

    private void applyStitchConfigLive() {
        stitchConfig.save(this);
        if (car3dView != null) {
            car3dView.setStitchConfig(stitchConfig);
            car3dView.setRealisticCarMode(stitchConfig.useRealisticCar);
        }
    }

    private void startStitchFeedFor360() {
        if (car3dView == null) return;
        int mode = stitchConfig.sourceMode;
        // TURBO GUARD: if Camera2 or AVM Bridge is ALREADY open/opening on this SurfaceTexture, never close & reopen it!
        if ((mode == StitchConfig.SRC_AUTO || mode == StitchConfig.SRC_CAMERA2)
                && liveCam != null && liveCam.isOpenOrOpeningFor(stitchOesTexture)) {
            return;
        }
        if ((mode == StitchConfig.SRC_AUTO || mode == StitchConfig.SRC_AVM_AMAP)
                && avmBridge != null && avmBridge.isStreaming()) {
            return;
        }

        ui.removeCallbacks(avmAutoTimeoutTask);
        ui.removeCallbacks(camFastRetryTask);
        stopBg360Feed();
        autoFallbackTriedAvm = false;
        camInUseRetryCount = 0;
        car3dView.setStitchConfig(stitchConfig);

        if (mode == StitchConfig.SRC_STUDIO) {
            car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_NONE);
            update360FeedBadge("○ Estúdio 3D • Toque em ⚙ Stitch p/ câmeras", false);
            return;
        }
        if (mode == StitchConfig.SRC_DEMO_2X2) {
            car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_DEMO_2X2);
            update360FeedBadge("● STITCHING 360° • Simulador Fisheye 2×2 (4 Câm.)", true);
            return;
        }
        if (mode == StitchConfig.SRC_DVR_2X2) {
            startDvrStitchFeed();
            return;
        }
        if (mode == StitchConfig.SRC_AVM_AMAP) {
            startAvmBridgeFor360();
            return;
        }
        if (mode == StitchConfig.SRC_CAMERA2) {
            startCamera2StitchFeed(false);
            return;
        }

        // SRC_AUTO: 1) Try Direct Camera2 2x2 Grid -> 2) AVM AMapService Bridge -> 3) USB DVR 2x2 -> 4) Studio
        startCamera2StitchFeed(true);
    }

    private void startCamera2StitchFeed(boolean allowFallback) {
        List<LiveCameraController.CameraInfo> cams = liveCam.enumerateCamerasCached(false);
        if (!cams.isEmpty() && stitchOesTexture != null) {
            int idx = Math.max(0, Math.min(selected360CamIdx, cams.size() - 1));
            LiveCameraController.CameraInfo ci = cams.get(idx);
            if (car3dView != null) {
                int autoLay = ci.isVerticalStack ? StitchBowlRenderer.OES_LAYOUT_1X4
                        : (ci.isQuad2x2 ? StitchBowlRenderer.OES_LAYOUT_2X2 : StitchBowlRenderer.OES_LAYOUT_SINGLE);
                car3dView.setOesAutoLayout(autoLay);
            }
            update360FeedBadge("Conectando " + ci.details + "...", false);
            liveCam.openCameraToSurfaceTexture(ci, stitchOesTexture);
        } else if (allowFallback) {
            autoFallbackTriedAvm = true;
            startAvmBridgeFor360();
        } else {
            if (car3dView != null) car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_NONE);
            update360FeedBadge("Nenhuma câmera Camera2 livre • tente AVM Bridge", false);
        }
    }

    private void startAvmBridgeFor360() {
        update360FeedBadge("Conectando AVM Ao Vivo (com.ivicar.avm Bridge)...", false);
        boolean boundOk = avmBridge != null && avmBridge.connect();
        if (stitchConfig.sourceMode == StitchConfig.SRC_AUTO) {
            if (!boundOk) {
                fallbackAfterLiveUnavailable();
            } else {
                ui.removeCallbacks(avmAutoTimeoutTask);
                ui.postDelayed(avmAutoTimeoutTask, 1200);
            }
        } else if (!boundOk) {
            if (car3dView != null) car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_NONE);
        }
    }

    private void fallbackAfterLiveUnavailable() {
        if (avmBridge != null) avmBridge.disconnect();
        if (!scanResult.videos.isEmpty() && stitchOesTexture != null) {
            startDvrStitchFeed();
        } else {
            if (car3dView != null) car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_NONE);
            update360FeedBadge("○ Sem câmera ao vivo • Toque em ⚙ Stitch p/ Teste 2×2", false);
        }
    }

    private void startDvrStitchFeed() {
        if (scanResult.videos.isEmpty() || stitchOesTexture == null) {
            if (car3dView != null) car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_NONE);
            update360FeedBadge("Nenhum vídeo DVR 2×2 no USB • use Teste Fisheye 2×2", false);
            return;
        }
        try {
            DvrScanner.MediaEntry latest = scanResult.videos.get(0);
            bgDvrPlayer = new MediaPlayer();
            bgDvrPlayer.setDataSource(latest.file.getAbsolutePath());
            stitchDvrSurface = new Surface(stitchOesTexture);
            bgDvrPlayer.setSurface(stitchDvrSurface);
            bgDvrPlayer.setLooping(true);
            bgDvrPlayer.setVolume(0f, 0f);
            bgDvrPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    mp.start();
                    if (car3dView != null) {
                        car3dView.setOesAutoLayout(StitchBowlRenderer.OES_LAYOUT_2X2); // USB DVR MP4 is 2x2 grid (TL=F, TR=R, BL=B, BR=L)
                        car3dView.setStitchFeedMode(StitchBowlRenderer.FEED_OES_2X2);
                    }
                }
            });
            bgDvrPlayer.prepareAsync();
            update360FeedBadge("● STITCHING 360° • DVR 4-Câm (" + latest.dateFolder + " " + latest.timeLabel + ")", true);
        } catch (Exception e) {
            update360FeedBadge("Erro DVR Stitching: " + e.getMessage(), false);
        }
    }

    private void stopBg360Feed() {
        if (liveCam != null) liveCam.closeCamera();
        if (avmBridge != null) avmBridge.disconnect();
        if (bgDvrPlayer != null) {
            try { bgDvrPlayer.stop(); } catch (Exception ignored) {}
            try { bgDvrPlayer.release(); } catch (Exception ignored) {}
            bgDvrPlayer = null;
        }
        if (stitchDvrSurface != null) {
            try { stitchDvrSurface.release(); } catch (Exception ignored) {}
            stitchDvrSurface = null;
        }
    }

    private void open360CarPickerDialog() {
        final List<CarProfileSync.Car3DProfile> allCars = CarProfileSync.getAllAvailableProfiles();
        final int[] filterBody = new int[]{-1}; // -1=Todos, -2=Personalizados, 0..5=bodyType
        final String[] searchText = new String[]{""};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0B1018"));
        root.setPadding(dp(14), dp(12), dp(14), dp(10));

        // Search bar
        EditText etSearch = new EditText(this);
        etSearch.setHint("Pesquisar carro na Garagem 360 (" + allCars.size() + " modelos)...");
        etSearch.setHintTextColor(Color.parseColor("#7D8FA6"));
        etSearch.setTextColor(Color.WHITE);
        etSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        etSearch.setSingleLine(true);
        etSearch.setPadding(dp(12), dp(8), dp(12), dp(8));
        etSearch.setBackground(makeRounded(Color.parseColor("#131B27"), Color.parseColor("#25364C"), 10, 1));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        slp.bottomMargin = dp(8);
        etSearch.setLayoutParams(slp);
        root.addView(etSearch);

        // Category filter pills
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(filterRow);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        flp.bottomMargin = dp(8);
        hsv.setLayoutParams(flp);
        root.addView(hsv);

        final TextView tvCount = new TextView(this);
        tvCount.setTextColor(Color.parseColor("#8CA0B8"));
        tvCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvCount.setPadding(dp(2), 0, 0, dp(6));
        root.addView(tvCount);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)));
        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        root.addView(sv);

        final int[] catValues = new int[]{
                -1, CarProfileSync.BODY_HATCH, CarProfileSync.BODY_SUV, CarProfileSync.BODY_SUV_COUPE,
                CarProfileSync.BODY_SEDAN, CarProfileSync.BODY_PICKUP, CarProfileSync.BODY_COUPE, -2
        };
        final String[] catLabels = new String[]{
                "Todos", "Hatch", "SUV", "SUV Coupé", "Sedan", "Picape", "GT", "Personalizados"
        };
        final TextView[] catBtns = new TextView[catValues.length];

        final Runnable[] renderListRef = new Runnable[1];
        renderListRef[0] = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < catBtns.length; i++) {
                    if (catBtns[i] == null) continue;
                    boolean sel = (catValues[i] == filterBody[0]);
                    catBtns[i].setBackground(makeRounded(
                            sel ? Color.parseColor("#113247") : Color.parseColor("#151E2B"),
                            sel ? Color.parseColor("#00D4FF") : Color.parseColor("#243347"), 14, 1));
                    catBtns[i].setTextColor(sel ? Color.parseColor("#00D4FF") : Color.parseColor("#9DB2CA"));
                }
                listBox.removeAllViews();
                String q = searchText[0].toLowerCase(Locale.ROOT);
                String activeId = activeCarProfile != null ? activeCarProfile.id : "";
                int shown = 0;

                for (final CarProfileSync.Car3DProfile p : allCars) {
                    if (filterBody[0] == -2 && !p.isCustomGarage) continue;
                    if (filterBody[0] >= 0 && p.bodyType != filterBody[0]) continue;
                    if (!q.isEmpty()) {
                        String hay = (p.name + " " + p.subtitle + " " + p.getBodyLabel()).toLowerCase(Locale.ROOT);
                        if (!hay.contains(q)) continue;
                    }
                    shown++;
                    boolean isSel = p.id != null && p.id.equals(activeId);
                    boolean isFitReal = CarProfileSync.hasRealisticPack(p);

                    LinearLayout row = new LinearLayout(MainActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(12), dp(9), dp(12), dp(9));
                    row.setBackground(makeRounded(
                            isSel ? Color.parseColor("#11293D") : Color.parseColor("#131B27"),
                            isSel ? Color.parseColor("#00D4FF") : Color.parseColor("#223044"), 10, isSel ? 2 : 1));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(6);
                    row.setLayoutParams(rlp);

                    // Paint color swatch circle
                    View swatch = new View(MainActivity.this);
                    GradientDrawable sgd = new GradientDrawable();
                    sgd.setShape(GradientDrawable.OVAL);
                    sgd.setColor(p.paintColor);
                    sgd.setStroke(dp(2), Color.parseColor("#94A3B8"));
                    swatch.setBackground(sgd);
                    LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(28), dp(28));
                    swLp.rightMargin = dp(12);
                    swatch.setLayoutParams(swLp);
                    row.addView(swatch);

                    LinearLayout info = new LinearLayout(MainActivity.this);
                    info.setOrientation(LinearLayout.VERTICAL);
                    info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    TextView nm = new TextView(MainActivity.this);
                    nm.setText(p.name + (isSel ? "  ✓" : ""));
                    nm.setTextColor(isSel ? Color.parseColor("#00D4FF") : Color.WHITE);
                    nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                    nm.setTypeface(null, Typeface.BOLD);
                    info.addView(nm);

                    TextView sub = new TextView(MainActivity.this);
                    sub.setText(p.getBodyLabel() + (TextUtils.isEmpty(p.subtitle) ? "" : (" • " + p.subtitle)));
                    sub.setTextColor(Color.parseColor("#8CA0B8"));
                    sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    sub.setSingleLine(true);
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    info.addView(sub);
                    row.addView(info);

                    // Mode badge
                    String badgeTxt = isFitReal ? "★ Realista + 3D" : (p.isCustomGarage ? "Garagem 3D" : "3D + Placa");
                    int badgeColor = isFitReal ? Color.parseColor("#2EE59D") : Color.parseColor("#00D4FF");
                    TextView bdg = new TextView(MainActivity.this);
                    bdg.setText(badgeTxt);
                    bdg.setTextColor(badgeColor);
                    bdg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                    bdg.setTypeface(null, Typeface.BOLD);
                    bdg.setPadding(dp(8), dp(4), dp(8), dp(4));
                    bdg.setBackground(makeRounded(Color.parseColor("#0D1520"), badgeColor, 8, 1));
                    row.addView(bdg);

                    row.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            activeCarProfile = p;
                            CarProfileSync.saveActiveCarProfile(activeCarProfile);
                            if (car3dView != null) car3dView.setCarProfile(activeCarProfile);
                            if (calibOverlayView != null) {
                                calibOverlayView.setShowRealisticTopCar(hasRealisticPackForActiveCar());
                                calibOverlayView.setRealisticCarSetId(getActiveRealisticSetId());
                                calibOverlayView.setPaintColorId(activeCarProfile.paintColorId);
                            }
                            rebuild360BottomDock();
                            update360HudLabel();
                            Toast.makeText(MainActivity.this, "Modelo 360 atualizado: " + activeCarProfile.name, Toast.LENGTH_SHORT).show();
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                        }
                    });
                    listBox.addView(row);
                }
                tvCount.setText("Exibindo " + shown + " de " + allCars.size() + " modelos sincronizados com a Garagem (inclui carros personalizados)");
                if (shown == 0) {
                    TextView emp = new TextView(MainActivity.this);
                    emp.setText("Nenhum modelo encontrado para esse filtro.");
                    emp.setTextColor(Color.parseColor("#8CA0B8"));
                    emp.setGravity(Gravity.CENTER);
                    emp.setPadding(dp(12), dp(28), dp(12), dp(28));
                    listBox.addView(emp);
                }
            }
        };

        for (int i = 0; i < catValues.length; i++) {
            final int val = catValues[i];
            TextView b = new TextView(this);
            b.setText(catLabels[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            b.setTypeface(null, Typeface.BOLD);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(12), dp(5), dp(12), dp(5));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            bp.rightMargin = dp(6);
            b.setLayoutParams(bp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    filterBody[0] = val;
                    renderListRef[0].run();
                }
            });
            catBtns[i] = b;
            filterRow.addView(b);
        }

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchText[0] = s == null ? "" : s.toString().trim();
                renderListRef[0].run();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        renderListRef[0].run();

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Garagem 360° (" + allCars.size() + " carros sincronizados)")
                .setView(root)
                .setNeutralButton("🎨 Trocar Cor (13 cores)", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        open360ColorPickerDialog();
                    }
                })
                .setNegativeButton("Fechar", null)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
    }

    private void open360ColorPickerDialog() {
        final List<RealisticCarRecolorer.PaintColorOption> opts = RealisticCarRecolorer.getColorOptions();
        String[] labels = new String[opts.size()];
        String curCid = activeCarProfile != null ? activeCarProfile.paintColorId : RealisticCarRecolorer.COLOR_ORIGINAL;
        for (int i = 0; i < opts.size(); i++) {
            RealisticCarRecolorer.PaintColorOption o = opts.get(i);
            labels[i] = o.name + (o.id.equalsIgnoreCase(curCid) ? "   [ATUAL]" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("Cor da Pintura (Realista & 3D) — " + (activeCarProfile != null ? activeCarProfile.name : "Carro"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        RealisticCarRecolorer.PaintColorOption chosen = opts.get(which);
                        if (activeCarProfile != null) {
                            activeCarProfile = activeCarProfile.withPaintColorId(chosen.id);
                            CarProfileSync.saveActiveCarProfile(activeCarProfile);
                            if (car3dView != null) car3dView.setCarProfile(activeCarProfile);
                            if (calibOverlayView != null) calibOverlayView.setPaintColorId(activeCarProfile.paintColorId);
                            update360HudLabel();
                            Toast.makeText(MainActivity.this, "Cor aplicada no 360°: " + chosen.name, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void rescanMediaAsync() {
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final DvrScanner.ScanResult res = DvrScanner.scanAll();
                scanResult = res;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (selectedDate.isEmpty() && !res.videoDates.isEmpty()) {
                            selectedDate = res.videoDates.get(0);
                        }
                        if (activeTab == TAB_DVR) {
                            refreshDvrListUi();
                        } else if (activeTab == TAB_PHOTOS) {
                            renderPhotosTab();
                        } else if (activeTab == TAB_360 && !res.videos.isEmpty()
                                && stitchConfig != null
                                && stitchConfig.sourceMode == StitchConfig.SRC_AUTO
                                && !lastFeedBadgeLive && stitchOesTexture != null) {
                            // If live camera wasn't active yet and USB DVR videos just finished scanning, start real 4-cam DVR stitching!
                            startDvrStitchFeed();
                        }
                    }
                });
            }
        });
    }

    // =========================================================================
    // TAB 1: INTERACTIVE 4-CORNER IMAGE STITCHING CALIBRATION LAB (FRONT + LEFT)
    // =========================================================================
    private void renderCalibStitchTab() {
        // Ensure active camera is visible in current mask
        if ((stitchConfig.calibCamMask & (1 << calibSelectedCam)) == 0) {
            for (int c = 0; c < 4; c++) {
                if ((stitchConfig.calibCamMask & (1 << c)) != 0) {
                    calibSelectedCam = c;
                    break;
                }
            }
        }

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // LEFT STAGE (61%): Big 1:1 Orthographic Top-Down Stitching View + Draggable 4-Corner Handles!
        FrameLayout stage = new FrameLayout(this);
        stage.setBackground(makeRounded(Color.BLACK, STROKE, 14, 1));
        stage.setPadding(dp(2), dp(2), dp(2), dp(2));
        stage.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.61f));

        calibGlView = new StitchCalibGlView(this);
        calibGlView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        calibGlView.setStitchConfig(stitchConfig);
        calibGlView.setSurfaceReadyListener(new StitchCalibGlView.SurfaceReadyListener() {
            @Override public void onCalibSurfaceTextureReady(SurfaceTexture st) {
                calibOesTexture = st;
                startStitchFeedForCalib();
            }
        });
        stage.addView(calibGlView);

        calibOverlayView = new StitchHandlesOverlayView(this);
        calibOverlayView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        calibOverlayView.setConfig(stitchConfig);
        calibOverlayView.setShowRealisticTopCar(hasRealisticPackForActiveCar());
        calibOverlayView.setRealisticCarSetId(getActiveRealisticSetId());
        if (activeCarProfile != null) {
            calibOverlayView.setPaintColorId(activeCarProfile.paintColorId);
        }
        calibOverlayView.setSelection(calibSelectedCam, calibSelectedCorner);
        calibOverlayView.setListener(new StitchHandlesOverlayView.HandleListener() {
            @Override public void onSelectionChanged(int camIdx, int cornerIdx) {
                boolean camChanged = (calibSelectedCam != camIdx);
                calibSelectedCam = camIdx;
                calibSelectedCorner = cornerIdx;
                if (camChanged) {
                    rebuildCalibControlPanel();
                } else {
                    refreshCalibLiveValuesUi();
                }
            }

            @Override public void onQuadMoved(int camIdx, int cornerIdx, boolean finished) {
                calibSelectedCam = camIdx;
                calibSelectedCorner = cornerIdx;
                if (calibGlView != null) calibGlView.setStitchConfig(stitchConfig);
                refreshCalibLiveValuesUi();
                if (finished) {
                    stitchConfig.useQuadHomography = true;
                    stitchConfig.save(MainActivity.this);
                }
            }
        });
        stage.addView(calibOverlayView);

        // Bottom-Right Legend Pill (keeps top-left F0/E1 handles 100% unobstructed!)
        TextView tvLegend = new TextView(this);
        tvLegend.setText("Arraste cantos (F/T/E/D) ou losangos das arestas");
        tvLegend.setTextColor(TXT2);
        tvLegend.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        tvLegend.setTypeface(null, Typeface.BOLD);
        tvLegend.setPadding(dp(8), dp(4), dp(8), dp(4));
        tvLegend.setBackground(makeRounded(Color.parseColor("#CC0A0E14"), STROKE, 8, 1));
        FrameLayout.LayoutParams lgLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        lgLp.rightMargin = dp(8);
        lgLp.bottomMargin = dp(8);
        tvLegend.setLayoutParams(lgLp);
        stage.addView(tvLegend);

        // Bottom-Left Feed Status Badge (tap to cycle Camera / DVR / Demo 2x2)
        tvCalibFeedBadge = new TextView(this);
        tvCalibFeedBadge.setText("Conectando câmeras 360°...");
        tvCalibFeedBadge.setTextColor(AMBER);
        tvCalibFeedBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvCalibFeedBadge.setTypeface(null, Typeface.BOLD);
        tvCalibFeedBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        tvCalibFeedBadge.setBackground(makeRounded(Color.parseColor("#D80A0E14"), STROKE, 10, 1));
        FrameLayout.LayoutParams fbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        fbLp.leftMargin = dp(8);
        fbLp.bottomMargin = dp(8);
        tvCalibFeedBadge.setLayoutParams(fbLp);
        tvCalibFeedBadge.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Quick source cycle: Auto -> Camera2 -> DVR 2x2 -> Demo 2x2
                if (stitchConfig.sourceMode == StitchConfig.SRC_DEMO_2X2) stitchConfig.sourceMode = StitchConfig.SRC_AUTO;
                else if (stitchConfig.sourceMode == StitchConfig.SRC_AUTO) stitchConfig.sourceMode = StitchConfig.SRC_CAMERA2;
                else if (stitchConfig.sourceMode == StitchConfig.SRC_CAMERA2) stitchConfig.sourceMode = StitchConfig.SRC_DVR_2X2;
                else stitchConfig.sourceMode = StitchConfig.SRC_DEMO_2X2;
                stitchConfig.save(MainActivity.this);
                startStitchFeedForCalib();
            }
        });
        stage.addView(tvCalibFeedBadge);

        split.addView(stage);

        // RIGHT PANEL (39%): Precision X/Y Controls, Camera Mask, Overlap Mode & Magic Numbers
        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.39f);
        svLp.leftMargin = dp(10);
        sv.setLayoutParams(svLp);
        sv.setBackground(makeRounded(CARD, STROKE, 14, 1));
        sv.setPadding(dp(10), dp(8), dp(10), dp(8));

        calibPanelContainer = new LinearLayout(this);
        calibPanelContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(calibPanelContainer);
        split.addView(sv);

        contentFrame.addView(split);
        rebuildCalibControlPanel();
    }

    private void updateCalibFeedBadge(String txt, boolean live) {
        if (tvCalibFeedBadge != null) {
            tvCalibFeedBadge.setText(txt);
            tvCalibFeedBadge.setTextColor(live ? GREEN : AMBER);
            tvCalibFeedBadge.setBackground(makeRounded(Color.parseColor("#D80A0E14"), live ? GREEN : STROKE, 10, 1));
        }
    }

    private void startStitchFeedForCalib() {
        stopBg360Feed();
        if (calibGlView == null) return;
        calibGlView.setStitchConfig(stitchConfig);

        int mode = stitchConfig.sourceMode;
        if (mode == StitchConfig.SRC_DEMO_2X2) {
            calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_DEMO_2X2);
            updateCalibFeedBadge("● Teste Fisheye 2×2 (toque p/ trocar fonte)", true);
            return;
        }
        if (mode == StitchConfig.SRC_DVR_2X2) {
            startDvrFeedForCalib();
            return;
        }

        // Try real Camera2 first (K4811 Câm #1 1280x2880 1x4 is automatically sorted first!)
        List<LiveCameraController.CameraInfo> cams = liveCam.enumerateCameras();
        if (!cams.isEmpty() && calibOesTexture != null) {
            int idx = Math.max(0, Math.min(selected360CamIdx, cams.size() - 1));
            LiveCameraController.CameraInfo ci = cams.get(idx);
            int autoLay = ci.isVerticalStack ? StitchBowlRenderer.OES_LAYOUT_1X4
                    : (ci.isQuad2x2 ? StitchBowlRenderer.OES_LAYOUT_2X2 : StitchBowlRenderer.OES_LAYOUT_SINGLE);
            if (mode == StitchConfig.SRC_AUTO && autoLay == StitchBowlRenderer.OES_LAYOUT_SINGLE
                    && stitchConfig.layoutMode == StitchConfig.LAYOUT_AUTO) {
                // Single-camera emulator fallback -> use 4-cam DVR or Demo 2x2 so user can test Front + Left stitching immediately!
                fallbackCalibToDemoOrDvr();
                return;
            }
            calibGlView.setOesAutoLayout(autoLay);
            updateCalibFeedBadge("Conectando " + ci.details + "...", false);
            liveCam.openCameraToSurfaceTexture(ci, calibOesTexture);
        } else {
            fallbackCalibToDemoOrDvr();
        }
    }

    private void fallbackCalibToDemoOrDvr() {
        if (!scanResult.videos.isEmpty() && calibOesTexture != null) {
            startDvrFeedForCalib();
        } else if (calibGlView != null) {
            calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_DEMO_2X2);
            updateCalibFeedBadge("● Teste Fisheye 2×2 • Sem Câm 4-CH (toque p/ fonte)", true);
        }
    }

    private void startDvrFeedForCalib() {
        if (scanResult.videos.isEmpty() || calibOesTexture == null) {
            if (calibGlView != null) {
                calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_DEMO_2X2);
                updateCalibFeedBadge("● Teste Fisheye 2×2 (sem vídeo DVR USB)", true);
            }
            return;
        }
        try {
            DvrScanner.MediaEntry latest = scanResult.videos.get(0);
            bgDvrPlayer = new MediaPlayer();
            bgDvrPlayer.setDataSource(latest.file.getAbsolutePath());
            stitchDvrSurface = new Surface(calibOesTexture);
            bgDvrPlayer.setSurface(stitchDvrSurface);
            bgDvrPlayer.setLooping(true);
            bgDvrPlayer.setVolume(0f, 0f);
            bgDvrPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    mp.start();
                    if (calibGlView != null) {
                        calibGlView.setOesAutoLayout(StitchBowlRenderer.OES_LAYOUT_2X2);
                        calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_OES_2X2);
                    }
                }
            });
            bgDvrPlayer.prepareAsync();
            updateCalibFeedBadge("● DVR 4-Câm Ao Vivo (" + latest.dateFolder + ")", true);
        } catch (Exception e) {
            if (calibGlView != null) calibGlView.setStitchFeedMode(StitchBowlRenderer.FEED_DEMO_2X2);
            updateCalibFeedBadge("● Teste Fisheye 2×2 (erro DVR)", true);
        }
    }

    private void rebuildCalibControlPanel() {
        if (calibPanelContainer == null) return;
        calibPanelContainer.removeAllViews();

        // 1. Visible Cameras Mask — ALL 4 cameras + ALL 4 diagonal junctions!
        calibPanelContainer.addView(makeCalibSectionLbl("EMENDAS & CÂMERAS VISÍVEIS (4 CÂMERAS)"));
        LinearLayout maskRow = new LinearLayout(this);
        maskRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        mrLp.bottomMargin = dp(6);
        maskRow.setLayoutParams(mrLp);

        final Object[][] presets = new Object[][]{
                {"Todas 4", StitchConfig.MASK_ALL},
                {"Frt+Esq", StitchConfig.MASK_FRONT_LEFT},
                {"Frt+Dir", StitchConfig.MASK_FRONT_RIGHT},
                {"Trás+Esq", StitchConfig.MASK_REAR_LEFT},
                {"Trás+Dir", StitchConfig.MASK_REAR_RIGHT}
        };
        for (int i = 0; i < presets.length; i++) {
            final String lbl = (String) presets[i][0];
            final int m = (Integer) presets[i][1];
            boolean sel = (stitchConfig.calibCamMask == m);
            Button b = makeBtn(lbl, sel ? ACCENT : BTN, sel ? BG : TXT1);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            b.setPadding(dp(2), 0, dp(2), 0);
            b.setLayoutParams(lpWeight(1f, i == 0 ? 0 : 4));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    stitchConfig.calibCamMask = m;
                    if ((m & (1 << calibSelectedCam)) == 0) {
                        for (int c = 0; c < 4; c++) {
                            if ((m & (1 << c)) != 0) { calibSelectedCam = c; break; }
                        }
                    }
                    pushCalibUpdate(true);
                    rebuildCalibControlPanel();
                }
            });
            maskRow.addView(b);
        }
        calibPanelContainer.addView(maskRow);

        // 2. Blend Mode + Grid + Handles toggles
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mdLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        mdLp.bottomMargin = dp(8);
        modeRow.setLayoutParams(mdLp);

        Button bXray = makeBtn(stitchConfig.calibXrayBlend ? "Raio-X 50%" : "Costura Suave",
                stitchConfig.calibXrayBlend ? AMBER : GREEN, BG);
        bXray.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bXray.setLayoutParams(lpWeight(1.25f, 0));
        bXray.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.calibXrayBlend = !stitchConfig.calibXrayBlend;
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });

        Button bGrid = makeBtn(stitchConfig.calibShowGrid ? "Grade: ON" : "Grade: OFF",
                stitchConfig.calibShowGrid ? Color.parseColor("#1D334A") : BTN,
                stitchConfig.calibShowGrid ? ACCENT : TXT2);
        bGrid.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bGrid.setLayoutParams(lpWeight(0.95f, 4));
        bGrid.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.calibShowGrid = !stitchConfig.calibShowGrid;
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });

        Button bHdl = makeBtn(stitchConfig.calibShowHandles ? "Alças: ON" : "Alças: OFF",
                stitchConfig.calibShowHandles ? Color.parseColor("#1D334A") : BTN,
                stitchConfig.calibShowHandles ? ACCENT : TXT2);
        bHdl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bHdl.setLayoutParams(lpWeight(0.95f, 4));
        bHdl.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.calibShowHandles = !stitchConfig.calibShowHandles;
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });

        modeRow.addView(bXray);
        modeRow.addView(bGrid);
        modeRow.addView(bHdl);
        calibPanelContainer.addView(modeRow);

        // 2B. Feather Seam Blend Slider (smooth overlap transition across all 4 junctions!)
        LinearLayout blendRow = new LinearLayout(this);
        blendRow.setOrientation(LinearLayout.HORIZONTAL);
        blendRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        blLp.bottomMargin = dp(6);
        blendRow.setLayoutParams(blLp);

        final TextView tvBlendVal = new TextView(this);
        tvBlendVal.setText(String.format(Locale.US, "Suavizar Emenda: %d%%", Math.round(stitchConfig.seamBlend * 100f)));
        tvBlendVal.setTextColor(stitchConfig.calibXrayBlend ? TXT2 : GREEN);
        tvBlendVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvBlendVal.setTypeface(null, Typeface.BOLD);
        blendRow.addView(tvBlendVal);

        SeekBar sbBlend = new SeekBar(this);
        sbBlend.setMax(32); // 0.04 .. 0.36
        sbBlend.setProgress(Math.max(0, Math.min(32, Math.round((stitchConfig.seamBlend - 0.04f) * 100f))));
        sbBlend.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sbBlend.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                stitchConfig.seamBlend = 0.04f + (progress / 100f);
                if (stitchConfig.calibXrayBlend) {
                    stitchConfig.calibXrayBlend = false;
                }
                tvBlendVal.setText(String.format(Locale.US, "Suavizar Emenda: %d%%", Math.round(stitchConfig.seamBlend * 100f)));
                tvBlendVal.setTextColor(GREEN);
                pushCalibUpdate(false);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });
        blendRow.addView(sbBlend);
        calibPanelContainer.addView(blendRow);

        // 3. Active Camera Selector (Frontal | Esquerda | Traseira | Direita)
        calibPanelContainer.addView(makeCalibSectionLbl("CÂMERA EM EDIÇÃO (4 ARESTAS X / Y)"));
        LinearLayout camRow = new LinearLayout(this);
        camRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        crLp.bottomMargin = dp(6);
        camRow.setLayoutParams(crLp);

        int[] camOrder = new int[]{StitchConfig.CAM_FRONT, StitchConfig.CAM_LEFT, StitchConfig.CAM_REAR, StitchConfig.CAM_RIGHT};
        for (int i = 0; i < camOrder.length; i++) {
            final int c = camOrder[i];
            boolean sel = (calibSelectedCam == c);
            int cCol = StitchHandlesOverlayView.CAM_COLORS[c];
            Button b = makeBtn(StitchConfig.getCameraShortName(c), sel ? cCol : BTN, sel ? BG : cCol);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            b.setLayoutParams(lpWeight(1f, i == 0 ? 0 : 4));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    calibSelectedCam = c;
                    // Auto-enable this camera in the mask if it was hidden
                    if ((stitchConfig.calibCamMask & (1 << c)) == 0) {
                        stitchConfig.calibCamMask |= (1 << c);
                    }
                    pushCalibUpdate(true);
                    rebuildCalibControlPanel();
                }
            });
            camRow.addView(b);
        }
        calibPanelContainer.addView(camRow);

        // 4. 4 Corner / Edge Selector (2x2 grid showing live X, Y for each vertex!)
        int[][] cornerRows = new int[][]{{0, 1}, {3, 2}};
        for (int r = 0; r < 2; r++) {
            LinearLayout cRow = new LinearLayout(this);
            cRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
            rlp.bottomMargin = dp(5);
            cRow.setLayoutParams(rlp);
            for (int col = 0; col < 2; col++) {
                final int pIdx = cornerRows[r][col];
                TextView tv = new TextView(this);
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                tv.setTypeface(null, Typeface.BOLD);
                tv.setLayoutParams(lpWeight(1f, col == 0 ? 0 : 5));
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        calibSelectedCorner = pIdx;
                        if (calibOverlayView != null) calibOverlayView.setSelection(calibSelectedCam, calibSelectedCorner);
                        refreshCalibLiveValuesUi();
                    }
                });
                tvCalibCornerBtns[pIdx] = tv;
                cRow.addView(tv);
            }
            calibPanelContainer.addView(cRow);
        }

        // 5. Fine X / Y Tuning for Selected Corner + Step selector (0.01 / 0.05 / 0.20)
        LinearLayout stepHdr = new LinearLayout(this);
        stepHdr.setOrientation(LinearLayout.HORIZONTAL);
        stepHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28));
        shLp.topMargin = dp(2);
        stepHdr.setLayoutParams(shLp);

        tvCalibActiveHeader = new TextView(this);
        tvCalibActiveHeader.setTextColor(StitchHandlesOverlayView.CAM_COLORS[calibSelectedCam]);
        tvCalibActiveHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvCalibActiveHeader.setTypeface(null, Typeface.BOLD);
        tvCalibActiveHeader.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stepHdr.addView(tvCalibActiveHeader);

        float[] steps = new float[]{0.01f, 0.05f, 0.20f};
        for (int i = 0; i < steps.length; i++) {
            final float st = steps[i];
            boolean sel = Math.abs(calibStepSize - st) < 0.001f;
            TextView pill = makePill(String.format(Locale.US, "±%.2f", st), sel ? ACCENT : BTN, sel ? BG : TXT2);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            pill.setPadding(dp(6), dp(3), dp(6), dp(3));
            addMarginStart(pill, 4);
            pill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    calibStepSize = st;
                    rebuildCalibControlPanel();
                }
            });
            stepHdr.addView(pill);
        }
        calibPanelContainer.addView(stepHdr);

        // Eixo X row: [-] value [+] + SeekBar (-7.50 .. +7.50 => 0..1500)
        LinearLayout xRow = new LinearLayout(this);
        xRow.setOrientation(LinearLayout.HORIZONTAL);
        xRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams xrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        xrLp.topMargin = dp(4);
        xRow.setLayoutParams(xrLp);

        TextView lx = new TextView(this);
        lx.setText("X:");
        lx.setTextColor(ACCENT);
        lx.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lx.setTypeface(null, Typeface.BOLD);
        xRow.addView(lx);

        Button bXm = makeBtn("−", BTN, TXT1);
        bXm.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(32)));
        bXm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeSelectedCorner(-calibStepSize, 0f); }
        });
        LinearLayout.LayoutParams bxmLp = (LinearLayout.LayoutParams) bXm.getLayoutParams();
        bxmLp.leftMargin = dp(6);
        xRow.addView(bXm);

        tvCalibValX = new TextView(this);
        tvCalibValX.setTextColor(TXT1);
        tvCalibValX.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvCalibValX.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCalibValX.setGravity(Gravity.CENTER);
        tvCalibValX.setLayoutParams(new LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT));
        xRow.addView(tvCalibValX);

        Button bXp = makeBtn("+", BTN, TXT1);
        bXp.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(32)));
        bXp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeSelectedCorner(calibStepSize, 0f); }
        });
        xRow.addView(bXp);

        sbCalibX = new SeekBar(this);
        sbCalibX.setMax(1500);
        LinearLayout.LayoutParams sbxLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbxLp.leftMargin = dp(4);
        sbCalibX.setLayoutParams(sbxLp);
        sbCalibX.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingCalibSliders) return;
                stitchConfig.camQuads[calibSelectedCam][calibSelectedCorner * 2] = StitchConfig.clampCoord((progress - 750) / 100f);
                pushCalibUpdate(false);
                refreshCalibLiveValuesUi();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { pushCalibUpdate(true); }
        });
        xRow.addView(sbCalibX);
        calibPanelContainer.addView(xRow);

        // Eixo Y row: [-] value [+] + SeekBar (-7.50 .. +7.50 => 0..1500)
        LinearLayout yRow = new LinearLayout(this);
        yRow.setOrientation(LinearLayout.HORIZONTAL);
        yRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams yrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        yrLp.topMargin = dp(4);
        yRow.setLayoutParams(yrLp);

        TextView ly = new TextView(this);
        ly.setText("Y:");
        ly.setTextColor(GREEN);
        ly.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ly.setTypeface(null, Typeface.BOLD);
        yRow.addView(ly);

        Button bYm = makeBtn("−", BTN, TXT1);
        bYm.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(32)));
        bYm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeSelectedCorner(0f, -calibStepSize); }
        });
        LinearLayout.LayoutParams bymLp = (LinearLayout.LayoutParams) bYm.getLayoutParams();
        bymLp.leftMargin = dp(6);
        yRow.addView(bYm);

        tvCalibValY = new TextView(this);
        tvCalibValY.setTextColor(TXT1);
        tvCalibValY.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvCalibValY.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCalibValY.setGravity(Gravity.CENTER);
        tvCalibValY.setLayoutParams(new LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT));
        yRow.addView(tvCalibValY);

        Button bYp = makeBtn("+", BTN, TXT1);
        bYp.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(32)));
        bYp.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeSelectedCorner(0f, calibStepSize); }
        });
        yRow.addView(bYp);

        sbCalibY = new SeekBar(this);
        sbCalibY.setMax(1500);
        LinearLayout.LayoutParams sbyLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sbyLp.leftMargin = dp(4);
        sbCalibY.setLayoutParams(sbyLp);
        sbCalibY.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingCalibSliders) return;
                stitchConfig.camQuads[calibSelectedCam][calibSelectedCorner * 2 + 1] = StitchConfig.clampCoord((progress - 750) / 100f);
                pushCalibUpdate(false);
                refreshCalibLiveValuesUi();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { pushCalibUpdate(true); }
        });
        yRow.addView(sbCalibY);
        calibPanelContainer.addView(yRow);

        // 6. Whole-Camera Nudge & Lens Distortion (Move all 4 corners / Zoom / k1 / Flip)
        calibPanelContainer.addView(makeCalibSectionLbl("MOVER CÂMERA INTEIRA & LENTE FISHEYE"));
        LinearLayout moveRow = new LinearLayout(this);
        moveRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        mvLp.bottomMargin = dp(5);
        moveRow.setLayoutParams(mvLp);

        String[] mLbls = new String[]{"←", "↑", "↓", "→", "Zoom−", "Zoom+"};
        for (int i = 0; i < mLbls.length; i++) {
            final int act = i;
            Button b = makeBtn(mLbls[i], BTN, i >= 4 ? ACCENT : TXT1);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            b.setPadding(dp(2), 0, dp(2), 0);
            b.setLayoutParams(lpWeight(i >= 4 ? 1.15f : 0.85f, i == 0 ? 0 : 4));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    float step = Math.max(0.05f, calibStepSize);
                    if (act == 0) stitchConfig.translateCameraQuad(calibSelectedCam, -step, 0f);
                    else if (act == 1) stitchConfig.translateCameraQuad(calibSelectedCam, 0f, step);
                    else if (act == 2) stitchConfig.translateCameraQuad(calibSelectedCam, 0f, -step);
                    else if (act == 3) stitchConfig.translateCameraQuad(calibSelectedCam, step, 0f);
                    else if (act == 4) stitchConfig.scaleCameraQuad(calibSelectedCam, 0.96f);
                    else stitchConfig.scaleCameraQuad(calibSelectedCam, 1.04f);
                    pushCalibUpdate(true);
                    refreshCalibLiveValuesUi();
                }
            });
            moveRow.addView(b);
        }
        calibPanelContainer.addView(moveRow);

        // Per-camera Fisheye k1 + Flip X / Flip Y
        LinearLayout lensRow = new LinearLayout(this);
        lensRow.setOrientation(LinearLayout.HORIZONTAL);
        lensRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        lrLp.bottomMargin = dp(5);
        lensRow.setLayoutParams(lrLp);

        tvCalibValK1 = new TextView(this);
        tvCalibValK1.setTextColor(TXT2);
        tvCalibValK1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tvCalibValK1.setTypeface(null, Typeface.BOLD);
        lensRow.addView(tvCalibValK1);

        sbCalibK1 = new SeekBar(this);
        sbCalibK1.setMax(75);
        sbCalibK1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sbCalibK1.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || updatingCalibSliders) return;
                stitchConfig.camFisheyeK1[calibSelectedCam] = progress / 100f;
                pushCalibUpdate(false);
                refreshCalibLiveValuesUi();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { pushCalibUpdate(true); }
        });
        lensRow.addView(sbCalibK1);

        Button bFx = makeBtn(stitchConfig.camFlipX[calibSelectedCam] ? "Esp.X ON" : "Esp.X",
                stitchConfig.camFlipX[calibSelectedCam] ? AMBER : BTN,
                stitchConfig.camFlipX[calibSelectedCam] ? BG : TXT1);
        bFx.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        bFx.setPadding(dp(6), 0, dp(6), 0);
        bFx.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
        bFx.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.camFlipX[calibSelectedCam] = !stitchConfig.camFlipX[calibSelectedCam];
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });
        lensRow.addView(bFx);

        Button bFy = makeBtn(stitchConfig.camFlipY[calibSelectedCam] ? "Inv.Y ON" : "Inv.Y",
                stitchConfig.camFlipY[calibSelectedCam] ? AMBER : BTN,
                stitchConfig.camFlipY[calibSelectedCam] ? BG : TXT1);
        bFy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        bFy.setPadding(dp(6), 0, dp(6), 0);
        LinearLayout.LayoutParams bfyLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30));
        bfyLp.leftMargin = dp(4);
        bFy.setLayoutParams(bfyLp);
        bFy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.camFlipY[calibSelectedCam] = !stitchConfig.camFlipY[calibSelectedCam];
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
            }
        });
        lensRow.addView(bFy);
        calibPanelContainer.addView(lensRow);

        // 7. Symmetry Mirror + Vehicle Profiles (1-tap Left->Right, Front->Rear & Save/Load Presets!)
        LinearLayout symRow = new LinearLayout(this);
        symRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams smLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        smLp.bottomMargin = dp(6);
        symRow.setLayoutParams(smLp);

        Button bMirLR = makeBtn("⇄ Esq→Dir", BTN, ACCENT);
        bMirLR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        bMirLR.setPadding(dp(2), 0, dp(2), 0);
        bMirLR.setLayoutParams(lpWeight(1f, 0));
        bMirLR.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.mirrorLeftToRight();
                stitchConfig.calibCamMask = StitchConfig.MASK_ALL;
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
                Toast.makeText(MainActivity.this, "Lateral Esquerda espelhada para Direita!", Toast.LENGTH_SHORT).show();
            }
        });

        Button bMirFR = makeBtn("⇅ Frt→Trás", BTN, AMBER);
        bMirFR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        bMirFR.setPadding(dp(2), 0, dp(2), 0);
        bMirFR.setLayoutParams(lpWeight(1f, 4));
        bMirFR.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.mirrorFrontToRear();
                stitchConfig.calibCamMask = StitchConfig.MASK_ALL;
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
                Toast.makeText(MainActivity.this, "Frontal espelhada para Traseira!", Toast.LENGTH_SHORT).show();
            }
        });

        Button bPresets = makeBtn("📁 Perfis / Carro", Color.parseColor("#1D334A"), GREEN);
        bPresets.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        bPresets.setPadding(dp(4), 0, dp(4), 0);
        bPresets.setLayoutParams(lpWeight(1.25f, 4));
        bPresets.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openStitchPresetsDialog(); }
        });

        symRow.addView(bMirLR);
        symRow.addView(bMirFR);
        symRow.addView(bPresets);
        calibPanelContainer.addView(symRow);

        // 8. Live Magic Numbers preview + Export / Reset actions
        tvCalibMagicPreview = new TextView(this);
        tvCalibMagicPreview.setTextColor(TXT2);
        tvCalibMagicPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        tvCalibMagicPreview.setTypeface(Typeface.MONOSPACE);
        tvCalibMagicPreview.setPadding(dp(8), dp(5), dp(8), dp(5));
        tvCalibMagicPreview.setBackground(makeRounded(BG, STROKE, 8, 1));
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mpLp.bottomMargin = dp(6);
        tvCalibMagicPreview.setLayoutParams(mpLp);
        calibPanelContainer.addView(tvCalibMagicPreview);

        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        actRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        Button bMagic = makeBtn("Magic Numbers (Copiar)", GREEN, BG);
        bMagic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bMagic.setLayoutParams(lpWeight(1.45f, 0));
        bMagic.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openMagicNumbersDialog(); }
        });

        Button bResetCam = makeBtn("Reset Câm.", BTN, AMBER);
        bResetCam.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bResetCam.setLayoutParams(lpWeight(0.85f, 5));
        bResetCam.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                stitchConfig.resetCameraQuad(calibSelectedCam);
                pushCalibUpdate(true);
                rebuildCalibControlPanel();
                Toast.makeText(MainActivity.this,
                        "Cantos restaurados: " + StitchConfig.getCameraShortName(calibSelectedCam),
                        Toast.LENGTH_SHORT).show();
            }
        });

        actRow.addView(bMagic);
        actRow.addView(bResetCam);
        calibPanelContainer.addView(actRow);

        refreshCalibLiveValuesUi();
    }

    private TextView makeCalibSectionLbl(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TXT2);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(3), 0, dp(3));
        return tv;
    }

    private void nudgeSelectedCorner(float dx, float dy) {
        float[] q = stitchConfig.camQuads[calibSelectedCam];
        q[calibSelectedCorner * 2] = StitchConfig.clampCoord(q[calibSelectedCorner * 2] + dx);
        q[calibSelectedCorner * 2 + 1] = StitchConfig.clampCoord(q[calibSelectedCorner * 2 + 1] + dy);
        pushCalibUpdate(true);
        refreshCalibLiveValuesUi();
    }

    private void openStitchPresetsDialog() {
        final java.util.List<String> saved = stitchConfig.listCustomPresetNames();
        final String[] builtIns = new String[]{
                "Preset: Honda Fit 2007 (Hatch Compacto)",
                "Preset: SUV Compacto / Médio",
                "Preset: Sedan Médio",
                "Preset: Picape Média"
        };
        final int total = builtIns.length + saved.size() + 1;
        String[] items = new String[total];
        for (int i = 0; i < builtIns.length; i++) items[i] = builtIns[i];
        for (int i = 0; i < saved.size(); i++) items[builtIns.length + i] = "★ Meu Perfil: " + saved.get(i);
        items[total - 1] = "+ Salvar Calibração Atual como Novo Perfil...";

        new AlertDialog.Builder(this)
                .setTitle("Perfis de Calibração 360° por Veículo")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which < builtIns.length) {
                            stitchConfig.applyVehiclePreset(which);
                            stitchConfig.calibCamMask = StitchConfig.MASK_ALL;
                            pushCalibUpdate(true);
                            rebuildCalibControlPanel();
                            Toast.makeText(MainActivity.this, "Aplicado: " + builtIns[which], Toast.LENGTH_SHORT).show();
                        } else if (which < builtIns.length + saved.size()) {
                            String name = saved.get(which - builtIns.length);
                            if (stitchConfig.loadCustomPreset(name)) {
                                stitchConfig.calibCamMask = StitchConfig.MASK_ALL;
                                pushCalibUpdate(true);
                                rebuildCalibControlPanel();
                                Toast.makeText(MainActivity.this, "Perfil carregado: " + name, Toast.LENGTH_SHORT).show();
                            }
                        } else {
                            openSaveStitchPresetDialog();
                        }
                    }
                })
                .setNegativeButton("Fechar", null)
                .show();
    }

    private void openSaveStitchPresetDialog() {
        final android.widget.EditText et = new android.widget.EditText(this);
        String defaultName = (activeCarProfile != null && activeCarProfile.name != null && !activeCarProfile.name.isEmpty())
                ? activeCarProfile.name : "Honda Fit 2007";
        et.setText(defaultName);
        et.setHint("Nome do perfil (ex: Honda Fit 2007 Garagem)");
        et.setSingleLine(true);
        et.setPadding(dp(16), dp(12), dp(16), dp(12));

        new AlertDialog.Builder(this)
                .setTitle("Salvar Perfil de Calibração 360°")
                .setMessage("Salva os 4 cantos (X, Y), fisheye k1 e suavização das emendas das 4 câmeras em /sdcard/RegisCar/stitch_presets.json:")
                .setView(et)
                .setPositiveButton("Salvar Perfil", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String nm = et.getText().toString().trim();
                        if (nm.isEmpty()) nm = "Meu Carro 360";
                        if (stitchConfig.saveCustomPreset(nm)) {
                            Toast.makeText(MainActivity.this, "Perfil salvo: " + nm, Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this, "Erro ao salvar perfil", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void pushCalibUpdate(boolean saveToDisk) {
        stitchConfig.useQuadHomography = true;
        if (calibGlView != null) calibGlView.setStitchConfig(stitchConfig);
        if (calibOverlayView != null) {
            calibOverlayView.setConfig(stitchConfig);
            calibOverlayView.setSelection(calibSelectedCam, calibSelectedCorner);
        }
        if (saveToDisk) stitchConfig.save(this);
    }

    private void refreshCalibLiveValuesUi() {
        if (tvCalibValX == null || stitchConfig == null) return;
        float[] q = stitchConfig.camQuads[calibSelectedCam];
        int camCol = StitchHandlesOverlayView.CAM_COLORS[calibSelectedCam];

        for (int p = 0; p < 4; p++) {
            TextView tv = tvCalibCornerBtns[p];
            if (tv == null) continue;
            boolean sel = (p == calibSelectedCorner);
            String txt = StitchConfig.getCornerLabel(calibSelectedCam, p)
                    + "\n" + String.format(Locale.US, "(%.2f, %.2f)", q[p * 2], q[p * 2 + 1]);
            tv.setText(txt);
            tv.setTextColor(sel ? BG : TXT1);
            tv.setBackground(makeRounded(sel ? camCol : BTN, sel ? camCol : STROKE, 8, sel ? 2 : 1));
        }

        float curX = q[calibSelectedCorner * 2];
        float curY = q[calibSelectedCorner * 2 + 1];
        float curK1 = stitchConfig.camFisheyeK1[calibSelectedCam];

        if (tvCalibActiveHeader != null) {
            tvCalibActiveHeader.setText(StitchConfig.getCameraShortName(calibSelectedCam)
                    + " • " + StitchConfig.getCornerLabel(calibSelectedCam, calibSelectedCorner));
            tvCalibActiveHeader.setTextColor(camCol);
        }
        tvCalibValX.setText(String.format(Locale.US, "%+.2f", curX));
        tvCalibValY.setText(String.format(Locale.US, "%+.2f", curY));
        if (tvCalibValK1 != null) tvCalibValK1.setText(String.format(Locale.US, "k1=%.2f", curK1));

        updatingCalibSliders = true;
        if (sbCalibX != null) sbCalibX.setProgress(Math.max(0, Math.min(1500, Math.round(curX * 100f) + 750)));
        if (sbCalibY != null) sbCalibY.setProgress(Math.max(0, Math.min(1500, Math.round(curY * 100f) + 750)));
        if (sbCalibK1 != null) sbCalibK1.setProgress(Math.max(0, Math.min(75, Math.round(curK1 * 100f))));
        updatingCalibSliders = false;

        if (tvCalibMagicPreview != null) {
            tvCalibMagicPreview.setText(String.format(Locale.US,
                    "%s: P0(%.2f,%.2f) P1(%.2f,%.2f)\n          P2(%.2f,%.2f) P3(%.2f,%.2f)",
                    StitchConfig.getCameraShortName(calibSelectedCam).toUpperCase(Locale.US),
                    q[0], q[1], q[2], q[3], q[4], q[5], q[6], q[7]));
        }
    }

    private void openMagicNumbersDialog() {
        stitchConfig.save(this);
        final String summary = stitchConfig.formatMagicNumbersSummary()
                + "\n\nSalvo automaticamente em:\n/sdcard/RegisCar/stitch_quads.json";

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(summary);
        tv.setTextColor(TXT1);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(16), dp(12), dp(16), dp(12));
        tv.setBackgroundColor(BG);
        tv.setTextIsSelectable(true);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("Magic Numbers — Calibração 4 Cantos (X, Y)")
                .setView(sv)
                .setPositiveButton("Copiar Valores", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        try {
                            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("RegisCar360_MagicNumbers", stitchConfig.toQuadsJson()));
                                Toast.makeText(MainActivity.this, "JSON dos Magic Numbers copiado!", Toast.LENGTH_SHORT).show();
                            }
                        } catch (Exception ignored) {}
                    }
                })
                .setNeutralButton("Aplicar no 360° 3D", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        stitchConfig.useQuadHomography = true;
                        stitchConfig.save(MainActivity.this);
                        activeTab = TAB_360;
                        rebuildTabsBar();
                        renderActiveTab();
                    }
                })
                .setNegativeButton("Fechar", null)
                .show();
    }

    // ---- DVR RECORDER HELPERS & SETTINGS MODAL (v2.3.0) ----
    private Bitmap grabBitmapForDvrRecorder() {
        try {
            byte[] nv21 = latestAvmNv21;
            int w = latestAvmW, h = latestAvmH;
            if (nv21 != null && nv21.length > 0 && w > 0 && h > 0) {
                android.graphics.YuvImage yuv = new android.graphics.YuvImage(nv21, android.graphics.ImageFormat.NV21, w, h, null);
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                yuv.compressToJpeg(new android.graphics.Rect(0, 0, w, h), 78, baos);
                byte[] jpg = baos.toByteArray();
                return BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
            }
        } catch (Throwable ignored) {}
        try {
            if (liveTexture != null && liveTexture.isAvailable()) {
                return liveTexture.getBitmap(1280, 720);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void toggleDvrRecording() {
        if (dvrRecorder == null || dvrConfig == null) return;
        if (dvrRecorder.isRecording()) {
            dvrRecorder.stopRecording();
            Toast.makeText(this, "Gravação DVR encerrada e salva!", Toast.LENGTH_SHORT).show();
            rescanMediaAsync();
            return;
        }
        // Connect AVM camera bridge so real 4-channel AHD frames feed the recorder!
        try {
            if (avmBridge != null && !avmBridge.isStreaming()) avmBridge.connect();
        } catch (Throwable ignored) {}
        DvrConfig.StorageOption st = dvrConfig.resolveActiveStorage();
        String mode = dvrConfig.getRecordMode();
        Toast.makeText(this,
                "● Iniciando gravação DVR em " + st.label + " → /RegisCar/DVR/" + DvrConfig.getModeShortBadge(mode) + "/",
                Toast.LENGTH_LONG).show();
        dvrRecorder.startRecording();
    }

    private void updateDvrRecButtonsUi(boolean recording, String statusText, long elapsedSec) {
        if (tvRecPill != null) {
            if (recording) {
                tvRecPill.setText("■ REC " + DvrRecorderManager.fmtDuration(elapsedSec));
                tvRecPill.setTextColor(Color.WHITE);
                tvRecPill.setBackground(makeRounded(Color.parseColor("#E53935"), Color.parseColor("#FF8A80"), 12, 2));
            } else {
                tvRecPill.setText("● REC");
                tvRecPill.setTextColor(Color.parseColor("#FF5252"));
                tvRecPill.setBackground(makeRounded(Color.parseColor("#3B1219"), Color.parseColor("#FF5252"), 12, 1));
            }
        }
        if (btnDvrTabRec != null) {
            if (recording) {
                btnDvrTabRec.setText("■ Parar REC (" + DvrRecorderManager.fmtDuration(elapsedSec) + ")");
                btnDvrTabRec.setBackground(makeRounded(Color.parseColor("#E53935"), Color.parseColor("#FF8A80"), 10, 2));
                btnDvrTabRec.setTextColor(Color.WHITE);
            } else {
                btnDvrTabRec.setText("● Gravar DVR");
                btnDvrTabRec.setBackground(makeRounded(Color.parseColor("#103528"), GREEN, 10, 1));
                btnDvrTabRec.setTextColor(GREEN);
            }
        }
        if (btnDvrTabLockActive != null) {
            btnDvrTabLockActive.setVisibility(recording ? View.VISIBLE : View.GONE);
            boolean locked = dvrRecorder != null && dvrRecorder.isCurrentClipProtected();
            btnDvrTabLockActive.setText(locked ? "🔒 Mantido!" : "🔒 Manter Clipe");
        }
        if (tvDvrRecBanner != null) {
            if (recording) {
                tvDvrRecBanner.setText(statusText + "  •  " + dvrConfig.resolveActiveStorage().getSpaceSummary());
                tvDvrRecBanner.setTextColor(Color.parseColor("#FF8A80"));
            } else {
                DvrConfig.StorageOption st = dvrConfig.resolveActiveStorage();
                tvDvrRecBanner.setText("Modo: " + DvrConfig.getModeDisplayLabel(dvrConfig.getRecordMode())
                        + "  •  " + st.label + " (" + st.getSpaceSummary() + ")"
                        + "  •  Retenção: " + DvrConfig.getRetentionLabel(dvrConfig.getRetentionHours())
                        + " / Auto-limpeza <" + dvrConfig.getMinFreePercent() + "%");
                tvDvrRecBanner.setTextColor(TXT2);
            }
        }
    }

    private void openDvrSettingsModal() {
        if (dvrConfig == null) return;
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        sv.addView(root);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        TextView ttl = new TextView(this);
        ttl.setText("🎬 CONFIGURAÇÕES DE GRAVAÇÃO DVR — REGISCAR 360°");
        ttl.setTextColor(ACCENT);
        ttl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setPadding(0, 0, 0, dp(10));
        root.addView(ttl);

        // 1. Storage unit selector (SDCard + Pendrive USB 1 + Pendrive USB 2)
        TextView lblStore = new TextView(this);
        lblStore.setText("1. UNIDADE DE GRAVAÇÃO (MEMÓRIA INTERNA OU ATÉ 2 PENDRIVES USB):");
        lblStore.setTextColor(AMBER);
        lblStore.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblStore.setTypeface(null, Typeface.BOLD);
        lblStore.setPadding(0, dp(4), 0, dp(6));
        root.addView(lblStore);

        String curSlot = dvrConfig.getStorageSlot();
        List<DvrConfig.StorageOption> storages = DvrConfig.discoverStorageOptions();
        for (final DvrConfig.StorageOption so : storages) {
            boolean sel = so.slotId.equals(curSlot);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(makeRounded(sel ? Color.parseColor("#113247") : CARD,
                    sel ? ACCENT : (so.available ? STROKE : Color.parseColor("#2A2226")), 12, sel ? 2 : 1));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView t1 = new TextView(this);
            t1.setText((sel ? "✓ " : "") + so.label);
            t1.setTextColor(so.available ? TXT1 : TXT2);
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t1.setTypeface(null, Typeface.BOLD);
            col.addView(t1);

            TextView t2 = new TextView(this);
            t2.setText(so.available
                    ? (so.getSpaceSummary() + (so.getFreePercent() <= dvrConfig.getMinFreePercent() ? "  ⚠ ABAIXO DE 10% (Auto-limpeza ativa)" : ""))
                    : "Pendrive não detectado nesta porta USB");
            t2.setTextColor(so.available ? (so.getFreePercent() <= 10 ? AMBER : GREEN) : TXT2);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            col.addView(t2);
            row.addView(col);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!so.available) {
                        Toast.makeText(MainActivity.this, "Conecte um pendrive nesta porta USB primeiro!", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    dvrConfig.setStorageSlot(so.slotId);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openDvrSettingsModal();
                    updateDvrRecButtonsUi(dvrRecorder != null && dvrRecorder.isRecording(), "", 0);
                }
            });
            root.addView(row);
        }

        // 2. Camera mode & separate organized folders
        TextView lblMode = new TextView(this);
        lblMode.setText("2. CÂMERAS GRAVADAS & PASTA ORGANIZADA:");
        lblMode.setTextColor(AMBER);
        lblMode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblMode.setTypeface(null, Typeface.BOLD);
        lblMode.setPadding(0, dp(10), 0, dp(6));
        root.addView(lblMode);

        String curMode = dvrConfig.getRecordMode();
        for (final String m : DvrConfig.ALL_MODES) {
            boolean sel = m.equals(curMode);
            Button b = makeBtn((sel ? "✓ " : "") + DvrConfig.getModeDisplayLabel(m),
                    sel ? ACCENT : BTN, sel ? BG : TXT1);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
            blp.bottomMargin = dp(6);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dvrConfig.setRecordMode(m);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openDvrSettingsModal();
                    updateDvrRecButtonsUi(dvrRecorder != null && dvrRecorder.isRecording(), "", 0);
                }
            });
            root.addView(b);
        }

        // 3. Clip segment duration (1, 3, 5 min)
        TextView lblSeg = new TextView(this);
        lblSeg.setText("3. DURAÇÃO DE CADA ARQUIVO DE VÍDEO (LOOP):");
        lblSeg.setTextColor(AMBER);
        lblSeg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblSeg.setTypeface(null, Typeface.BOLD);
        lblSeg.setPadding(0, dp(8), 0, dp(6));
        root.addView(lblSeg);

        LinearLayout segRow = new LinearLayout(this);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        int curSeg = dvrConfig.getSegmentMinutes();
        int[] segOpts = new int[]{1, 3, 5};
        for (int i = 0; i < segOpts.length; i++) {
            final int sm = segOpts[i];
            boolean sel = (sm == curSeg);
            Button b = makeBtn(sm + " min", sel ? ACCENT : BTN, sel ? BG : TXT1);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dvrConfig.setSegmentMinutes(sm);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    openDvrSettingsModal();
                }
            });
            segRow.addView(b);
        }
        root.addView(segRow);

        // 4. Retention duration + 10% free-space recycling rule
        TextView lblRet = new TextView(this);
        lblRet.setText("4. TEMPO DE RETENÇÃO + LIMPEZA AUTOMÁTICA AO ATINGIR 10% LIVRE (PRESERVANDO '🔒 MANTER'):");
        lblRet.setTextColor(AMBER);
        lblRet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lblRet.setTypeface(null, Typeface.BOLD);
        lblRet.setPadding(0, dp(10), 0, dp(6));
        root.addView(lblRet);

        int[] retOpts = new int[]{24, 72, 168, 360, 720, 0};
        String[] retLbls = new String[]{"24h", "3 dias", "7 dias", "15 dias", "30 dias", "Sem limite"};
        int curRet = dvrConfig.getRetentionHours();
        for (int r = 0; r < 2; r++) {
            LinearLayout rr = new LinearLayout(this);
            rr.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            rlp.bottomMargin = dp(6);
            rr.setLayoutParams(rlp);
            for (int c = 0; c < 3; c++) {
                int idx = r * 3 + c;
                final int rh = retOpts[idx];
                boolean sel = (rh == curRet);
                Button b = makeBtn(retLbls[idx], sel ? GREEN : BTN, sel ? BG : TXT1);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) lp.leftMargin = dp(6);
                b.setLayoutParams(lp);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        dvrConfig.setRetentionHours(rh);
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        openDvrSettingsModal();
                        updateDvrRecButtonsUi(dvrRecorder != null && dvrRecorder.isRecording(), "", 0);
                    }
                });
                rr.addView(b);
            }
            root.addView(rr);
        }

        // Auto-record checkbox
        final android.widget.CheckBox cbAuto = new android.widget.CheckBox(this);
        cbAuto.setText("Iniciar gravação DVR automaticamente ao abrir o RegisCar 360°");
        cbAuto.setTextColor(TXT1);
        cbAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cbAuto.setChecked(dvrConfig.isAutoRecordEnabled());
        cbAuto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dvrConfig.setAutoRecordEnabled(cbAuto.isChecked()); }
        });
        root.addView(cbAuto);

        // Clean now + Close row
        LinearLayout actRow = new LinearLayout(this);
        actRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        arLp.topMargin = dp(10);
        actRow.setLayoutParams(arLp);

        Button btnCleanNow = makeBtn("🧹 Executar Limpeza Agora (10%)", BTN, AMBER);
        btnCleanNow.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f));
        btnCleanNow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                DvrConfig.CleanupReport rep = dvrConfig.enforceRetentionAndSpaceQuota();
                Toast.makeText(MainActivity.this,
                        "Limpeza concluída: " + rep.deletedByAge + " por tempo, " + rep.deletedBySpace
                                + " por espaço (<10%), " + rep.skippedProtected + " mantidos protegidos! Livre: " + rep.freePercentAfter + "%",
                        Toast.LENGTH_LONG).show();
                rescanMediaAsync();
            }
        });
        actRow.addView(btnCleanNow);

        Button btnOk = makeBtn("Concluir", ACCENT, BG);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f);
        okLp.leftMargin = dp(8);
        btnOk.setLayoutParams(okLp);
        btnOk.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (dlgRef[0] != null) dlgRef[0].dismiss(); }
        });
        actRow.addView(btnOk);
        root.addView(actRow);

        dlgRef[0] = new AlertDialog.Builder(this).setView(sv).create();
        dlgRef[0].show();
    }

    // ---- TAB 0: DVR VIDEOS + RECORDER CONTROLS + 4-QUADRANT ZOOM PLAYER ----
    private void renderDvrTab() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top DVR Recorder Control Strip (Start/Stop REC + Protect Active Clip + Config DVR + Space Info!)
        LinearLayout recStrip = new LinearLayout(this);
        recStrip.setOrientation(LinearLayout.HORIZONTAL);
        recStrip.setGravity(Gravity.CENTER_VERTICAL);
        recStrip.setPadding(dp(12), dp(8), dp(12), dp(8));
        recStrip.setBackground(makeRounded(CARD, STROKE, 14, 1));
        LinearLayout.LayoutParams rsLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rsLp.bottomMargin = dp(10);
        recStrip.setLayoutParams(rsLp);

        btnDvrTabRec = makeBtn("● Gravar DVR", Color.parseColor("#103528"), GREEN);
        btnDvrTabRec.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        btnDvrTabRec.setPadding(dp(14), 0, dp(14), 0);
        btnDvrTabRec.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDvrRecording(); }
        });
        recStrip.addView(btnDvrTabRec);

        btnDvrTabLockActive = makeBtn("🔒 Manter Clipe", Color.parseColor("#2A2210"), AMBER);
        LinearLayout.LayoutParams laLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        laLp.leftMargin = dp(8);
        btnDvrTabLockActive.setLayoutParams(laLp);
        btnDvrTabLockActive.setPadding(dp(12), 0, dp(12), 0);
        btnDvrTabLockActive.setVisibility(View.GONE);
        btnDvrTabLockActive.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dvrRecorder != null) {
                    dvrRecorder.protectActiveClipNow();
                    btnDvrTabLockActive.setText("🔒 Mantido!");
                    Toast.makeText(MainActivity.this, "🔒 Clipe atual marcado como MANTER (nunca será apagado automaticamente)!", Toast.LENGTH_LONG).show();
                }
            }
        });
        recStrip.addView(btnDvrTabLockActive);

        tvDvrRecBanner = new TextView(this);
        tvDvrRecBanner.setTextColor(TXT2);
        tvDvrRecBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvDvrRecBanner.setSingleLine(true);
        tvDvrRecBanner.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rbLp.leftMargin = dp(10);
        rbLp.rightMargin = dp(10);
        tvDvrRecBanner.setLayoutParams(rbLp);
        recStrip.addView(tvDvrRecBanner);

        Button btnDvrCfg = makeBtn("⚙ Config. DVR", BTN, ACCENT);
        btnDvrCfg.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        btnDvrCfg.setPadding(dp(14), 0, dp(14), 0);
        btnDvrCfg.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openDvrSettingsModal(); }
        });
        recStrip.addView(btnDvrCfg);
        outer.addView(recStrip);

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Left list panel (35%)
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(dp(12), dp(12), dp(12), dp(12));
        left.setBackground(makeRounded(CARD, STROKE, 16, 1));
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.35f));

        // Folder & Keep filter bar (scrollable chips: Todos, 🔒 Mantidos, dvr-full, dvr-front, dvr-rear, dvr-left, dvr-right)
        LinearLayout filterTopRow = new LinearLayout(this);
        filterTopRow.setOrientation(LinearLayout.HORIZONTAL);
        filterTopRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        HorizontalScrollView fHsv = new HorizontalScrollView(this);
        fHsv.setHorizontalScrollBarEnabled(false);
        fHsv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        LinearLayout folderBar = new LinearLayout(this);
        folderBar.setOrientation(LinearLayout.HORIZONTAL);
        final String[][] folderFilters = new String[][]{
                {"all", "Todos"},
                {"kept", "🔒 Mantidos"},
                {"dvr-full", "dvr-full"},
                {"dvr-front", "dvr-front"},
                {"dvr-rear", "dvr-rear"},
                {"dvr-left", "dvr-left"},
                {"dvr-right", "dvr-right"}
        };
        for (int i = 0; i < folderFilters.length; i++) {
            final String fKey = folderFilters[i][0];
            String fLbl = folderFilters[i][1];
            boolean sel = fKey.equals(selectedFolderFilter);
            TextView ch = new TextView(this);
            ch.setText(fLbl);
            ch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            ch.setTypeface(null, Typeface.BOLD);
            ch.setGravity(Gravity.CENTER);
            ch.setPadding(dp(10), 0, dp(10), 0);
            int bgc = sel ? ("kept".equals(fKey) ? AMBER : ACCENT) : BTN;
            int fgc = sel ? BG : ("kept".equals(fKey) ? AMBER : TXT1);
            ch.setBackground(makeRounded(bgc, sel ? bgc : STROKE, 10, 1));
            ch.setTextColor(fgc);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
            if (i > 0) clp.leftMargin = dp(5);
            ch.setLayoutParams(clp);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selectedFolderFilter = fKey;
                    filterEvidenceOnly = "kept".equals(fKey);
                    renderDvrTab();
                }
            });
            folderBar.addView(ch);
        }
        fHsv.addView(folderBar);
        filterTopRow.addView(fHsv);

        Button bScan = makeBtn("↻", BTN, ACCENT);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.MATCH_PARENT);
        scLp.leftMargin = dp(6);
        bScan.setLayoutParams(scLp);
        bScan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(MainActivity.this, "Buscando gravações na Memória Interna e Pendrives USB...", Toast.LENGTH_SHORT).show();
                rescanMediaAsync();
            }
        });
        filterTopRow.addView(bScan);
        left.addView(filterTopRow);

        // Date chips horizontal scroll
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        hsvLp.topMargin = dp(8);
        hsv.setLayoutParams(hsvLp);
        dateChipsRow = new LinearLayout(this);
        dateChipsRow.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(dateChipsRow);
        left.addView(hsv);

        // Video list scroll
        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = dp(8);
        sv.setLayoutParams(svLp);
        videoListContainer = new LinearLayout(this);
        videoListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(videoListContainer);
        left.addView(sv);

        split.addView(left);

        // Right video player panel (66%)
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(12), dp(12), dp(12), dp(12));
        right.setBackground(makeRounded(CARD, STROKE, 16, 1));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.66f);
        rLp.leftMargin = dp(12);
        right.setLayoutParams(rLp);

        // Video header + Quadrant Zoom bar
        LinearLayout hdrRow = new LinearLayout(this);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setGravity(Gravity.CENTER_VERTICAL);
        hdrRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(36)));

        tvVideoMeta = new TextView(this);
        tvVideoMeta.setText("Selecione uma gravação DVR à esquerda");
        tvVideoMeta.setTextColor(TXT1);
        tvVideoMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvVideoMeta.setTypeface(null, Typeface.BOLD);
        tvVideoMeta.setSingleLine(true);
        tvVideoMeta.setEllipsize(TextUtils.TruncateAt.END);
        tvVideoMeta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdrRow.addView(tvVideoMeta);

        zoomBar = new LinearLayout(this);
        zoomBar.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.addView(zoomBar);
        rebuildZoomBar();
        right.addView(hdrRow);

        // Video surface container
        FrameLayout playerFrame = new FrameLayout(this);
        playerFrame.setBackground(makeRounded(Color.BLACK, STROKE, 12, 1));
        LinearLayout.LayoutParams pfLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pfLp.topMargin = dp(8);
        pfLp.bottomMargin = dp(8);
        playerFrame.setLayoutParams(pfLp);

        videoTexture = new TextureView(this);
        videoTexture.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        videoTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                videoSurface = new Surface(surface);
                applyQuadrantZoom();
                if (currentVideo != null) {
                    startPlayback(currentVideo);
                }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { applyQuadrantZoom(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
                releaseMediaPlayer();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
        playerFrame.addView(videoTexture);

        tvVideoEmpty = new TextView(this);
        tvVideoEmpty.setText("Player DVR 4 Câmeras\nToque em qualquer vídeo à esquerda para reproduzir e dar zoom nas 4 câmeras");
        tvVideoEmpty.setTextColor(TXT2);
        tvVideoEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvVideoEmpty.setGravity(Gravity.CENTER);
        tvVideoEmpty.setPadding(dp(24), dp(24), dp(24), dp(24));
        playerFrame.addView(tvVideoEmpty);
        right.addView(playerFrame);

        // SeekBar + Time
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        seekBar = new SeekBar(this);
        seekBar.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && tvTimeInfo != null) {
                    tvTimeInfo.setText(fmtTime(progress) + " / " + fmtTime(sb.getMax()));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { isDraggingSeek = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                isDraggingSeek = false;
                if (mediaPlayer != null) {
                    try { mediaPlayer.seekTo(sb.getProgress()); } catch (Exception ignored) {}
                }
            }
        });
        seekRow.addView(seekBar);

        tvTimeInfo = new TextView(this);
        tvTimeInfo.setText("00:00 / 00:00");
        tvTimeInfo.setTextColor(ACCENT);
        tvTimeInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvTimeInfo.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvTimeInfo.setPadding(dp(8), 0, 0, 0);
        seekRow.addView(tvTimeInfo);
        right.addView(seekRow);

        // Playback & Action Controls Row
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        crLp.topMargin = dp(4);
        ctrlRow.setLayoutParams(crLp);

        Button bRew = makeBtn("-10s", BTN, TXT1);
        bRew.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f));
        bRew.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { seekDelta(-10000); } });

        btnPlayPause = makeBtn("▶", ACCENT, BG);
        btnPlayPause.setLayoutParams(lpWeight(0.9f, 6));
        btnPlayPause.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { togglePlayPause(); } });

        Button bFwd = makeBtn("+10s", BTN, TXT1);
        bFwd.setLayoutParams(lpWeight(0.8f, 6));
        bFwd.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { seekDelta(10000); } });

        btnSpeed = makeBtn("1x", BTN, ACCENT);
        btnSpeed.setLayoutParams(lpWeight(0.75f, 6));
        btnSpeed.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { cyclePlaybackSpeed(); } });

        Button bSnap = makeBtn("Foto", BTN, GREEN);
        bSnap.setLayoutParams(lpWeight(0.95f, 6));
        bSnap.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { captureVideoFrameSnapshot(); } });

        btnDvrKeepToggle = makeBtn("🔒 Manter", BTN, AMBER);
        btnDvrKeepToggle.setLayoutParams(lpWeight(1.3f, 6));
        btnDvrKeepToggle.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { protectCurrentVideo(); } });

        Button bDl = makeBtn("Celular QR", BTN, ACCENT);
        bDl.setLayoutParams(lpWeight(1.2f, 6));
        bDl.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openQrTransferDialog(); } });

        ctrlRow.addView(bRew);
        ctrlRow.addView(btnPlayPause);
        ctrlRow.addView(bFwd);
        ctrlRow.addView(btnSpeed);
        ctrlRow.addView(bSnap);
        ctrlRow.addView(btnDvrKeepToggle);
        ctrlRow.addView(bDl);
        right.addView(ctrlRow);

        split.addView(right);
        outer.addView(split);
        contentFrame.addView(outer);
        updateDvrRecButtonsUi(dvrRecorder != null && dvrRecorder.isRecording(), "", 0);
        refreshDvrListUi();
    }

    private void rebuildZoomBar() {
        if (zoomBar == null) return;
        zoomBar.removeAllViews();
        String[] labels = new String[]{"4 Câm", "Frente", "Trás", "Esq.", "Dir."};
        for (int i = 0; i < labels.length; i++) {
            final int mode = i;
            boolean sel = (currentZoomMode == mode);
            TextView tv = new TextView(this);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(sel ? BG : TXT1);
            tv.setPadding(dp(9), dp(5), dp(9), dp(5));
            tv.setBackground(makeRounded(sel ? ACCENT : BTN, sel ? ACCENT : STROKE, 8, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(4);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    currentZoomMode = mode;
                    rebuildZoomBar();
                    applyQuadrantZoom();
                }
            });
            zoomBar.addView(tv);
        }
    }

    private void applyQuadrantZoom() {
        if (videoTexture == null) return;
        int vw = videoTexture.getWidth();
        int vh = videoTexture.getHeight();
        if (vw <= 0 || vh <= 0) return;
        Matrix m = new Matrix();
        if (currentZoomMode == 1) { // Top-Left (Front)
            m.setScale(2f, 2f);
        } else if (currentZoomMode == 2) { // Top-Right (Rear)
            m.setScale(2f, 2f);
            m.postTranslate(-vw, 0f);
        } else if (currentZoomMode == 3) { // Bottom-Left (Left)
            m.setScale(2f, 2f);
            m.postTranslate(0f, -vh);
        } else if (currentZoomMode == 4) { // Bottom-Right (Right)
            m.setScale(2f, 2f);
            m.postTranslate(-vw, -vh);
        }
        videoTexture.setTransform(m);
    }

    private void refreshDvrListUi() {
        if (dateChipsRow == null || videoListContainer == null) return;
        dateChipsRow.removeAllViews();
        videoListContainer.removeAllViews();

        DvrScanner.ScanResult sr = scanResult;
        if (!filterEvidenceOnly) {
            for (final String dt : sr.videoDates) {
                boolean sel = dt.equals(selectedDate);
                TextView chip = new TextView(this);
                chip.setText(dt);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setTextColor(sel ? BG : TXT1);
                chip.setPadding(dp(10), dp(6), dp(10), dp(6));
                chip.setBackground(makeRounded(sel ? ACCENT : BTN, sel ? ACCENT : STROKE, 10, 1));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = dp(6);
                chip.setLayoutParams(lp);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        selectedDate = dt;
                        refreshDvrListUi();
                    }
                });
                dateChipsRow.addView(chip);
            }
        }

        List<DvrScanner.MediaEntry> filtered = new ArrayList<DvrScanner.MediaEntry>();
        for (DvrScanner.MediaEntry v : sr.videos) {
            if ("kept".equals(selectedFolderFilter) || filterEvidenceOnly) {
                if (v.isProtected) filtered.add(v);
            } else if (!"all".equals(selectedFolderFilter)) {
                if (selectedFolderFilter.equals(v.folderTag)
                        && (selectedDate.isEmpty() || selectedDate.equals(v.dateFolder))) {
                    filtered.add(v);
                }
            } else {
                if (selectedDate.isEmpty() || selectedDate.equals(v.dateFolder)) filtered.add(v);
            }
        }

        if (filtered.isEmpty()) {
            TextView emp = new TextView(this);
            emp.setText("kept".equals(selectedFolderFilter)
                    ? "Nenhum vídeo marcado como 🔒 MANTER ainda.\nSelecione qualquer gravação e toque em '🔒 Manter' para protegê-la da limpeza automática!"
                    : "Nenhum vídeo encontrado nesta pasta (" + selectedFolderFilter + ").\nToque em '● Gravar DVR' acima para começar a gravar!");
            emp.setTextColor(TXT2);
            emp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            emp.setPadding(dp(8), dp(16), dp(8), dp(8));
            videoListContainer.addView(emp);
            return;
        }

        for (final DvrScanner.MediaEntry item : filtered) {
            boolean playing = (currentVideo != null && currentVideo.id.equals(item.id));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setBackground(makeRounded(playing ? Color.parseColor("#0E2D3D") : BTN,
                    playing ? ACCENT : (item.isProtected ? AMBER : STROKE), 10, playing ? 2 : 1));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);

            TextView t1 = new TextView(this);
            t1.setText((item.isProtected ? "🔒 MANTER • " : "") + item.timeLabel + "  •  " + item.getSizeDisplay());
            t1.setTextColor(playing ? ACCENT : (item.isProtected ? AMBER : TXT1));
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            t1.setTypeface(null, Typeface.BOLD);
            row.addView(t1);

            TextView t2 = new TextView(this);
            t2.setText("📁 " + item.folderTag + "  •  " + item.sourceTag + "  •  " + item.dateFolder);
            t2.setTextColor(TXT2);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            t2.setSingleLine(true);
            t2.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t2);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    currentVideo = item;
                    updateKeepButtonLabel();
                    refreshDvrListUi();
                    startPlayback(item);
                }
            });
            videoListContainer.addView(row);
        }
        updateKeepButtonLabel();
    }

    private void updateKeepButtonLabel() {
        if (btnDvrKeepToggle == null) return;
        boolean kept = currentVideo != null && DvrConfig.isFileKept(currentVideo.file);
        btnDvrKeepToggle.setText(kept ? "🔒 Mantido" : "🔓 Manter");
        btnDvrKeepToggle.setTextColor(kept ? BG : AMBER);
        btnDvrKeepToggle.setBackground(makeRounded(kept ? AMBER : BTN, AMBER, 10, 1));
    }

    private void startPlayback(final DvrScanner.MediaEntry entry) {
        releaseMediaPlayer();
        if (entry == null || !entry.file.exists()) return;
        if (tvVideoMeta != null) {
            tvVideoMeta.setText(entry.dateFolder + " • " + entry.timeLabel + " (" + entry.getSizeDisplay() + ")");
        }
        if (tvVideoEmpty != null) tvVideoEmpty.setVisibility(View.GONE);
        if (videoSurface == null && videoTexture != null && videoTexture.isAvailable()) {
            videoSurface = new Surface(videoTexture.getSurfaceTexture());
        }
        if (videoSurface == null) return;

        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(entry.file.getAbsolutePath());
            mediaPlayer.setSurface(videoSurface);
            mediaPlayer.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    applyQuadrantZoom();
                    applySpeedToPlayer();
                    mp.start();
                    if (btnPlayPause != null) btnPlayPause.setText("⏸");
                    if (seekBar != null) seekBar.setMax(Math.max(1, mp.getDuration()));
                }
            });
            mediaPlayer.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) {
                    if (btnPlayPause != null) btnPlayPause.setText("▶");
                }
            });
            mediaPlayer.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                    Toast.makeText(MainActivity.this, "Erro ao decodificar vídeo (" + what + "/" + extra + ")", Toast.LENGTH_SHORT).show();
                    return true;
                }
            });
            mediaPlayer.prepareAsync();
        } catch (Exception e) {
            Toast.makeText(this, "Falha ao abrir vídeo: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void releaseMediaPlayer() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); } catch (Exception ignored) {}
            try { mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    private void togglePlayPause() {
        if (mediaPlayer == null) {
            if (currentVideo != null) startPlayback(currentVideo);
            return;
        }
        try {
            if (mediaPlayer.isPlaying()) {
                mediaPlayer.pause();
                if (btnPlayPause != null) btnPlayPause.setText("▶");
            } else {
                mediaPlayer.start();
                if (btnPlayPause != null) btnPlayPause.setText("⏸");
            }
        } catch (Exception ignored) {}
    }

    private void seekDelta(int deltaMs) {
        if (mediaPlayer == null) return;
        try {
            int pos = Math.max(0, Math.min(mediaPlayer.getDuration(), mediaPlayer.getCurrentPosition() + deltaMs));
            mediaPlayer.seekTo(pos);
        } catch (Exception ignored) {}
    }

    private void cyclePlaybackSpeed() {
        if (playbackSpeed < 1.5f) playbackSpeed = 2.0f;
        else if (playbackSpeed < 3.0f) playbackSpeed = 4.0f;
        else playbackSpeed = 1.0f;
        if (btnSpeed != null) btnSpeed.setText(((int) playbackSpeed) + "x");
        applySpeedToPlayer();
    }

    private void applySpeedToPlayer() {
        if (mediaPlayer == null || Build.VERSION.SDK_INT < 23) return;
        try {
            PlaybackParams pp = mediaPlayer.getPlaybackParams();
            pp.setSpeed(playbackSpeed);
            mediaPlayer.setPlaybackParams(pp);
        } catch (Exception ignored) {}
    }

    private void captureVideoFrameSnapshot() {
        if (videoTexture == null || !videoTexture.isAvailable() || currentVideo == null) {
            Toast.makeText(this, "Reproduza um vídeo primeiro para capturar foto", Toast.LENGTH_SHORT).show();
            return;
        }
        Bitmap bmp = videoTexture.getBitmap();
        if (bmp == null) return;
        saveBitmapSnapshot(bmp, "dvr_frame");
    }

    private void saveBitmapSnapshot(Bitmap bmp, String prefix) {
        try {
            File dir = DvrScanner.getEvidenceDir();
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(dir, prefix + "_" + ts + ".jpg");
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos);
            fos.flush();
            fos.close();
            bmp.recycle();
            Toast.makeText(this, "Foto salva em Evidências: " + out.getName(), Toast.LENGTH_LONG).show();
            rescanMediaAsync();
        } catch (Exception e) {
            Toast.makeText(this, "Erro ao salvar foto: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void protectCurrentVideo() {
        if (currentVideo == null) {
            Toast.makeText(this, "Selecione um vídeo primeiro", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean nowKept = DvrConfig.toggleKeepFile(currentVideo.file);
        Toast.makeText(this,
                nowKept ? "🔒 Vídeo marcado como MANTER — protegido contra limpeza automática (10% / tempo)!"
                        : "🔓 Status MANTER removido — este vídeo voltará a entrar na limpeza automática.",
                Toast.LENGTH_LONG).show();
        updateKeepButtonLabel();
        rescanMediaAsync();
    }

    // ---- TAB 1: PHOTOS GALLERY ----
    private void renderPhotosTab() {
        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(12), dp(12), dp(12), dp(12));
        container.setBackground(makeRounded(CARD, STROKE, 16, 1));
        sv.addView(container);

        List<DvrScanner.MediaEntry> pics = scanResult.photos;
        TextView hdr = new TextView(this);
        hdr.setText("FOTOS CAPTURADAS PELO 360° & EVIDÊNCIAS (" + pics.size() + ")");
        hdr.setTextColor(ACCENT);
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hdr.setTypeface(null, Typeface.BOLD);
        hdr.setPadding(0, 0, 0, dp(10));
        container.addView(hdr);

        if (pics.isEmpty()) {
            TextView emp = new TextView(this);
            emp.setText("Nenhuma foto encontrada em /sdcard/ivicar/picture ou /sdcard/RegisCar/360_evidencias.\nVocê pode tirar fotos de qualquer gravação DVR na aba anterior ou na aba Câmera Ao Vivo!");
            emp.setTextColor(TXT2);
            emp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            container.addView(emp);
        } else {
            int cols = 4;
            int rows = (pics.size() + cols - 1) / cols;
            for (int r = 0; r < rows; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(185));
                rlp.bottomMargin = dp(10);
                row.setLayoutParams(rlp);

                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    if (idx >= pics.size()) {
                        View sp = new View(this);
                        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                        row.addView(sp);
                        continue;
                    }
                    final DvrScanner.MediaEntry pic = pics.get(idx);
                    LinearLayout tile = new LinearLayout(this);
                    tile.setOrientation(LinearLayout.VERTICAL);
                    tile.setPadding(dp(8), dp(8), dp(8), dp(8));
                    tile.setBackground(makeRounded(BTN, pic.isProtected ? AMBER : STROKE, 12, 1));
                    LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (c > 0) tlp.leftMargin = dp(10);
                    tile.setLayoutParams(tlp);

                    ImageView iv = new ImageView(this);
                    iv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    Bitmap b = decodeSampledFile(pic.file.getAbsolutePath(), 320, true);
                    if (b != null) iv.setImageBitmap(b);
                    tile.addView(iv);

                    TextView lbl = new TextView(this);
                    lbl.setText(pic.dateFolder + " • " + pic.timeLabel);
                    lbl.setTextColor(TXT1);
                    lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    lbl.setPadding(0, dp(6), 0, 0);
                    lbl.setSingleLine(true);
                    tile.addView(lbl);

                    tile.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { openPhotoFullscreen(pic); }
                    });
                    row.addView(tile);
                }
                container.addView(row);
            }
        }
        contentFrame.addView(sv);
    }

    private void openPhotoFullscreen(final DvrScanner.MediaEntry pic) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(12), dp(12), dp(12), dp(12));

        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap b = decodeSampledFile(pic.file.getAbsolutePath(), 1024, true);
        if (b != null) iv.setImageBitmap(b);
        box.addView(iv);

        final boolean isKept = DvrConfig.isFileKept(pic.file);
        new AlertDialog.Builder(this)
                .setTitle((isKept ? "🔒 MANTER • " : "") + pic.dateFolder + " • " + pic.timeLabel + " (" + pic.getSizeDisplay() + ")")
                .setView(box)
                .setPositiveButton(isKept ? "🔓 Remover MANTER" : "🔒 Marcar MANTER", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        boolean nk = DvrConfig.toggleKeepFile(pic.file);
                        Toast.makeText(MainActivity.this,
                                nk ? "🔒 Foto marcada como MANTER (não será apagada)!" : "🔓 Status MANTER removido da foto.",
                                Toast.LENGTH_SHORT).show();
                        rescanMediaAsync();
                    }
                })
                .setNeutralButton("Excluir", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (DvrConfig.isFileKept(pic.file)) {
                            Toast.makeText(MainActivity.this, "Remova o status 🔒 MANTER antes de excluir!", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (pic.file.delete()) {
                            Toast.makeText(MainActivity.this, "Foto excluída", Toast.LENGTH_SHORT).show();
                            rescanMediaAsync();
                        }
                    }
                })
                .setNegativeButton("Fechar", null)
                .show();
    }

    // ---- TAB 2: 3D LICENSE PLATE EDITOR ----
    private void renderPlateTab() {
        // Always pull latest saved plate from RegisCar Launcher Trip Computer (/sdcard/RegisCar/veiculo.json)!
        boolean syncedFromBordo = PlateGenerator.hasSyncedPlateFromTripComputer();
        if (syncedFromBordo) {
            plateText = PlateGenerator.readSavedRegisCarPlate();
        }

        LinearLayout split = new LinearLayout(this);
        split.setOrientation(LinearLayout.HORIZONTAL);
        split.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Left: Live visual preview
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER);
        left.setPadding(dp(20), dp(20), dp(20), dp(20));
        left.setBackground(makeRounded(CARD, STROKE, 16, 1));
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        TextView pTitle = new TextView(this);
        pTitle.setText("PRÉVIA DA PLACA NO CARRO 3D DO 360°");
        pTitle.setTextColor(ACCENT);
        pTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pTitle.setTypeface(null, Typeface.BOLD);
        pTitle.setPadding(0, 0, 0, dp(16));
        left.addView(pTitle);

        final ImageView ivBanner = new ImageView(this);
        ivBanner.setLayoutParams(new LinearLayout.LayoutParams(dp(440), dp(148)));
        ivBanner.setScaleType(ImageView.ScaleType.FIT_CENTER);
        left.addView(ivBanner);

        TextView pInfo = new TextView(this);
        pInfo.setText("Salva exatamente na proporção UV usada pelo 360 Panoramic\n(/sdcard/3603D/plate.jpg) com backup automático da original.");
        pInfo.setTextColor(TXT2);
        pInfo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pInfo.setGravity(Gravity.CENTER);
        pInfo.setPadding(0, dp(18), 0, 0);
        left.addView(pInfo);
        split.addView(left);

        // Right: Controls
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(20), dp(18), dp(20), dp(18));
        right.setBackground(makeRounded(CARD, STROKE, 16, 1));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rLp.leftMargin = dp(12);
        right.setLayoutParams(rLp);

        TextView lbl1 = new TextView(this);
        lbl1.setText(syncedFromBordo
                ? ("✓ PLACA CARREGADA DO COMPUTADOR DE BORDO (" + plateText + ")")
                : "DIGITE A PLACA DO SEU CARRO (OU CADASTRE NO COMPUTADOR DE BORDO)");
        lbl1.setTextColor(syncedFromBordo ? GREEN : TXT2);
        lbl1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl1.setTypeface(null, Typeface.BOLD);
        right.addView(lbl1);

        final EditText edPlate = new EditText(this);
        edPlate.setText(plateText);
        edPlate.setHint("Ex: ABC1D23");
        edPlate.setTextColor(TXT1);
        edPlate.setHintTextColor(TXT2);
        edPlate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        edPlate.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        edPlate.setSingleLine(true);
        edPlate.setPadding(dp(14), dp(10), dp(14), dp(10));
        edPlate.setBackground(makeRounded(BG, ACCENT, 10, 1));
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        epLp.topMargin = dp(6);
        epLp.bottomMargin = dp(12);
        edPlate.setLayoutParams(epLp);
        right.addView(edPlate);

        TextView lbl2 = new TextView(this);
        lbl2.setText("CIDADE - UF (OPCIONAL PARA PLACA CINZA)");
        lbl2.setTextColor(TXT2);
        lbl2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl2.setTypeface(null, Typeface.BOLD);
        right.addView(lbl2);

        final EditText edCity = new EditText(this);
        edCity.setText(plateCity);
        edCity.setHint("Ex: GOIANIA - GO");
        edCity.setTextColor(TXT1);
        edCity.setHintTextColor(TXT2);
        edCity.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        edCity.setSingleLine(true);
        edCity.setPadding(dp(12), dp(8), dp(12), dp(8));
        edCity.setBackground(makeRounded(BG, STROKE, 10, 1));
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ecLp.topMargin = dp(6);
        ecLp.bottomMargin = dp(14);
        edCity.setLayoutParams(ecLp);
        right.addView(edCity);

        // Style toggle buttons
        LinearLayout stRow = new LinearLayout(this);
        stRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        stLp.bottomMargin = dp(16);
        stRow.setLayoutParams(stLp);

        final Button bMerc = makeBtn("Mercosul Brasil", plateStyle == PlateGenerator.STYLE_MERCOSUL ? ACCENT : BTN,
                plateStyle == PlateGenerator.STYLE_MERCOSUL ? BG : TXT1);
        bMerc.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        final Button bClas = makeBtn("Cinza Clássica", plateStyle == PlateGenerator.STYLE_CLASSIC ? ACCENT : BTN,
                plateStyle == PlateGenerator.STYLE_CLASSIC ? BG : TXT1);
        bClas.setLayoutParams(lpWeight(1f, 8));
        stRow.addView(bMerc);
        stRow.addView(bClas);
        right.addView(stRow);

        final Runnable updatePreview = new Runnable() {
            @Override public void run() {
                plateText = edPlate.getText().toString();
                plateCity = edCity.getText().toString();
                Bitmap bmp = PlateGenerator.renderPlateBanner(plateText, plateCity, plateStyle, 660, 220);
                ivBanner.setImageBitmap(bmp);
                bMerc.setBackground(makeRounded(plateStyle == PlateGenerator.STYLE_MERCOSUL ? ACCENT : BTN, STROKE, 10, 1));
                bMerc.setTextColor(plateStyle == PlateGenerator.STYLE_MERCOSUL ? BG : TXT1);
                bClas.setBackground(makeRounded(plateStyle == PlateGenerator.STYLE_CLASSIC ? ACCENT : BTN, STROKE, 10, 1));
                bClas.setTextColor(plateStyle == PlateGenerator.STYLE_CLASSIC ? BG : TXT1);
            }
        };
        updatePreview.run();

        bMerc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { plateStyle = PlateGenerator.STYLE_MERCOSUL; updatePreview.run(); }
        });
        bClas.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { plateStyle = PlateGenerator.STYLE_CLASSIC; updatePreview.run(); }
        });

        TextWatcher tw = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { updatePreview.run(); }
            @Override public void afterTextChanged(Editable s) {}
        };
        edPlate.addTextChangedListener(tw);
        edCity.addTextChangedListener(tw);

        Button bApply = makeBtn("Aplicar Placa no Carro 360° e Launcher", GREEN, BG);
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        apLp.bottomMargin = dp(10);
        bApply.setLayoutParams(apLp);
        bApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    plateText = edPlate.getText().toString().trim().toUpperCase(Locale.US);
                    plateCity = edCity.getText().toString().trim().toUpperCase(Locale.US);
                    PlateGenerator.saveToAvm360(plateText, plateCity, plateStyle);
                    if (car3dView != null) {
                        car3dView.setPlateConfig(plateText, plateCity, plateStyle);
                    }
                    Toast.makeText(MainActivity.this,
                            "✓ Placa " + plateText + " aplicada no carro do RegisCar 360 e na Tela Principal!",
                            Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Erro ao salvar placa: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        });
        right.addView(bApply);

        LinearLayout botRow = new LinearLayout(this);
        botRow.setOrientation(LinearLayout.HORIZONTAL);
        botRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        Button bSyncBordo = makeBtn("↻ Buscar do Bordo", BTN, GREEN);
        bSyncBordo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bSyncBordo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (PlateGenerator.hasSyncedPlateFromTripComputer()) {
                    String p = PlateGenerator.readSavedRegisCarPlate();
                    edPlate.setText(p);
                    updatePreview.run();
                    Toast.makeText(MainActivity.this, "Placa carregada do Computador de Bordo: " + p, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "Nenhuma placa cadastrada ainda em Config. → Meu Veículo no Launcher.", Toast.LENGTH_LONG).show();
                }
            }
        });

        Button bRestore = makeBtn("Restaurar Original", BTN, AMBER);
        bRestore.setLayoutParams(lpWeight(1f, 6));
        bRestore.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (PlateGenerator.restoreOriginalPlate()) {
                    Toast.makeText(MainActivity.this, "Placa original restaurada!", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "Nenhum backup de placa original encontrado ainda.", Toast.LENGTH_SHORT).show();
                }
            }
        });

        Button bTest360 = makeBtn("Abrir 360° Agora", BTN, ACCENT);
        bTest360.setLayoutParams(lpWeight(1f, 6));
        bTest360.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchNative360App(); }
        });
        botRow.addView(bSyncBordo);
        botRow.addView(bRestore);
        botRow.addView(bTest360);
        right.addView(botRow);

        split.addView(right);
        contentFrame.addView(split);
    }

    // ---- TAB 3: LIVE CAMERA2 PROBE & VIEWER ----
    private void renderLiveCameraTab() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.setBackground(makeRounded(CARD, STROKE, 16, 1));
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        detectedCams = liveCam.enumerateCameras();

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        tvLiveStatus = new TextView(this);
        tvLiveStatus.setText("Câmeras detectadas pelo Android Camera2: " + detectedCams.size());
        tvLiveStatus.setTextColor(ACCENT);
        tvLiveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvLiveStatus.setTypeface(null, Typeface.BOLD);
        tvLiveStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(tvLiveStatus);

        for (int i = 0; i < detectedCams.size(); i++) {
            final int idx = i;
            final LiveCameraController.CameraInfo ci = detectedCams.get(i);
            boolean sel = (idx == selectedCamIdx);
            TextView pill = makePill("Câm #" + ci.id, sel ? ACCENT : BTN, sel ? BG : TXT1);
            addMarginStart(pill, 6);
            pill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selectedCamIdx = idx;
                    if (avmBridge != null) avmBridge.disconnect();
                    if (liveAvmImage != null) liveAvmImage.setVisibility(View.GONE);
                    if (liveTexture != null && liveTexture.isAvailable()) {
                        liveCam.openCamera(ci, liveTexture);
                    }
                }
            });
            bar.addView(pill);
        }

        TextView btnAvmBridge = makePill("AVM Ao Vivo (Bridge)", Color.parseColor("#0F2D24"), GREEN);
        addMarginStart(btnAvmBridge, 6);
        btnAvmBridge.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                liveCam.closeCamera();
                if (avmBridge != null) avmBridge.connect();
            }
        });
        bar.addView(btnAvmBridge);

        TextView btnSnap = makePill("Capturar Foto", BTN, GREEN);
        addMarginStart(btnSnap, 8);
        btnSnap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (liveAvmImage != null && liveAvmImage.getVisibility() == View.VISIBLE
                        && liveAvmImage.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
                    Bitmap src = ((android.graphics.drawable.BitmapDrawable) liveAvmImage.getDrawable()).getBitmap();
                    if (src != null && !src.isRecycled()) {
                        Bitmap b = src.copy(Bitmap.Config.ARGB_8888, false);
                        if (b != null) {
                            saveBitmapSnapshot(b, "cam_avm_live");
                            b.recycle();
                        }
                    }
                } else if (liveTexture != null && liveTexture.isAvailable()) {
                    Bitmap b = liveTexture.getBitmap();
                    if (b != null) {
                        saveBitmapSnapshot(b, "cam_live");
                        b.recycle();
                    }
                }
            }
        });
        bar.addView(btnSnap);

        TextView btnNative = makePill("Abrir 360° Nativo", ACCENT, BG);
        addMarginStart(btnNative, 6);
        btnNative.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { launchNative360App(); }
        });
        bar.addView(btnNative);
        root.addView(bar);

        FrameLayout camBox = new FrameLayout(this);
        camBox.setBackground(makeRounded(Color.BLACK, STROKE, 12, 1));
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cbLp.topMargin = dp(8);
        camBox.setLayoutParams(cbLp);

        liveTexture = new TextureView(this);
        liveTexture.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        liveTexture.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (!detectedCams.isEmpty()) {
                    int idx = Math.min(selectedCamIdx, detectedCams.size() - 1);
                    liveCam.openCamera(detectedCams.get(idx), liveTexture);
                } else {
                    if (tvLiveStatus != null) {
                        tvLiveStatus.setText("Sem Camera2 livre • tentando conexão automática AVM Bridge (com.ivicar.avm)...");
                        tvLiveStatus.setTextColor(AMBER);
                    }
                    if (avmBridge != null) avmBridge.connect();
                }
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
                liveCam.closeCamera();
                if (avmBridge != null) avmBridge.disconnect();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
        camBox.addView(liveTexture);

        liveAvmImage = new ImageView(this);
        liveAvmImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        liveAvmImage.setVisibility(View.GONE);
        liveAvmImage.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        camBox.addView(liveAvmImage);

        if (detectedCams.isEmpty()) {
            TextView info = new TextView(this);
            info.setText("O hardware desta central mantém as 4 câmeras AHD reservadas ao serviço 360 Panoramic.\nToque em 'Abrir 360° Nativo' acima para visualização 3D ao vivo, ou use a aba 'DVR Vídeos' para assistir e baixar todas as gravações.");
            info.setTextColor(TXT2);
            info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            info.setGravity(Gravity.CENTER);
            info.setPadding(dp(24), dp(24), dp(24), dp(24));
            camBox.addView(info);
        }

        root.addView(camBox);
        contentFrame.addView(root);
    }

    // ---- QR TRANSFER SERVER DIALOG ----
    private void refreshQrPill() {
        if (tvQrPill == null) return;
        boolean on = transferServer != null && transferServer.isRunning();
        tvQrPill.setText(on ? "QR • ON" : "QR Celular");
        tvQrPill.setTextColor(on ? GREEN : ACCENT);
        tvQrPill.setBackground(makeRounded(on ? Color.parseColor("#0F2D24") : CARD, on ? GREEN : STROKE, 14, 1));
    }

    private void openQrTransferDialog() {
        if (!transferServer.isRunning()) {
            if (!transferServer.start()) {
                Toast.makeText(this, "Erro ao abrir servidor na porta " + DvrTransferServer.PORT, Toast.LENGTH_LONG).show();
                return;
            }
            refreshQrPill();
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(18));
        root.setBackgroundColor(BG);

        LinearLayout qrBox = new LinearLayout(this);
        qrBox.setPadding(dp(12), dp(12), dp(12), dp(12));
        qrBox.setBackground(makeRounded(Color.WHITE, ACCENT, 16, 2));
        final ImageView ivQr = new ImageView(this);
        ivQr.setLayoutParams(new LinearLayout.LayoutParams(dp(240), dp(240)));
        qrBox.addView(ivQr);
        root.addView(qrBox);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(20);
        col.setLayoutParams(clp);

        TextView bdg = new TextView(this);
        bdg.setText("BAIXAR VÍDEOS E FOTOS NO CELULAR");
        bdg.setTextColor(ACCENT);
        bdg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bdg.setTypeface(null, Typeface.BOLD);
        col.addView(bdg);

        TextView ttl = new TextView(this);
        ttl.setText("Escaneie o QR Code com o celular");
        ttl.setTextColor(TXT1);
        ttl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setPadding(0, dp(4), 0, dp(8));
        col.addView(ttl);

        TextView desc = new TextView(this);
        desc.setText("1. Conecte o celular no mesmo Wi-Fi ou Hotspot da central.\n"
                + "2. Aponte a câmera para o QR Code ao lado (não precisa instalar app).\n"
                + "3. Baixe qualquer vídeo DVR do pendrive, evidências protegidas ou fotos direto para a galeria do seu celular!");
        desc.setTextColor(TXT2);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        col.addView(desc);

        final TextView tvUrl = new TextView(this);
        tvUrl.setTextColor(ACCENT);
        tvUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvUrl.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvUrl.setPadding(dp(12), dp(8), dp(12), dp(8));
        tvUrl.setBackground(makeRounded(CARD, STROKE, 10, 1));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = dp(10);
        tvUrl.setLayoutParams(ulp);
        col.addView(tvUrl);

        final TextView tvSt = new TextView(this);
        tvSt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvSt.setTypeface(null, Typeface.BOLD);
        tvSt.setPadding(0, dp(8), 0, dp(12));
        col.addView(tvSt);

        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        br.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        Button bPin = makeBtn("Novo PIN", BTN, TXT1);
        bPin.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        final Button bTog = makeBtn("Desligar Servidor", Color.parseColor("#2A1218"), RED);
        bTog.setLayoutParams(lpWeight(1f, 8));
        br.addView(bPin);
        br.addView(bTog);
        col.addView(br);
        root.addView(col);

        final Runnable refresh = new Runnable() {
            @Override public void run() {
                boolean on = transferServer.isRunning();
                String url = transferServer.getAccessUrl();
                tvUrl.setText(on ? url : "Servidor desligado");
                if (on) {
                    ivQr.setImageBitmap(QrCodeGenerator.generateQrBitmap(url, dp(240)));
                    ivQr.setAlpha(1f);
                    tvSt.setText("● Ativo na porta " + DvrTransferServer.PORT
                            + " • " + scanResult.videos.size() + " vídeos • " + scanResult.photos.size() + " fotos"
                            + " • Downloads: " + transferServer.getDownloadCount());
                    tvSt.setTextColor(GREEN);
                    bTog.setText("Desligar Servidor");
                } else {
                    ivQr.setAlpha(0.25f);
                    tvSt.setText("○ Servidor desligado");
                    tvSt.setTextColor(TXT2);
                    bTog.setText("Ligar Servidor");
                }
                refreshQrPill();
            }
        };
        refresh.run();

        bPin.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                transferServer.regeneratePin();
                if (!transferServer.isRunning()) transferServer.start();
                refresh.run();
            }
        });
        bTog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (transferServer.isRunning()) transferServer.stop(); else transferServer.start();
                refresh.run();
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(root)
                .setPositiveButton("Manter Ativo e Fechar", null)
                .create();
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.78f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    // ---- LAUNCH NATIVE 360 PANORAMIC ----
    private void launchNative360App() {
        String[] pkgs = new String[]{"com.ivicar.avm", "com.nwd.preview360"};
        for (String p : pkgs) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(p);
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return;
                }
            } catch (Exception ignored) {}
        }
        Toast.makeText(this, "App 360 Panoramic (com.ivicar.avm) não instalado neste dispositivo", Toast.LENGTH_LONG).show();
    }

    // ---- GITHUB OTA DIALOG ----
    private void openOtaDialog() {
        Toast.makeText(this, "Verificando atualizações no GitHub...", Toast.LENGTH_SHORT).show();
        bg.execute(new Runnable() {
            @Override public void run() {
                final List<UpdateManager.ReleaseInfo> rels = updateManager.fetchReleases();
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (rels.isEmpty()) {
                            Toast.makeText(MainActivity.this, "Versão atual: v" + updateManager.getInstalledVersionName() + " (nenhuma release encontrada)", Toast.LENGTH_LONG).show();
                            return;
                        }
                        String[] items = new String[rels.size()];
                        for (int i = 0; i < rels.size(); i++) {
                            UpdateManager.ReleaseInfo r = rels.get(i);
                            String tag = r.compareToCurrent > 0 ? " [NOVA]" : (r.compareToCurrent == 0 ? " [INSTALADA]" : " [ANTERIOR]");
                            items[i] = r.tagName + tag + " — " + r.publishedAt;
                        }
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Atualizações RegisCar 360 (Atual: v" + updateManager.getInstalledVersionName() + ")")
                                .setItems(items, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int which) {
                                        final UpdateManager.ReleaseInfo chosen = rels.get(which);
                                        Toast.makeText(MainActivity.this, "Baixando " + chosen.tagName + "...", Toast.LENGTH_SHORT).show();
                                        bg.execute(new Runnable() {
                                            @Override public void run() {
                                                final File apk = updateManager.downloadApk(chosen, null);
                                                ui.post(new Runnable() {
                                                    @Override public void run() {
                                                        if (apk != null) updateManager.launchInstaller(apk);
                                                        else Toast.makeText(MainActivity.this, "Falha no download do APK", Toast.LENGTH_LONG).show();
                                                    }
                                                });
                                            }
                                        });
                                    }
                                })
                                .setNegativeButton("Fechar", null)
                                .show();
                    }
                });
            }
        });
    }

    // ---- HELPERS ----
    private String fmtTime(int ms) {
        int sec = Math.max(0, ms / 1000);
        int m = sec / 60;
        int s = sec % 60;
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private TextView makePill(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        tv.setBackground(makeRounded(bg, STROKE, 14, 1));
        return tv;
    }

    private Button makeBtn(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setBackground(makeRounded(bg, STROKE, 10, 1));
        return b;
    }

    private GradientDrawable makeRounded(int fill, int stroke, int radDp, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radDp));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), stroke);
        return gd;
    }

    private LinearLayout.LayoutParams lpWeight(float w, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w);
        lp.leftMargin = dp(leftMarginDp);
        return lp;
    }

    private void addMarginStart(View v, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(dpVal);
        v.setLayoutParams(lp);
    }

    private static Bitmap decodeSampledFile(String path, int maxDim, boolean rgb565) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            int sample = 1;
            while (o.outWidth / sample > maxDim * 2 || o.outHeight / sample > maxDim * 2) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            if (rgb565) o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(path, o);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_MODERATE) {
            if (activeTab != TAB_LIVE && lastLiveAvmBitmap != null && !lastLiveAvmBitmap.isRecycled()) {
                if (liveAvmImage != null) liveAvmImage.setImageDrawable(null);
                lastLiveAvmBitmap.recycle();
                lastLiveAvmBitmap = null;
            }
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (activeTab != TAB_LIVE && lastLiveAvmBitmap != null && !lastLiveAvmBitmap.isRecycled()) {
            if (liveAvmImage != null) liveAvmImage.setImageDrawable(null);
            lastLiveAvmBitmap.recycle();
            lastLiveAvmBitmap = null;
        }
    }

    private int dp(int val) { return Math.round(val * getResources().getDisplayMetrics().density); }
}
