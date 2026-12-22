package com.truehue.camera;

import android.Manifest;
import android.animation.ValueAnimator;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.PixelCopy;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements SensorEventListener {
    private static final int CAMERA_PERMISSION = 1;
    private static final ExecutorService FILES = Executors.newSingleThreadExecutor();
    private static final ExecutorService NEGATIVES = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "TrueHue-DNG"));
    private final Handler main = new Handler(Looper.getMainLooper());

    private CameraScreen ui;
    private CameraInput camera;
    private FrameRenderer renderer;
    private GLSurfaceView surface;
    private OrientationEventListener orientation;
    private SensorManager sensorManager;
    private Sensor accelerometer, gyroscope;
    private final float[] gravity = new float[3];
    private boolean hasGravity, hasMotionSample;
    private float lastGx, lastGy, lastGz;
    private static final long PROOF_STILL_MS = 900;
    private long lastMotionMs;
    private ValueAnimator splitRevealAnim;

    private Uri lastPhoto;
    private int lastPhotoLoadGeneration;
    private PhotoViewer activeViewer;
    private int run, deviceRotation;
    private ScenePalette.Point pickup;
    private ColorSeries series;
    private boolean guideOffered;
    private int stillFormat, stillWidth, stillHeight, previewWidth, previewHeight;
    private int currentLensMm;
    private int mainLensMm = 23;
    private float currentLensBaseFactor = 1f, currentZoomFactor = 1f, currentDigitalZoom = 1f;
    private CameraInput.Lens queuedLens;
    private final Runnable settleZoom = this::settleZoom;
    private long pinchEndedMs;
    private List<CameraInput.Lens> availableLenses = java.util.Collections.emptyList();
    private String selectedLens;

    private boolean sameFrame, keepDng, liveRaw, multiFrame, ultraHdr, showGrid, showHistogram;
    private boolean showProInfo, shutterSound, titaniumChassis, guideShown;
    private boolean proofUnavailable, proofInFlight, waitingForProof, dialogOpen;
    private volatile int proofRevision;
    private PhotoFilter filter;
    private TactileEngine tactile;
    private Bitmap latestLatentPreview;
    private Runnable unregisterTrayBack;
    private boolean compareBaseline; // Set only by the paired instrumented capture test.
    private float userEvBias, manualKelvin, manualTint;
    private boolean highlightProtecting, showingTransientStatus;
    private CameraInput.Telemetry latestTelemetry;
    private boolean foreground, ready, switchingLens;
    private int pendingSaves, transitionToken;
    private long pendingRawBytes, largestRawFrame;
    private long lensSwitchStart;
    private Capture activeCapture, lastCapture;

    // One explicit shooting session. Outstanding saves keep their own series
    // even if a different reference is selected before development completes.
    private static final class ColorSeries {
        final int color;
        int saved;
        boolean matched;

        ColorSeries(int color) { this.color = color; }
    }

    private static final class Capture {
        final long stamp = System.currentTimeMillis();
        final long startMs = SystemClock.elapsedRealtime();
        long feedbackMs, smallPreviewMs = -1, readyAgainMs = -1, publishedMs = -1;
        final int session, format, lensMm, rotation, frames;
        final long frameBytes;
        long heldBytes, firstSensorNs;
        int copiedFrames, mergedFrames;
        final ScenePalette.Point picked;
        final int previewColor;
        final ColorSeries series;
        final PhotoFilter filter;
        final boolean saveDng;
        boolean finished;

        Capture(int session, int format, int lensMm, PhotoFilter filter, boolean keepDng,
                int rotation, ScenePalette.Point pickup, int previewColor, ColorSeries series,
                int frames, long frameBytes) {
            this.frames = frames;
            this.frameBytes = frameBytes;
            this.heldBytes = frameBytes * frames;
            this.previewColor = previewColor;
            this.series = series;
            this.rotation = rotation;
            picked = pickup == null ? null : pickup.rotated(rotation);
            this.session = session;
            this.format = format;
            this.lensMm = lensMm;
            this.filter = filter;
            this.saveDng = keepDng && format == ImageFormat.RAW_SENSOR;
        }
    }

    private boolean isCapturing() {
        return activeCapture != null;
    }

    private final Runnable nextProof = this::requestRawPreview;
    private final Runnable clearStatus = () -> {
        showingTransientStatus = false;
        if (ready && !isCapturing()) setStatus();
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        sameFrame = prefs.getBoolean("sameFrame", false);
        keepDng = prefs.getBoolean("keepDng", false);
        liveRaw = prefs.getBoolean("liveRaw", false);
        multiFrame = prefs.getBoolean("multiFrame", false);
        ultraHdr = prefs.getBoolean("ultraHdr", Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE);
        showGrid = prefs.getBoolean("showGrid", false);
        showHistogram = prefs.getBoolean("showHistogram", false);
        showProInfo = prefs.getBoolean("showProInfo", false);
        shutterSound = prefs.getBoolean("shutterSound", true);
        titaniumChassis = prefs.getBoolean("titaniumChassis", true);
        guideShown = prefs.getBoolean("guideShown", false);
        guideOffered = prefs.getBoolean("guideOffered", false);
        filter = PhotoFilter.fromId(prefs.getString("photoFilter", null));

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setColorMode(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT);
        tactile = new TactileEngine(this);
        ui = new CameraScreen(this);
        ui.setTactileEngine(tactile);
        ui.setTitaniumChassis(titaniumChassis);
        setContentView(ui);
        applySystemBarsTheme(titaniumChassis);
        ui.showThumbnail(null, false);
        ui.setShowGrid(showGrid);
        ui.overlay.setShowHistogram(showHistogram);
        ui.setProInfoVisible(showProInfo);
        updateQuickToggles();
        ui.updateProChips(userEvBias, manualKelvin);

        ui.shutter.setOnClickListener(v -> pressShutter());
        ui.gallery.setOnClickListener(v -> review());
        if (!guideShown) {
            ui.pickReadout.onFirstReading(() -> {
                guideShown = true;
                getPreferences(MODE_PRIVATE).edit().putBoolean("guideShown", true).apply();
            });
        }
        ui.shootColor.setOnClickListener(v -> {
            if (!ready || isCapturing() || dialogOpen || pickup == null) return;
            int color = ui.pickReadout.drawnColorFor(pickup);
            if (color == 0) {
                showTransientStatus("请等色号显示后再试", 1800);
                return;
            }
            setTrayOpen(CameraScreen.TRAY_LENS);
            startColorSeries(color);
        });
        ui.endSeries.setOnClickListener(v -> {
            series = null;
            if (renderer != null) renderer.setColorReference(0);
            ui.setSeries(0, 0, false);
            if (ready && !isCapturing()) showTransientStatus("已结束同色连拍", 1600);
        });
        ui.pickupButton.setOnClickListener(v -> {
            if (!ready || isCapturing() || dialogOpen || renderer == null) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            setTrayOpen(ui.activeTray() == CameraScreen.TRAY_PICK
                    ? CameraScreen.TRAY_LENS : CameraScreen.TRAY_PICK);
        });
        ui.filterButton.setOnClickListener(v -> {
            if (ready && !isCapturing() && !dialogOpen) {
                setTrayOpen(ui.activeTray() == CameraScreen.TRAY_FILTER
                        ? CameraScreen.TRAY_LENS : CameraScreen.TRAY_FILTER);
            }
        });
        ui.evChip.setOnClickListener(v -> {
            if (ready && !isCapturing() && !dialogOpen) {
                setTrayOpen(ui.activeTray() == CameraScreen.TRAY_EV
                        ? CameraScreen.TRAY_LENS : CameraScreen.TRAY_EV);
            }
        });
        ui.wbChip.setOnClickListener(v -> {
            if (ready && !isCapturing() && !dialogOpen) {
                setTrayOpen(ui.activeTray() == CameraScreen.TRAY_WB
                        ? CameraScreen.TRAY_LENS : CameraScreen.TRAY_WB);
            }
        });
        ui.evCloseBtn.setOnClickListener(v -> setTrayOpen(CameraScreen.TRAY_LENS));
        ui.wbCloseBtn.setOnClickListener(v -> setTrayOpen(CameraScreen.TRAY_LENS));
        ui.evResetBtn.setOnClickListener(v -> applyUserEv(0f));
        ui.zoomCloseBtn.setOnClickListener(v -> setTrayOpen(CameraScreen.TRAY_LENS));
        ui.setZoomCollapseListener(() -> setTrayOpen(CameraScreen.TRAY_LENS));
        ui.zoomResetBtn.setOnClickListener(v -> {
            resetZoomToMain1x();
            ui.scheduleZoomAutoCollapse();
        });
        ui.zoomRuler.setListeners(
                factor -> applyContinuousZoom(factor, false),
                ui::scheduleZoomAutoCollapse);
        ui.lensBar.setHorizontalSlideCallbacks(
                dragging -> {
                    if (dragging) {
                        if (!ready || isCapturing() || dialogOpen) return;
                        setTrayOpen(CameraScreen.TRAY_ZOOM);
                        ui.cancelZoomAutoCollapse();
                        ui.zoomRuler.beginExternalDrag(currentZoomFactor);
                    } else {
                        ui.scheduleZoomAutoCollapse();
                    }
                },
                deltaX -> {
                    if (ui.activeTray() == CameraScreen.TRAY_ZOOM) {
                        ui.zoomRuler.dragExternal(deltaX);
                    }
                });

        ui.evWheel.setOnValueChangeListener(this::applyUserEv);
        ui.wbWheel.setOnValueChangeListener(this::applyManualKelvin);
        setupWbPresets();

        ui.hdrToggle.setOnClickListener(v -> {
            if (!ready || isCapturing() || dialogOpen || !canUseUltraHdr(captureFormat() == ImageFormat.RAW_SENSOR)) {
                return;
            }
            ultraHdr = !ultraHdr;
            getPreferences(MODE_PRIVATE).edit().putBoolean("ultraHdr", ultraHdr).apply();
            updateQuickToggles();
            showTransientStatus(ultraHdr ? "亮彩已开 · 阳光和灯光更通透" : "亮彩已关 · 标准亮度出图", 3000);
        });
        ui.gridButton.setOnClickListener(v -> {
            showGrid = !showGrid;
            getPreferences(MODE_PRIVATE).edit().putBoolean("showGrid", showGrid).apply();
            ui.setShowGrid(showGrid);
            updateMotionSensors();
            showTransientStatus(showGrid ? "九宫格与水平仪已开 · 帮你把画面拍端正" : "九宫格与水平仪已关", 2800);
        });

        ui.setFilterOptions(filter, this::selectFilter);
        ui.filterCompareBtn.setOnTouchListener((v, event) -> {
            if (!ready || renderer == null || filter == PhotoFilter.ORIGINAL
                    || ui.activeTray() != CameraScreen.TRAY_FILTER) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelSplitReveal();
                    renderer.setFilterSplit(0.5f);
                    ui.showToneComparison(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!v.isSelected()) return true;
                    ui.showToneComparison(false);
                    animateSplitReveal(0.5f, 0f, 170);
                    return true;
            }
            return false;
        });
        ui.mode.setOnClickListener(v -> chooseMode());
        setupFinderGestures();

        sensorManager = getSystemService(SensorManager.class);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        }

        orientation = new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int angle) {
                if (angle == ORIENTATION_UNKNOWN) return;
                int distance = Math.abs((angle - deviceRotation + 540) % 360 - 180);
                if (distance > 55) deviceRotation = ((angle + 45) / 90 * 90) % 360;
            }
        };
    }

    private void setupWbPresets() {
        String[] labels = {"自动", "灯光", "日光", "阴天"};
        float[] kelvins = {0f, 3600f, 5500f, 7200f};
        for (int i = 0; i < labels.length; i++) {
            final float k = kelvins[i];
            TextView btn = ui.label(labels[i], 11, CameraScreen.INK);
            btn.setGravity(Gravity.CENTER);
            btn.setTag(k);
            btn.setContentDescription(k == 0f ? "自动白平衡" : labels[i] + "，" + Math.round(k) + " K");
            btn.setMinHeight(ui.dp(32));
            btn.setMaxLines(1);
            btn.setPadding(ui.dp(3), ui.dp(4), ui.dp(3), ui.dp(4));
            btn.setBackground(ui.rounded(CameraScreen.ELEVATED, 11, CameraScreen.LINE));
            btn.setForeground(ui.ripple(11));
            btn.setFocusable(true);
            btn.setOnClickListener(v -> {
                applyManualKelvin(k);
                if (k >= 2000f) ui.wbWheel.setValue(k);
                else ui.wbWheel.setValue(5500f);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMarginEnd(ui.dp(4));
            ui.wbPresetRow.addView(btn, lp);
        }
        ui.markWhitePreset(manualKelvin);
    }

    private void movePickup(float x, float y) {
        ScenePalette.Point point = new ScenePalette.Point(x, y);
        if (pickup != null && pickup.x == point.x && pickup.y == point.y) return;
        pickup = point;
        ui.light.loupe.move(point);
        if (!renderer.setPickup(point)) {
            ui.light.loupe.waitForPoint();
            ui.pickReadout.waitForPoint();
        }
    }

    private void startColorSeries(int color) {
        if (color == 0 || isDestroyed() || isFinishing()) return;
        if (series == null || series.color != color) series = new ColorSeries(color);
        series.matched = false;
        if (renderer != null) renderer.setColorReference(color);
        ui.setSeries(color, series.saved, false);
        showTransientStatus("参照 " + ScenePalette.hex(color) + " · 照片保留现场原色", 4200);
    }

    private void setupFinderGestures() {
        ScaleGestureDetector scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(ScaleGestureDetector detector) {
                        if ((!ready && !switchingLens) || isCapturing() || dialogOpen || availableLenses.isEmpty()) return false;
                        float next = currentZoomFactor * detector.getScaleFactor();
                        // Ignore finger jitter at a native stop. Returning false lets
                        // the detector accumulate a deliberate outward gesture.
                        if (!switchingLens && currentDigitalZoom == 1f && next < currentLensBaseFactor
                                && next > currentLensBaseFactor * 0.975f) return false;
                        applyContinuousZoom(next, true);
                        pinchEndedMs = android.os.SystemClock.uptimeMillis();
                        return true;
                    }

                    @Override public void onScaleEnd(ScaleGestureDetector detector) {
                        pinchEndedMs = android.os.SystemClock.uptimeMillis();
                        if (ui.activeTray() == CameraScreen.TRAY_ZOOM) {
                            ui.scheduleZoomAutoCollapse();
                        }
                    }
                });

        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (!ready || isCapturing() || dialogOpen || camera == null) return false;
                if (android.os.SystemClock.uptimeMillis() - pinchEndedMs < 240) return false;
                float vw = ui.viewport.getWidth(), vh = ui.viewport.getHeight();
                if (vw <= 0 || vh <= 0) return false;
                float nx = Math.max(0.05f, Math.min(0.95f, e.getX() / vw));
                float ny = Math.max(0.05f, Math.min(0.95f, e.getY() / vh));
                ui.viewport.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                ui.overlay.showFocus(nx, ny, false);
                camera.focusAndMeter(nx, ny, false);
                onViewfinderMotion();
                showTransientStatus("已对焦 · 上下滑动可调画面亮度", 2400);
                return true;
            }

            @Override public void onLongPress(MotionEvent e) {
                if (!ready || isCapturing() || dialogOpen || camera == null) return;
                if (android.os.SystemClock.uptimeMillis() - pinchEndedMs < 240) return;
                float vw = ui.viewport.getWidth(), vh = ui.viewport.getHeight();
                if (vw <= 0 || vh <= 0) return;
                float nx = Math.max(0.05f, Math.min(0.95f, e.getX() / vw));
                float ny = Math.max(0.05f, Math.min(0.95f, e.getY() / vh));
                ui.viewport.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                ui.overlay.showFocus(nx, ny, true);
                camera.focusAndMeter(nx, ny, true);
                onViewfinderMotion();
                showTransientStatus("已锁定对焦与亮度 · 轻点画面即可解锁", 3200);
            }
        });

        ui.viewport.setOnTouchListener(new View.OnTouchListener() {
            float downY, startEv;
            boolean draggingEv;
            int pickingFinger = MotionEvent.INVALID_POINTER_ID;
            @Override public boolean onTouch(View v, MotionEvent event) {
                // Sampling never enters the AF/AE, exposure-drag or pinch detectors.
                if (ui.activeTray() == CameraScreen.TRAY_PICK) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) pickingFinger = event.getPointerId(0);
                    if (action == MotionEvent.ACTION_CANCEL || !ready || isCapturing() || dialogOpen || renderer == null) {
                        pickingFinger = MotionEvent.INVALID_POINTER_ID;
                        return true;
                    }
                    int finger = event.findPointerIndex(pickingFinger);
                    if (finger < 0) return true;
                    boolean released = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                            && finger == event.getActionIndex();
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || released) {
                        movePickup(event.getX(finger) / Math.max(1, v.getWidth()),
                                event.getY(finger) / Math.max(1, v.getHeight()));
                    }
                    if (released) {
                        pickingFinger = MotionEvent.INVALID_POINTER_ID;
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    return true;
                }
                scaleDetector.onTouchEvent(event);
                if (event.getPointerCount() > 1 || scaleDetector.isInProgress()) {
                    if (draggingEv) ui.overlay.setDraggingEv(false, userEvBias);
                    draggingEv = false;
                    pinchEndedMs = android.os.SystemClock.uptimeMillis();
                    return true;
                }
                detector.onTouchEvent(event);
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = event.getY();
                        startEv = userEvBias;
                        draggingEv = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!ready || isCapturing() || dialogOpen) return false;
                        if (android.os.SystemClock.uptimeMillis() - pinchEndedMs < 200) return true;
                        float dy = event.getY() - downY;
                        if (!draggingEv && Math.abs(dy) > ui.dp(22) && event.getPointerCount() == 1) {
                            draggingEv = true;
                        }
                        if (draggingEv) {
                            float vh = Math.max(1f, ui.viewport.getHeight());
                            float raw = startEv - (dy / (vh * 0.45f)) * 2.0f;
                            float snapped = Math.round(Math.max(-2.0f, Math.min(2.0f, raw)) * 10f) / 10f;
                            if (Math.abs(snapped - userEvBias) >= 0.05f) {
                                applyUserEv(snapped);
                                ui.overlay.setDraggingEv(true, snapped);
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (draggingEv) ui.overlay.setDraggingEv(false, userEvBias);
                        draggingEv = false;
                        return true;
                }
                return false;
            }
        });
    }

    private void applyUserEv(float ev) {
        invalidateProof();
        userEvBias = Math.round(Math.max(-2.0f, Math.min(2.0f, ev)) * 10f) / 10f;
        ui.evWheel.setValue(userEvBias);
        String readout;
        if (Math.abs(userEvBias) < 0.05f) readout = "标准";
        else if (userEvBias > 0) readout = String.format(Locale.ROOT, "变亮 %+.1f", userEvBias);
        else readout = String.format(Locale.ROOT, "变暗 %+.1f", userEvBias);
        ui.evReadout.setText(readout);
        ui.updateProChips(userEvBias, manualKelvin);
        ui.updateTelemetry(latestTelemetry, highlightProtecting, userEvBias);
        if (camera != null) camera.setUserExposureEv(userEvBias);
        scheduleProof();
    }

    private void updateWhitePreview() {
        if (renderer == null) return;
        int scene = captureFormat() == ImageFormat.RAW_SENSOR && latestTelemetry != null
                ? latestTelemetry.kelvin : 0;
        renderer.setWhiteBalancePreview(manualKelvin, manualTint, scene);
    }

    private void applyManualKelvin(float kelvin) {
        invalidateProof();
        manualKelvin = kelvin >= 2000f ? Math.round(kelvin / 100f) * 100f : 0f;
        if (manualKelvin >= 2000f) {
            ui.wbReadout.setText(Math.round(manualKelvin) + " K");
        } else {
            ui.wbReadout.setText("自动");
        }
        ui.markWhitePreset(manualKelvin);
        ui.updateProChips(userEvBias, manualKelvin);
        updateWhitePreview();
        proofUnavailable = false;
        scheduleProof();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (orientation.canDetectOrientation()) orientation.enable();
        updateMotionSensors();
        loadLastPhoto();
        begin();
    }

    @Override protected void onPause() {
        foreground = false;
        orientation.disable();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        stopPreview();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (activeViewer != null) activeViewer.dismiss();
        if (latestLatentPreview != null) {
            latestLatentPreview.recycle();
            latestLatentPreview = null;
        }
        if (tactile != null) tactile.release();
        super.onDestroy();
    }

    private void updateMotionSensors() {
        if (sensorManager == null) return;
        sensorManager.unregisterListener(this);
        if (foreground) {
            hasGravity = false;
            hasMotionSample = false;
            boolean track = liveRaw && !sameFrame;
            int rate = showGrid || track ? SensorManager.SENSOR_DELAY_UI : SensorManager.SENSOR_DELAY_NORMAL;
            if (accelerometer != null) sensorManager.registerListener(this, accelerometer, rate);
            if (track && gyroscope != null) {
                sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME);
            }
        }
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            onAngularVelocity(event.values[0], event.values[1], event.values[2]);
            return;
        }
        if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
        float gx = event.values[0], gy = event.values[1], gz = event.values[2];
        if (hasMotionSample) {
            float delta = Math.abs(gx - lastGx) + Math.abs(gy - lastGy) + Math.abs(gz - lastGz);
            if (delta > 0.30f) onViewfinderMotion();
        }
        lastGx = gx;
        lastGy = gy;
        lastGz = gz;
        hasMotionSample = true;

        float alpha = hasGravity ? 0.18f : 1f;
        gravity[0] += alpha * (gx - gravity[0]);
        gravity[1] += alpha * (gy - gravity[1]);
        gravity[2] += alpha * (gz - gravity[2]);
        hasGravity = true;
        if (showGrid) {
            float roll = (float) Math.toDegrees(Math.atan2(gravity[0], gravity[1]));
            float pitch = (float) Math.toDegrees(Math.atan2(gravity[2], Math.hypot(gravity[0], gravity[1])));
            ui.overlay.setHorizon(roll, pitch);
        }
        ui.setDeviceTilt(Math.max(-1f, Math.min(1f, gravity[0] / 9.81f)),
                Math.max(-1f, Math.min(1f, gravity[1] / 9.81f)));
    }

    // A smooth horizontal pan can leave the gravity vector unchanged.
    void onAngularVelocity(float x, float y, float z) {
        if (x * x + y * y + z * z > .035f * .035f) onViewfinderMotion();
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void begin() { begin(null); }

    private void begin(String switchingTo) {
        boolean permitted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        stopPreview(switchingTo != null && foreground && permitted);
        if (!foreground) return;
        if (!permitted) {
            switchingLens = false;
            ui.coverFinder();
            boolean tried = getPreferences(MODE_PRIVATE).getBoolean("asked", false);
            boolean useSettings = tried && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA);
            ui.status.setText("等待相机权限");
            ui.showMessage("允许使用相机后即可取景", useSettings ? "打开系统设置" : "允许使用相机", v -> {
                if (useSettings) {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                } else {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply();
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
                }
            });
            return;
        }

        int session = run;
        highlightProtecting = false;
        latestTelemetry = null;
        ui.overlay.clearReticle();
        ui.status.setText(switchingTo == null ? "正在打开相机" : "切换至" + switchingTo);
        ui.showMessage(switchingTo == null ? "正在打开后置相机…" : "", "", null);

        CameraInput.Listener callbacks = new CameraInput.Listener() {
            @Override public void onLenses(List<CameraInput.Lens> lenses, String selected) {
                if (session != run) return;
                availableLenses = lenses;
                mainLensMm = 0;
                for (CameraInput.Lens l : lenses) {
                    if ("主摄".equals(l.label) && l.equivalentMm > 0) {
                        mainLensMm = l.equivalentMm;
                        break;
                    }
                }
                if (mainLensMm <= 0 && !lenses.isEmpty() && lenses.get(0).equivalentMm > 0) {
                    mainLensMm = lenses.get(0).equivalentMm;
                }
                if (mainLensMm <= 0) mainLensMm = 23;
                boolean changed = !selected.equals(selectedLens);
                selectedLens = selected;
                for (CameraInput.Lens l : lenses) {
                    if (l.id.equals(selected)) {
                        currentLensMm = l.equivalentMm;
                        currentLensBaseFactor = l.factor(mainLensMm);
                        break;
                    }
                }
                if (changed && queuedLens == null) {
                    currentZoomFactor = currentLensBaseFactor;
                }
                int eqMm = Math.max(1, Math.round(mainLensMm * currentZoomFactor));
                ui.updateZoomReadout(currentZoomFactor, eqMm, false);
                ui.setLenses(lenses, selected, MainActivity.this::onLensPillTapped);
            }

            @Override public void onConfigured(int width, int height, int angle,
                                                int format, int photoW, int photoH) {
                if (session != run) return;
                camera.setUserExposureEv(userEvBias);
                boolean swap = angle % 180 != 0;
                ui.setAspect(swap ? height : width, swap ? width : height);
                stillFormat = format;
                stillWidth = photoW;
                stillHeight = photoH;
                previewWidth = width;
                previewHeight = height;
                applyZoomToStream();
                renderer.setGeometry(width, height, angle);
                updateZoomUi(false);
                displayMode();
                refreshControls();
            }

            @Override public void onTelemetry(CameraInput.Telemetry t) {
                if (session != run) return;
                latestTelemetry = t;
                if (ready && pendingSaves > 0 && !isCapturing()
                        && ui.shutter.isEnabled() != canQueue(nextFrameCount())) {
                    refreshControls();
                    setStatus();
                }
                if (manualKelvin >= 2000f && captureFormat() == ImageFormat.RAW_SENSOR) updateWhitePreview();
                if (pickup == null && activeViewer == null) ui.updateTelemetry(t, highlightProtecting, userEvBias);
            }

            @Override public void onCameraError(String message) {
                if (session == run) showError(message);
            }
        };
        CameraInput outgoing = camera;
        camera = new CameraInput(this, callbacks);

        FrameRenderer.Listener frames = new FrameRenderer.Listener() {
            @Override public void onInputReady(SurfaceTexture input) {
                if (session != run) return;
                ready = false;
                if (activeCapture != null && activeCapture.format == ImageFormat.UNKNOWN) {
                    actionFailed(activeCapture, "快拍已取消，请重试");
                }
                renderer.setFilter(filter);
                renderer.setColorReference(series == null ? 0 : series.color);
                updateWhitePreview();
                renderer.setHistogramEnabled(showHistogram);
                refreshControls();
                float initDigital = Math.max(1f, currentZoomFactor / currentLensBaseFactor);
                renderer.setPreviewZoom(initDigital);
                camera.open(input, selectedLens, multiFrame, initDigital, userEvBias);
            }

            @Override public void onFrameReady() {
                if (session != run) return;
                if (queuedLens != null && !queuedLens.id.equals(selectedLens)) {
                    openQueuedLens();
                    return;
                }
                finishPreviewStart();
            }

            @Override public void onHighlightMeter(boolean protect) {
                if (session == run && ready && !isCapturing() && captureFormat() == ImageFormat.RAW_SENSOR) {
                    highlightProtecting = protect;
                    camera.protectHighlights(protect);
                    if (pickup == null) ui.updateTelemetry(latestTelemetry, highlightProtecting, userEvBias);
                }
            }

            @Override public void onHistogram(float[] bins, float clipFraction) {
                if (session == run && showHistogram) {
                    ui.overlay.setHistogram(bins, clipFraction);
                }
            }

            @Override public void onSceneLight(int[] swatches, int reference, int match) {
                if (session != run || !foreground || pickup != null) return;
                ui.light.update(swatches);
                if (series != null && series.color == reference) {
                    series.matched = match != 0;
                    ui.setSeries(reference, series.saved, series.matched);
                }
            }

            @Override public void onSceneMotion() {
                if (session == run) onViewfinderMotion();
            }

            @Override public void onLoupe(ScenePalette.Point point, int[] patch) {
                if (session == run && foreground && pickup != null && !isCapturing()) {
                    int color = ui.light.sample(point, patch);
                    // Sampled pixels are opaque. Transparent means a stale patch was discarded.
                    if (color != 0) ui.pickReadout.display(point, color);
                }
            }

            @Override public void onPickupUnavailable() {
                if (session != run || !foreground || pickup == null) return;
                setTrayOpen(CameraScreen.TRAY_LENS);
                showTransientStatus("实时拾色暂不可用，拍照后仍可查看色卡", 3200);
            }

            @Override public void onRenderError(String message) {
                if (session == run) showError(message);
            }
        };

        if (outgoing != null) {
            // Xiaomi 17 can abort in the camera provider when a logical
            // device is reconfigured for a different physical RAW sensor.
            // Keep the GL view, but always open a fresh camera connection.
            outgoing.close(() -> {
                if (session == run) renderer.replaceInput(frames);
            });
        } else {
            surface = new GLSurfaceView(this);
            surface.setEGLContextClientVersion(2);
            surface.setEGLConfigChooser(8, 8, 8, 8, 0, 0);
            renderer = new FrameRenderer(surface, frames);
            renderer.setReviewing(activeViewer != null);
            surface.setRenderer(renderer);
            surface.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
            ui.surfaceHost.addView(surface);
            surface.onResume();
        }
        main.postDelayed(() -> {
            if (run == session && foreground && !ready) showError("相机没有送来画面，请重新连接。");
        }, 12000);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == CAMERA_PERMISSION && foreground) begin();
    }

    private void stopPreview() {
        stopPreview(false);
    }

    private void stopPreview(boolean keepTransition) {
        ++run;
        if (series != null) {
            series.matched = false;
            ui.setSeries(series.color, series.saved, false);
        }
        if (!keepTransition) ++transitionToken;
        ready = false;
        main.removeCallbacks(settleZoom);
        if (switchingLens && !keepTransition) currentZoomFactor = currentLensBaseFactor;
        switchingLens = keepTransition;
        if (!keepTransition) queuedLens = null;
        if (activeCapture != null && (waitingForProof || activeCapture.format == ImageFormat.UNKNOWN)) {
            finishCapture(activeCapture);
            notifyPendingSaveFinished();
        }
        activeCapture = null;
        if (!keepTransition) ui.coverFinder();
        cancelSplitReveal();
        if (ui.filterCompareBtn.isSelected()) ui.showToneComparison(false);
        ++proofRevision;
        main.removeCallbacks(nextProof);
        main.removeCallbacks(clearStatus);
        showingTransientStatus = false;
        hideProof();
        proofUnavailable = proofInFlight = waitingForProof = false;
        if (!keepTransition || pickup != null) setTrayOpen(CameraScreen.TRAY_LENS);
        if (camera != null && !keepTransition) {
            camera.close();
            camera = null;
        }
        if (surface != null && !keepTransition) {
            renderer.release();
            surface.onPause();
            ui.surfaceHost.removeView(surface);
            renderer = null;
            surface = null;
        }
        stillFormat = ImageFormat.UNKNOWN;
        ui.dimensions.setText("");
        ui.telemetry.setText("");
        ui.evBadge.setVisibility(View.GONE);
        refreshControls();
    }

    private void showError(String message) {
        stopPreview();
        ui.status.setText("取景已暂停");
        ui.showMessage(message, "重新打开相机", v -> begin());
    }

    private void refreshControls() {
        ui.controls(ready, isCapturing(), switchingLens);
        if (ready && !isCapturing() && !canQueue(nextFrameCount())) {
            ui.shutter.setEnabled(false);
            ui.shutter.setAlpha(0.55f);
        }
        if (lastCapture != null && lastCapture.session == run && lastCapture.readyAgainMs < 0
                && ui.shutter.isEnabled()) {
            lastCapture.readyAgainMs = SystemClock.elapsedRealtime() - lastCapture.startMs;
        }
        updateQuickToggles();
    }

    private void updateQuickToggles() {
        boolean raw = captureFormat() == ImageFormat.RAW_SENSOR;
        boolean controlsEnabled = ready && !isCapturing();
        ui.updateQuickToggle(ui.hdrToggle, canUseUltraHdr(raw), ultraHdr, controlsEnabled);
    }

    private static boolean canUseUltraHdr(boolean raw) {
        return raw && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
    }

    private void showTransientStatus(String text, long durationMs) {
        main.removeCallbacks(clearStatus);
        showingTransientStatus = true;
        ui.status.setText(text);
        ui.refreshMetaVisibility();
        main.postDelayed(clearStatus, durationMs);
    }

    private void setStatus() {
        if (showingTransientStatus) return;
        if (pendingSaves > 0 && !isCapturing()) {
            ui.status.setText(getString(ready && ui.shutter.isEnabled()
                    ? R.string.developing_ready : R.string.developing_full, pendingSaves));
        } else if (pickup != null && !guideShown) {
            ui.status.setText("点选颜色再拍照，色卡会标出这一点");
        } else if (ready && keepDng && captureFormat() != ImageFormat.RAW_SENSOR) {
            ui.status.setText(sameFrame ? "快拍仅保存 JPG" : "当前镜头仅保存 JPG");
        } else if (!showProInfo && ui.rawPreview.getVisibility() == View.VISIBLE) {
            ui.status.setText("成片预览中");
        } else if (ready && !guideShown && !guideOffered && series == null && !dialogOpen
                && ui.activeTray() == CameraScreen.TRAY_LENS) {
            guideOffered = true;
            getPreferences(MODE_PRIVATE).edit().putBoolean("guideOffered", true).apply();
            showTransientStatus("按快门拍照 · 点「拾色」记下颜色", 6000);
            return;
        } else {
            ui.status.setText("");
        }
        ui.refreshMetaVisibility();
    }

    private void applySystemBarsTheme(boolean titanium) {
        android.view.Window w = getWindow();
        int surfaceColor = titanium ? CameraScreen.TITANIUM_BG : CameraScreen.BG;
        w.setStatusBarColor(surfaceColor);
        w.setNavigationBarColor(surfaceColor);
        if (w.peekDecorView() == null) return;
        android.view.WindowInsetsController ctrl = w.getInsetsController();
        if (ctrl != null) {
            int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            ctrl.setSystemBarsAppearance(0, mask);
        }
    }

    private void resetZoomToMain1x() {
        CameraInput.Lens primary = LensCatalog.choose(availableLenses, null);
        if (primary != null) onLensPillTapped(primary);
    }

    private void onLensPillTapped(CameraInput.Lens lens) {
        if (isCapturing() || !foreground || dialogOpen || (!ready && !switchingLens)) return;
        main.removeCallbacks(settleZoom);
        if (!switchingLens && lens.id.equals(selectedLens)) {
            currentZoomFactor = lens.factor(mainLensMm);
            invalidateProof();
            applyZoomToStream();
            updateZoomUi(false);
            scheduleProof();
            return;
        }
        switchLensSmooth(lens, lens.factor(mainLensMm));
    }

    private void updateZoomUi(boolean showBadge) {
        int eqMm = Math.max(1, Math.round(mainLensMm * currentZoomFactor));
        ui.updateZoomReadout(currentZoomFactor, eqMm, showBadge);
        ui.updateActiveLensZoomLabel(queuedLens != null ? queuedLens.id : selectedLens,
                currentZoomFactor, eqMm);
        if (ui.activeTray() == CameraScreen.TRAY_ZOOM) ui.zoomRuler.setValue(currentZoomFactor);
    }

    private void applyZoomToStream() {
        currentDigitalZoom = Math.max(1f, currentZoomFactor / currentLensBaseFactor);
        float hwZoom = Math.min(currentDigitalZoom, camera.maxZoomRatio());
        camera.setZoomRatio(currentDigitalZoom);
        renderer.setPreviewZoom(currentDigitalZoom / Math.max(1f, hwZoom));
    }

    private void finishPreviewStart() {
        queuedLens = null;
        Runnable onRevealed = null;
        if (switchingLens) {
            ++transitionToken;
            applyZoomToStream();
            long start = lensSwitchStart;
            String lens = selectedLens;
            Log.i("TrueHue", "lens=" + lens + " firstFrameMs=" + (SystemClock.elapsedRealtime() - start));
            onRevealed = () -> Log.i("TrueHue", "lens=" + lens + " revealedMs="
                    + (SystemClock.elapsedRealtime() - start));
        }
        switchingLens = false;
        ready = true;
        ui.showMessage("", "", null);
        ui.revealFinder(onRevealed);
        updateZoomUi(false);
        setStatus();
        refreshControls();
        scheduleProof();
    }

    private void openQueuedLens() {
        CameraInput.Lens destination = queuedLens;
        if (destination.id.equals(selectedLens)) {
            // The user returned to the lens which just started.
            finishPreviewStart();
            return;
        }
        queuedLens = null;
        selectedLens = destination.id;
        currentLensBaseFactor = destination.factor(mainLensMm);
        begin(destination.label);
    }

    private void switchLensSmooth(CameraInput.Lens targetLens, float targetZoom) {
        main.removeCallbacks(settleZoom);
        float anchorZoom = currentZoomFactor;
        lensSwitchStart = SystemClock.elapsedRealtime();
        currentZoomFactor = targetZoom;
        queuedLens = targetLens;
        updateZoomUi(ui.activeTray() != CameraScreen.TRAY_ZOOM);
        if (switchingLens) {
            // Coalesce rapid taps until the in-progress session returns.
            ui.scaleTransitionSnapshot(targetZoom, true);
            return;
        }

        int token = ++transitionToken;
        long started = lensSwitchStart;
        switchingLens = true;
        ready = false;
        invalidateProof();
        ui.overlay.clearReticle();
        refreshControls();

        // PixelCopy is decoration only. Never serialize opening the new lens
        // behind the GPU, and discard any copy arriving after the first frame.
        Bitmap snap = transitionBuffer();
        if (snap != null) {
            try {
                PixelCopy.request(surface, snap, result -> {
                    Log.i("TrueHue", "lens=" + targetLens.id + " snapshotMs="
                            + (SystemClock.elapsedRealtime() - started) + " copyResult=" + result);
                    if (token != transitionToken || !foreground) {
                        snap.recycle();
                        return;
                    }
                    if (result == PixelCopy.SUCCESS) {
                        ui.showTransitionSnapshot(snap, anchorZoom);
                        ui.scaleTransitionSnapshot(currentZoomFactor, true);
                    } else {
                        snap.recycle();
                        ui.coverFinder();
                    }
                }, main);
            } catch (IllegalArgumentException | IllegalStateException e) {
                snap.recycle();
                ui.coverFinder();
            }
        } else ui.coverFinder();
        openQueuedLens();
    }

    private Bitmap transitionBuffer() {
        if (surface == null || surface.getWidth() < 2 || surface.getHeight() < 2
                || !surface.getHolder().getSurface().isValid()) return null;
        float scale = Math.min(1f, 720f / Math.max(surface.getWidth(), surface.getHeight()));
        try {
            return Bitmap.createBitmap(Math.max(2, Math.round(surface.getWidth() * scale)),
                    Math.max(2, Math.round(surface.getHeight() * scale)), Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    private void applyContinuousZoom(float targetFactor, boolean showOverlayBadge) {
        if ((!ready && !switchingLens) || isCapturing() || availableLenses.isEmpty()) return;
        main.removeCallbacks(settleZoom);
        invalidateProof();
        float clamped = Math.max(ui.zoomRuler.minFactor(), Math.min(ui.zoomRuler.maxFactor(), targetFactor));
        CameraInput.Lens best = LensCatalog.forZoom(availableLenses, mainLensMm, clamped, selectedLens);
        if (switchingLens) {
            queuedLens = best;
            currentZoomFactor = clamped;
            ui.scaleTransitionSnapshot(clamped, false);
            updateZoomUi(showOverlayBadge);
            return;
        }
        // Widen immediately when the current lens can no longer show the requested field.
        if (clamped < currentLensBaseFactor && !best.id.equals(selectedLens)) {
            switchLensSmooth(best, clamped);
            return;
        }
        currentZoomFactor = clamped;
        applyZoomToStream();
        updateZoomUi(showOverlayBadge);
        // While zooming in the wider lens can still frame the shot. Avoid opening
        // every intermediate lens as the finger sweeps across multiple stops.
        if (!best.id.equals(selectedLens)) main.postDelayed(settleZoom, 140);
        else scheduleProof();
    }

    private void settleZoom() {
        if (!ready || isCapturing() || dialogOpen || availableLenses.isEmpty()) return;
        CameraInput.Lens best = LensCatalog.forZoom(availableLenses, mainLensMm, currentZoomFactor, selectedLens);
        if (!best.id.equals(selectedLens)) switchLensSmooth(best, currentZoomFactor);
    }

    private void cancelSplitReveal() {
        if (splitRevealAnim != null) {
            splitRevealAnim.cancel();
            splitRevealAnim = null;
        }
    }

    private void animateSplitReveal(float from, float to, long durationMs) {
        cancelSplitReveal();
        if (renderer == null) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            renderer.setFilterSplit(to);
            return;
        }
        renderer.setFilterSplit(from);
        splitRevealAnim = ValueAnimator.ofFloat(from, to);
        splitRevealAnim.setDuration(durationMs);
        splitRevealAnim.setInterpolator(new PathInterpolator(0.16f, 1f, 0.3f, 1f));
        splitRevealAnim.addUpdateListener(a -> {
            if (renderer != null) renderer.setFilterSplit((float) a.getAnimatedValue());
        });
        splitRevealAnim.start();
    }

    private void setTrayOpen(int tray) {
        if (ui.activeTray() == tray) return;
        if (tray != CameraScreen.TRAY_LENS && tray != CameraScreen.TRAY_ZOOM) main.removeCallbacks(settleZoom);
        invalidateProof();
        if (tray != CameraScreen.TRAY_LENS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && unregisterTrayBack == null) {
            registerTrayBack();
        } else if (tray == CameraScreen.TRAY_LENS && unregisterTrayBack != null) {
            unregisterTrayBack.run();
            unregisterTrayBack = null;
        }
        if (tray != CameraScreen.TRAY_FILTER) {
            cancelSplitReveal();
            if (renderer != null) renderer.setFilterSplit(0f);
        }
        if (pickup != null) {
            pickup = null;
            if (renderer != null) renderer.setPickup(null);
        }
        if (renderer != null) {
            renderer.setToneSamples(tray == CameraScreen.TRAY_FILTER ? ui::setToneSamples : null);
        }
        ui.showTray(tray);
        if (tray != CameraScreen.TRAY_PICK) ui.updateTelemetry(latestTelemetry, highlightProtecting, userEvBias);
        if (tray == CameraScreen.TRAY_PICK && renderer != null) {
            main.removeCallbacks(clearStatus);
            showingTransientStatus = false;
            movePickup(.5f, .5f);
        }
        ui.updateProChips(userEvBias, manualKelvin);
        if (ready && !isCapturing()) setStatus();
        scheduleProof();
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private void registerTrayBack() {
        OnBackInvokedDispatcher dispatcher = getOnBackInvokedDispatcher();
        OnBackInvokedCallback callback = () -> setTrayOpen(CameraScreen.TRAY_LENS);
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        unregisterTrayBack = () -> dispatcher.unregisterOnBackInvokedCallback(callback);
    }

    private void selectFilter(PhotoFilter selected) {
        if (!ready || isCapturing() || selected == filter) return;
        filter = selected;
        getPreferences(MODE_PRIVATE).edit().putString("photoFilter", filter.id).apply();
        ui.updateFilter(filter);
        cancelSplitReveal();
        renderer.setFilter(filter);
        proofUnavailable = false;
        invalidateProof();
        setStatus();
        scheduleProof();
    }

    @Override public void onBackPressed() {
        if (ui.activeTray() != CameraScreen.TRAY_LENS) setTrayOpen(CameraScreen.TRAY_LENS);
        else super.onBackPressed();
    }

    private int captureFormat() {
        return sameFrame ? ImageFormat.UNKNOWN : stillFormat;
    }

    private void displayMode() {
        int format = captureFormat();
        updateWhitePreview();
        renderer.setMetering(format == ImageFormat.RAW_SENSOR, liveRaw);
        if (format != ImageFormat.RAW_SENSOR) {
            highlightProtecting = false;
            camera.protectHighlights(false);
            ui.updateTelemetry(latestTelemetry, false, userEvBias);
        }
        String label = format == ImageFormat.RAW_SENSOR ? "原彩直出" : format == ImageFormat.JPEG ? "高清直出" : "极速快拍";
        String badge = format == ImageFormat.RAW_SENSOR ? "原彩" : format == ImageFormat.JPEG ? "高清" : "快拍";
        boolean still = format != ImageFormat.UNKNOWN;
        ui.setMode(badge, label, badge, still ? stillWidth : previewWidth, still ? stillHeight : previewHeight);
    }

    private Dialog createGuide() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        TextView intro = ui.label("本色相机，留住让你按下快门的真实颜色。", 13, CameraScreen.MUTED);
        intro.setLineSpacing(ui.dp(2), 1f);
        intro.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(6));
        body.addView(intro);

        body.addView(CameraPanels.section(ui, "3 步快速上手"));
        LinearLayout quickCard = CameraPanels.card(ui);
        quickCard.addView(CameraPanels.guideItem(ui, "1. 连续变焦与切镜头",
                "轻点 0.8× / 1× / 2.6× 切换物理镜头；双指捏合画面或左右滑动变焦条，可平滑连续变焦。"));
        CameraPanels.divider(ui, quickCard);
        quickCard.addView(CameraPanels.guideItem(ui, "2. 轻点对焦 · 上下滑调亮度 · 长按锁定",
                "点画面想拍清楚的地方；手指在画面上下滑可调亮暗；长按可锁定对焦与亮度。"));
        CameraPanels.divider(ui, quickCard);
        quickCard.addView(CameraPanels.guideItem(ui, "3. 轻点色扇，拾起一种颜色",
                "点「拾色」，滑到喜欢的颜色，点色号复制。直接按快门，回看色卡会标出这个位置的成片颜色。"));
        body.addView(quickCard);

        body.addView(CameraPanels.section(ui, "顶部和底部按钮是什么意思？"));
        LinearLayout buttonsCard = CameraPanels.card(ui);
        buttonsCard.addView(CameraPanels.guideItem(ui, "怎么拍一组同色照片？",
                "拾色后点「拍同色」，或在相册色卡点「拍同色」再选色票。左上角保留参照色，取景中发现相近色会提示「近色」。每按一次快门拍一张，点「结束」退出。参照色不会改变照片的颜色、曝光或对焦。"));
        CameraPanels.divider(ui, buttonsCard);
        buttonsCard.addView(CameraPanels.guideItem(ui, "怎么选明暗？",
                "平时用「原彩」。光线太硬，选「柔光」提亮阴影。画面偏灰，选「光影」拉开明暗。点左上角看同一画面的三种效果，按住可与原彩对比。"));
        CameraPanels.divider(ui, buttonsCard);
        buttonsCard.addView(CameraPanels.guideItem(ui, "亮彩（原 ProXDR）",
                "让阳光、灯光和天空在手机屏幕上更有通透立体感，日常推荐开启。"));
        CameraPanels.divider(ui, buttonsCard);
        buttonsCard.addView(CameraPanels.guideItem(ui, "亮度 / 色调",
                "左侧太阳调亮度，右侧圆盘调冷暖。日常用自动，想固定色温时选灯光、日光或阴天，再滑动微调。"));
        CameraPanels.divider(ui, buttonsCard);
        buttonsCard.addView(CameraPanels.guideItem(ui, "九宫格与水平仪",
                "显示构图参考线，画面中央水平线变黄说明手机拿端平了。"));
        body.addView(buttonsCard);

        body.addView(CameraPanels.section(ui, "常见问题与名词解释"));
        LinearLayout faqCard = CameraPanels.card(ui);
        faqCard.addView(CameraPanels.guideItem(ui, "色号能直接用于设计吗？",
                "复制的 HEX 色号采用 sRGB，可粘贴到设计软件。拾色拍照后，若取景和成片的色号不同，色卡会保留两者，点按即可分别复制。选墙漆或面料时请用实物色样确认。"));
        CameraPanels.divider(ui, faqCard);
        faqCard.addView(CameraPanels.guideItem(ui, "原彩直出是什么？",
                "相机从 RAW 显影生成照片，自动白平衡会保留一部分环境光的冷暖。三档明暗共用这套显影。"));
        CameraPanels.divider(ui, faqCard);
        faqCard.addView(CameraPanels.guideItem(ui, "为什么拍一张会有两个文件？",
                "在拍摄设置里勾选「同时保存 RAW 底片（DNG）」后，每张 JPG 会多一份供后期调色的 DNG。取消勾选后，原彩直出仍用 RAW 生成 JPG。"));
        CameraPanels.divider(ui, faqCard);
        faqCard.addView(CameraPanels.guideItem(ui, "自动防过曝是什么？",
                "遇到强光或天空时，相机会自动压低一点亮度，避免亮部惨白没有细节。"));
        CameraPanels.divider(ui, faqCard);
        faqCard.addView(CameraPanels.guideItem(ui, "想看光圈、快门、ISO 等专业参数？",
                "点右上角设置图标，在「拍照辅助」中开启「专业拍摄参数」。"));
        body.addView(faqCard);

        return CameraPanels.sheet(ui, "新手指南", body, "返回设置");
    }

    private void chooseMode() {
        if (!ready || isCapturing() || dialogOpen) return;
        setTrayOpen(CameraScreen.TRAY_LENS);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        boolean rawAvailable = stillFormat == ImageFormat.RAW_SENSOR;
        body.addView(CameraPanels.section(ui, "拍摄"));
        LinearLayout modeCard = CameraPanels.card(ui);
        RadioGroup modes = new RadioGroup(this);
        RadioButton sensor = new RadioButton(this);
        sensor.setId(View.generateViewId());
        sensor.setEnabled(stillFormat != ImageFormat.UNKNOWN);
        if (rawAvailable) {
            CameraPanels.option(ui, sensor, "原彩直出", "用 RAW 生成 JPG，保留更多色彩和细节");
        } else if (stillFormat == ImageFormat.JPEG) {
            CameraPanels.option(ui, sensor, "高清直出", "保存相机的高分辨率照片");
        } else {
            CameraPanels.option(ui, sensor, "当前镜头仅支持快拍", null);
        }
        modes.addView(sensor);
        RadioButton preview = new RadioButton(this);
        preview.setId(View.generateViewId());
        CameraPanels.option(ui, preview, "极速快拍", "直接将取景画面保存为 JPG，不支持亮彩");
        modes.addView(preview);
        modeCard.addView(modes);
        body.addView(modeCard);
        modes.check(captureFormat() == ImageFormat.UNKNOWN ? preview.getId() : sensor.getId());

        CheckBox mfBox = new CheckBox(this);
        CameraPanels.option(ui, mfBox, "暗光多帧降噪", "仅在极暗环境合成多张降噪，拍照等待会变长；默认关闭，日常单帧更快");
        mfBox.setChecked(multiFrame);
        if (rawAvailable) {
            CameraPanels.divider(ui, modeCard);
            modeCard.addView(mfBox);
        }

        CheckBox dngBox = new CheckBox(this);
        dngBox.setChecked(keepDng);
        CameraPanels.divider(ui, modeCard);
        modeCard.addView(dngBox);

        body.addView(CameraPanels.section(ui, "拍照辅助"));
        LinearLayout finderCard = CameraPanels.card(ui);
        CheckBox proof = new CheckBox(this);
        CameraPanels.option(ui, proof, "原彩预览", "停稳后预览成片色彩，移动、调明暗或变焦时保持实时取景");
        proof.setChecked(liveRaw);
        if (rawAvailable) {
            finderCard.addView(proof);
            CameraPanels.divider(ui, finderCard);
        }

        CheckBox proInfoBox = new CheckBox(this);
        CameraPanels.option(ui, proInfoBox, "专业拍摄参数", "显示光圈、快门、ISO 和照片尺寸");
        proInfoBox.setChecked(showProInfo);
        finderCard.addView(proInfoBox);

        CheckBox histBox = new CheckBox(this);
        CameraPanels.option(ui, histBox, "直方图", "显示取景画面的亮度分布");
        histBox.setChecked(showHistogram);
        CameraPanels.divider(ui, finderCard);
        finderCard.addView(histBox);

        CheckBox soundBox = new CheckBox(this);
        CameraPanels.option(ui, soundBox, "快门轻音", "轻柔的镜间快门微声，静音模式自动关闭");
        soundBox.setChecked(shutterSound);
        CameraPanels.divider(ui, finderCard);
        finderCard.addView(soundBox);

        CheckBox chassisBox = new CheckBox(this);
        CameraPanels.option(ui, chassisBox, "石墨灰外观", "使用中性深灰背景，关闭后切换为纯黑");
        chassisBox.setChecked(titaniumChassis);
        CameraPanels.divider(ui, finderCard);
        finderCard.addView(chassisBox);
        body.addView(finderCard);

        Runnable options = () -> {
            boolean canDevelop = sensor.isChecked() && rawAvailable;
            mfBox.setEnabled(canDevelop);
            proof.setEnabled(canDevelop);
            dngBox.setEnabled(canDevelop);
            String dngHint = !rawAvailable ? "当前镜头仅保存 JPG。切回支持原彩直出的镜头后沿用此设置。"
                    : !canDevelop ? "极速快拍仅保存 JPG。切回原彩直出后沿用此设置。"
                    : "开启后，除 JPG 外再保存一份 DNG，方便后期调色。关闭后仍用 RAW 显影，只保存 JPG。";
            CameraPanels.option(ui, dngBox, "同时保存 RAW 底片（DNG）", dngHint);
        };
        options.run();
        modes.setOnCheckedChangeListener((group, id) -> options.run());

        // Stack the guide over the settings sheet so pending edits survive a visit.
        TextView guideLink = CameraPanels.button(ui, "新手指南", false, v -> {
            Dialog guide = createGuide();
            guide.show();
            CameraPanels.fitSheet(guide, ui);
        });
        LinearLayout.LayoutParams guideLp = new LinearLayout.LayoutParams(-1, -2);
        guideLp.topMargin = ui.dp(12);
        body.addView(guideLink, guideLp);

        TextView version = ui.label(installedVersionLabel(), 12, CameraScreen.MUTED);
        version.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams versionLp = new LinearLayout.LayoutParams(-1, -2);
        versionLp.topMargin = ui.dp(14);
        body.addView(version, versionLp);

        dialogOpen = true;
        invalidateProof();
        Dialog dialog = CameraPanels.settingsSheet(ui, body, sheet -> {
            boolean reopenForBuffers = false;
            if (ready) {
                boolean prevMultiFrame = multiFrame;
                if (stillFormat != ImageFormat.UNKNOWN) sameFrame = preview.isChecked();
                multiFrame = mfBox.isChecked();
                keepDng = dngBox.isChecked();
                liveRaw = proof.isChecked();
                updateMotionSensors();
                showProInfo = proInfoBox.isChecked();
                showHistogram = histBox.isChecked();
                shutterSound = soundBox.isChecked();
                titaniumChassis = chassisBox.isChecked();
                reopenForBuffers = (multiFrame != prevMultiFrame) && captureFormat() == ImageFormat.RAW_SENSOR;
                getPreferences(MODE_PRIVATE).edit()
                        .putBoolean("sameFrame", sameFrame)
                        .putBoolean("multiFrame", multiFrame)
                        .putBoolean("keepDng", keepDng)
                        .putBoolean("liveRaw", liveRaw)
                        .putBoolean("showProInfo", showProInfo)
                        .putBoolean("showHistogram", showHistogram)
                        .putBoolean("shutterSound", shutterSound)
                        .putBoolean("titaniumChassis", titaniumChassis)
                        .apply();
                ui.setTitaniumChassis(titaniumChassis);
                applySystemBarsTheme(titaniumChassis);
                ui.overlay.setShowHistogram(showHistogram);
                ui.setProInfoVisible(showProInfo);
                if (renderer != null) renderer.setHistogramEnabled(showHistogram);
                proofUnavailable = false;
                invalidateProof();
                displayMode();
                setStatus();
                refreshControls();
            }
            sheet.dismiss();
            if (reopenForBuffers && foreground) begin();
        });
        dialog.setOnDismissListener(d -> {
            dialogOpen = false;
            scheduleProof();
        });
        dialog.show();
        CameraPanels.fitSheet(dialog, ui);
    }

    private String installedVersionLabel() {
        try {
            String name = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (name != null && !name.isEmpty()) return getString(R.string.camera_version, name);
        } catch (PackageManager.NameNotFoundException e) {
            Log.w("TrueHue", "Cannot read the installed version", e);
        }
        return getString(R.string.camera_version_unknown);
    }

    private void hideProof() {
        if (renderer != null) renderer.watchRawPreview(false);
        ui.rawPreview.setVisibility(View.GONE);
        ui.rawPreview.setImageDrawable(null);
    }

    private void onViewfinderMotion() {
        if (!foreground || !liveRaw || captureFormat() != ImageFormat.RAW_SENSOR) return;
        lastMotionMs = SystemClock.uptimeMillis();
        // Don't churn the main queue at sensor frequency. A pending timer rechecks
        // the quiet time, and any development already running will be discarded.
        if (proofInFlight) ++proofRevision;
        if (ui.rawPreview.getVisibility() == View.VISIBLE) {
            invalidateProof();
            scheduleProof();
        }
    }

    private void invalidateProof() {
        ++proofRevision;
        main.removeCallbacks(nextProof);
        if (ui.rawPreview.getVisibility() == View.VISIBLE) {
            hideProof();
            if (ready && !isCapturing()) setStatus();
        }
    }

    private boolean canPreviewRaw() {
        return ready && foreground && !dialogOpen && !isCapturing() && pendingSaves == 0
                && !proofUnavailable && liveRaw && captureFormat() == ImageFormat.RAW_SENSOR
                && ui.activeTray() == CameraScreen.TRAY_LENS;
    }

    private void scheduleProof() {
        main.removeCallbacks(nextProof);
        if (canPreviewRaw() && !proofInFlight && ui.rawPreview.getVisibility() != View.VISIBLE) {
            main.postDelayed(nextProof, PROOF_STILL_MS);
        }
    }

    private void requestRawPreview() {
        if (!canPreviewRaw() || proofInFlight || ui.rawPreview.getVisibility() == View.VISIBLE) return;
        long remaining = PROOF_STILL_MS - (SystemClock.uptimeMillis() - lastMotionMs);
        if (remaining > 0) {
            main.postDelayed(nextProof, remaining);
            return;
        }
        proofInFlight = true;
        renderer.watchRawPreview(true);
        int session = run;
        int revision = proofRevision;
        PhotoFilter selected = filter;
        RawRenderer.Options opt = buildRenderOptions(selected, false);
        camera.captureRawPreview(new CameraInput.PhotoCallback() {
            @Override public void onImage(Image image, CameraCharacteristics sensor, TotalCaptureResult shot, int angle) {
                Bitmap result = null;
                try {
                    if (revision == proofRevision) {
                        result = RawRenderer.renderPreview(image, sensor, shot, angle, 720, opt);
                    }
                } catch (RuntimeException | OutOfMemoryError ex) {
                    Log.w("TrueHue", "Cannot develop a RAW preview", ex);
                }
                Bitmap shown = result;
                main.post(() -> finishProof(session, revision, shown));
            }
            @Override public void onFailure(String message) { finishProof(session, revision, null); }
        });
    }

    private void finishProof(int session, int revision, Bitmap result) {
        if (session != run) {
            if (result != null) result.recycle();
            return;
        }
        proofInFlight = false;
        if (revision != proofRevision || !canPreviewRaw()) {
            if (result != null) result.recycle();
            renderer.watchRawPreview(false);
        } else if (result == null) {
            proofUnavailable = true;
            hideProof();
            if (!isCapturing() && !showingTransientStatus) ui.status.setText("实景预览已暂停，可正常拍照");
        } else if (Math.abs(result.getWidth() * (float) ui.viewport.getHeight()
                / (result.getHeight() * (float) ui.viewport.getWidth()) - 1f) <= 0.02f) {
            ui.rawPreview.setImageBitmap(result);
            ui.rawPreview.setVisibility(View.VISIBLE);
            setStatus();
        } else {
            result.recycle();
            proofUnavailable = true;
            hideProof();
        }
        if (waitingForProof) {
            waitingForProof = false;
            submitShutter(activeCapture);
        } else if (ui.rawPreview.getVisibility() != View.VISIBLE) {
            scheduleProof();
        }
    }

    private RawRenderer.Options buildRenderOptions(PhotoFilter selected, boolean allowHdr) {
        RawRenderer.Options opt = new RawRenderer.Options();
        opt.ultraHdr = allowHdr && ultraHdr && canUseUltraHdr(captureFormat() == ImageFormat.RAW_SENSOR);
        opt.filter = selected;
        opt.manualKelvin = manualKelvin;
        opt.manualTint = manualTint;
        opt.userEvBias = userEvBias;
        opt.digitalZoom = currentDigitalZoom;
        return opt;
    }

    private int effectiveLensMm() {
        return currentDigitalZoom > 1.01f
                ? Math.max(1, Math.round(currentLensMm * currentDigitalZoom)) : currentLensMm;
    }

    private int nextFrameCount() {
        if (captureFormat() != ImageFormat.RAW_SENSOR || !multiFrame || compareBaseline
                || camera == null || !camera.supportsBurst()) return 1;
        int iso = camera.latestIso();
        long expNs = camera.latestExposureNs();
        boolean burst = effectiveLensMm() >= 45
                ? iso >= 800 || expNs >= 33_333_333L
                : iso >= 1000 || expNs >= 40_000_000L;
        return burst ? (iso >= 1600 ? 4 : 3) : 1;
    }

    private long rawFrameBytes() {
        return captureFormat() == ImageFormat.RAW_SENSOR ? 2L * stillWidth * stillHeight : 0;
    }

    private boolean canQueue(int frames) {
        if (pendingSaves == 0) return true;
        long bytes = rawFrameBytes();
        if (bytes == 0) return pendingSaves < 2;
        // Reserve three float planes, strip scratch, and 64 MiB for DNG/UI.
        // Admission always charges full 16-bit frames. Only a successful lossless
        // copy on EXTRACT can reduce that charge. Never assume a sensor bit depth.
        long work = 8 * Math.max(bytes, largestRawFrame) + (64L << 20);
        return pendingSaves < 4 && pendingRawBytes + frames * bytes + work <= Runtime.getRuntime().maxMemory();
    }

    private void pressShutter() {
        if (!ready || isCapturing() || dialogOpen) return;
        int frames = nextFrameCount();
        if (!canQueue(frames)) {
            refreshControls();
            setStatus();
            return;
        }
        main.removeCallbacks(settleZoom);
        Capture capture = new Capture(run, captureFormat(), effectiveLensMm(), filter, keepDng, deviceRotation,
                pickup, ui.pickReadout.drawnColorFor(pickup), series, frames, rawFrameBytes());
        if (tactile != null) {
            tactile.shutterRelease(ui.shutter);
            tactile.playLeafShutter(shutterSound);
        } else {
            ui.shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        ui.shutterFeedback();
        capture.feedbackMs = SystemClock.elapsedRealtime() - capture.startMs;
        activeCapture = lastCapture = capture;
        latestLatentPreview = null;
        ui.clearDarkroomPreview();
        pendingSaves++;
        pendingRawBytes += capture.heldBytes;
        largestRawFrame = Math.max(largestRawFrame, capture.frameBytes);
        ui.setGalleryProcessing(true);
        if (renderer != null) {
            renderer.captureLatentPreview(capture.rotation, filter, latent -> {
                if (latent == null) return;
                if (isDestroyed() || capture != lastCapture || capture.finished || capture.session != run) {
                    latent.recycle();
                    return;
                }
                latestLatentPreview = latent;
                capture.smallPreviewMs = SystemClock.elapsedRealtime() - capture.startMs;
                ui.startDarkroomDevelop(latent);
                if (activeViewer != null) activeViewer.onLatentPreview(latent);
            });
        }
        invalidateProof();
        main.removeCallbacks(clearStatus);
        showingTransientStatus = false;
        refreshControls();
        ui.status.setText("正在拍摄…");
        ui.refreshMetaVisibility();
        if (proofInFlight) waitingForProof = true;
        else submitShutter(capture);
    }

    private void submitShutter(Capture capture) {
        if (capture.format == ImageFormat.UNKNOWN) {
            renderer.shoot(capture.rotation, capture.filter, bitmap -> {
                if (activeCapture != capture) {
                    bitmap.recycle();
                    return;
                }
                handOffCapture(capture, "正在保存照片…");
                savePreviewFrame(bitmap, capture);
            });
            return;
        }
        long stamp = capture.stamp;
        boolean saveNegative = capture.saveDng;
        PhotoFilter selected = capture.filter;
        boolean compare = compareBaseline;
        int lensMm = capture.lensMm;
        RawRenderer.Options opt = buildRenderOptions(selected, true);
        float jpegCrop = Math.max(1f, opt.digitalZoom / camera.maxZoomRatio());

        if (capture.frames > 1) {
            boolean queued = pendingSaves > 1;
            camera.captureBurst(capture.rotation, capture.frames, saveNegative, new StillStream.BurstCallback() {
                private CompletableFuture<Boolean> negative = CompletableFuture.completedFuture(false);

                @Override public boolean compactWhileQueued() { return queued; }

                @Override public void onProgress(int framesReceived, int totalFrames) {
                    if (activeCapture == capture)
                        ui.status.setText(getString(R.string.burst_progress, framesReceived, totalFrames));
                }

                @Override public void onFirstFrameForDng(Image image, CameraCharacteristics info,
                                                         TotalCaptureResult result, int degrees) {
                    // The DNG is the original first sensor frame, never the merged mosaic.
                    try {
                        RawRenderer.RawSnapshot snap = RawRenderer.extractSnapshot(image, info, result, degrees);
                        negative = CompletableFuture.supplyAsync(() -> savePackedDng(snap, stamp), NEGATIVES);
                    } catch (RuntimeException | OutOfMemoryError e) {
                        Log.w("TrueHue", "Falling back to direct first-frame DNG", e);
                        try {
                            PhotoStore.saveDng(getApplicationContext(), image, info, result, stamp, degrees);
                            negative = CompletableFuture.completedFuture(true);
                        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                            Log.e("TrueHue", "Optional DNG could not be saved", failure);
                        }
                    }
                }

                @Override public void onBurstCaptured(int copied, long firstSensorNs, long storedBytes) {
                    if (capture.finished) return;
                    capture.copiedFrames = copied;
                    capture.firstSensorNs = firstSensorNs;
                    // Even one surviving frame needs room for its full merged mosaic.
                    long charge = Math.max(capture.frameBytes, storedBytes);
                    pendingRawBytes += charge - capture.heldBytes;
                    capture.heldBytes = charge;
                    Log.i("TrueHue", "shot=" + stamp + " copied=" + copied + " storedBytes=" + storedBytes
                            + " pendingRawBytes=" + pendingRawBytes + " native=" + RawKernels.AVAILABLE);
                    handOffCapture(capture, null);
                }

                @Override public void onBurstReady(BurstRawMerger.Result merged, int[] channel,
                                                   int width, int height, CameraCharacteristics info,
                                                   TotalCaptureResult refResult, int degrees,
                                                   float fallbackGuardEv) {
                    opt.fallbackMeteredBiasEv = fallbackGuardEv;
                    int used = merged.frameCount;
                    main.post(() -> {
                        if (capture.finished) return;
                        capture.mergedFrames = used;
                        pendingRawBytes -= capture.heldBytes - capture.frameBytes;
                        capture.heldBytes = capture.frameBytes;
                        if (ready && !isCapturing()) {
                            refreshControls();
                            setStatus();
                        }
                    });
                    long started = SystemClock.elapsedRealtime();
                    try {
                        Bitmap developed = RawRenderer.renderMerged(merged, channel, width, height,
                                info, refResult, degrees, opt);
                        Uri saved;
                        boolean hasDng;
                        try {
                            Log.i("TrueHue", "shot=" + stamp + " frames=" + used + "/" + capture.frames
                                    + " effectiveFrames=" + merged.effectiveFrames + " mergeReadyMs="
                                    + (started - capture.startMs) + " developMs=" + (SystemClock.elapsedRealtime() - started));
                            hasDng = negative.join();
                            saved = PhotoStore.save(getApplicationContext(), developed, stamp, refResult,
                                    RawRenderer.meteredBias(info, refResult), true, false, selected, lensMm);
                        } finally {
                            developed.recycle();
                        }
                        String msg = hasDng ? "JPG + RAW 已保存"
                                : saveNegative ? "JPG 已保存，RAW 写入失败" : "JPG 已保存";
                        photoSaved(saved, opt.ultraHdr ? msg + " · 亮彩" : msg, capture);
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        Log.e("TrueHue", "Cannot save burst capture", e);
                        main.post(() -> actionFailed(capture, "照片保存失败，请检查可用空间后重试"));
                    }
                }

                @Override public void onFailure(String message) {
                    actionFailed(capture, message);
                }
            });
            return;
        }

        camera.capture(capture.rotation, new CameraInput.PhotoCallback() {
            @Override public void onImage(Image image, CameraCharacteristics sensor, TotalCaptureResult shot, int angle) {
                try {
                    if (image.getFormat() == ImageFormat.JPEG) {
                        main.post(() -> handOffCapture(capture, "正在保存照片…"));
                        Uri saved = PhotoStore.saveDeviceJpeg(getApplicationContext(), image, shot, stamp,
                                angle, RawRenderer.meteredBias(sensor, shot), selected,
                                SensorColorMatrix.previewWarmth(opt.manualKelvin),
                                opt.manualKelvin >= 2000f ? opt.manualTint : 0f, jpegCrop, lensMm);
                        photoSaved(saved, "已保存高清 JPG", capture);
                    } else {
                        developPhotoSnapshot(image, sensor, shot, angle, opt, compare, saveNegative, capture);
                    }
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    Log.e("TrueHue", "Cannot save still capture", e);
                    main.post(() -> actionFailed(capture, "照片保存失败，请检查可用空间后重试"));
                }
            }
            @Override public void onFailure(String message) { actionFailed(capture, message); }
        });
    }

    private void developPhotoSnapshot(Image image, CameraCharacteristics sensor, TotalCaptureResult shot,
                                      int angle, RawRenderer.Options opt, boolean compare,
                                      boolean saveNegative, Capture capture) throws IOException {
        long stamp = capture.stamp;
        boolean baselineSaved = false;
        boolean baselineFailed = false;
        if (compare) {
            try {
                Bitmap baseline = RawRenderer.render(image, sensor, shot, angle, false, PhotoFilter.ORIGINAL);
                try {
                    PhotoStore.save(getApplicationContext(), baseline, stamp, shot,
                            RawRenderer.meteredBias(sensor, shot), false, true, PhotoFilter.ORIGINAL, capture.lensMm);
                } finally {
                    baseline.recycle();
                }
                baselineSaved = true;
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.w("TrueHue", "Cannot save baseline companion", e);
                baselineFailed = true;
            }
        }
        RawRenderer.RawSnapshot snap;
        try {
            snap = RawRenderer.extractSnapshot(image, sensor, shot, angle);
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.e("TrueHue", "Saving DNG after RAW snapshot extraction failed", e);
            PhotoStore.saveDng(getApplicationContext(), image, sensor, shot, stamp, angle);
            main.post(() -> actionFailed(capture, "原彩显影失败，已保存原始底片"));
            return;
        }
        long extracted = SystemClock.elapsedRealtime();
        long sensorNs = image.getTimestamp();
        main.post(() -> {
            capture.firstSensorNs = sensorNs;
            capture.copiedFrames = 1;
            handOffCapture(capture, null);
        });
        // Both consumers read the same immutable, unpadded full sensor frame.
        // Return the ImageReader slot without waiting for storage or development.
        CompletableFuture<Boolean> negative = saveNegative
                ? CompletableFuture.supplyAsync(() -> {
                    long writing = SystemClock.elapsedRealtime();
                    boolean saved = savePackedDng(snap, stamp);
                    Log.i("TrueHue", "shot=" + stamp + " dngWriteMs=" + (SystemClock.elapsedRealtime() - writing)
                            + " saved=" + saved);
                    return saved;
                }, NEGATIVES)
                : CompletableFuture.completedFuture(false);
        final boolean finalBaselineSaved = baselineSaved;
        final boolean finalBaselineFailed = baselineFailed;
        StillStream.DEVELOPMENT.execute(() -> {
            Bitmap developed;
            long started = SystemClock.elapsedRealtime();
            try {
                developed = RawRenderer.renderSnapshot(snap, opt);
                Log.i("TrueHue", "shot=" + stamp + " snapshotReadyMs=" + (extracted - capture.startMs)
                        + " queueMs=" + (started - extracted) + " developMs=" + (SystemClock.elapsedRealtime() - started));
            } catch (RuntimeException | OutOfMemoryError e) {
                Log.e("TrueHue", "Cannot develop RAW snapshot", e);
                boolean recovered = negative.join() || savePackedDng(snap, stamp);
                String result = recovered ? "原彩显影失败，已保存原始底片" : "原彩显影失败，底片也未能保存";
                main.post(() -> actionFailed(capture, result));
                return;
            }
            // Keep a pair coherent for review, EXIF checks and deletion.
            boolean hasDng = negative.join() || (saveNegative && savePackedDng(snap, stamp));
            try {
                Uri saved = PhotoStore.save(getApplicationContext(), developed, stamp, shot,
                        RawRenderer.meteredBias(sensor, shot), opt.natural, false, opt.filter, capture.lensMm);
                String message = hasDng ? "JPG + RAW 已保存"
                        : saveNegative ? "JPG 已保存，RAW 写入失败" : "JPG 已保存";
                if (finalBaselineSaved) message += " · 已存对照图";
                else if (finalBaselineFailed) message += " · 对照图保存失败";
                photoSaved(saved, message, capture);
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.e("TrueHue", "Cannot save developed RAW photo", e);
                boolean recovered = hasDng || (!saveNegative && savePackedDng(snap, stamp));
                main.post(() -> actionFailed(capture, recovered ? "JPG 保存失败，已保留原始底片"
                        : "照片保存失败，请检查可用空间后重试"));
            } finally {
                developed.recycle();
            }
        });
    }

    private boolean savePackedDng(RawRenderer.RawSnapshot snapshot, long stamp) {
        try {
            PhotoStore.saveDng(getApplicationContext(), snapshot, stamp);
            return true;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            Log.e("TrueHue", "Cannot save packed DNG", e);
            return false;
        }
    }

    private void savePreviewFrame(Bitmap image, Capture capture) {
        FILES.execute(() -> {
            try {
                Uri saved = PhotoStore.save(getApplicationContext(), image, capture.stamp, null,
                        Float.NaN, false, false, capture.filter, capture.lensMm);
                photoSaved(saved, "已保存快拍 JPG", capture);
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.e("TrueHue", "Cannot save preview capture", e);
                main.post(() -> actionFailed(capture, "照片保存失败，请检查可用空间后重试"));
            } finally {
                image.recycle();
            }
        });
    }

    private void handOffCapture(Capture capture, String message) {
        if (activeCapture != capture) return;
        activeCapture = null;
        refreshControls();
        if (message == null || !ui.shutter.isEnabled()) setStatus();
        else {
            ui.status.setText(message);
            ui.refreshMetaVisibility();
        }
    }

    private boolean finishCapture(Capture capture) {
        if (capture.finished) return false;
        capture.finished = true;
        if (activeCapture == capture) {
            activeCapture = null;
            waitingForProof = false;
        }
        pendingSaves--;
        pendingRawBytes -= capture.heldBytes;
        if (pendingSaves == 0) {
            largestRawFrame = 0;
            latestLatentPreview = null;
        }
        ui.setGalleryProcessing(pendingSaves > 0);
        return true;
    }

    private void photoSaved(Uri saved, String message, Capture capture) {
        long publishedMs = SystemClock.elapsedRealtime() - capture.startMs;
        main.post(() -> {
            boolean currentSession = capture.session == run;
            if (!finishCapture(capture)) return;
            capture.publishedMs = publishedMs;
            if (capture.picked != null) PhotoStore.rememberPick(this, saved, capture.picked, capture.previewColor);
            if (capture.series != null) {
                ColorSeries group = capture.series;
                PhotoStore.rememberReference(this, saved, group.color);
                group.saved++;
                if (series == group && !isDestroyed()) ui.setSeries(group.color, group.saved, group.matched);
            }
            if (capture.stamp >= getPreferences(MODE_PRIVATE).getLong("lastTime", 0)) {
                getPreferences(MODE_PRIVATE).edit().putString("last", saved.toString())
                        .putLong("lastTime", capture.stamp).apply();
                if (!isDestroyed()) {
                    lastPhoto = saved;
                    ui.setGalleryHasPhoto(true);
                    updateThumbnail(saved, foreground && currentSession);
                    if (foreground && currentSession && tactile != null) {
                        tactile.developComplete(ui.gallery);
                    }
                }
            }
            if (activeViewer != null) activeViewer.onPhotoSaved(saved, capture.stamp, pendingSaves > 0);
            refreshControls();
            Log.i("TrueHue", "shot=" + capture.stamp + " dng=" + capture.saveDng
                    + " feedbackDispatchMs=" + capture.feedbackMs + " smallPreviewMs=" + capture.smallPreviewMs
                    + " copiedFrames=" + capture.copiedFrames + " firstSensorNs=" + capture.firstSensorNs
                    + " readyAgainMs=" + capture.readyAgainMs + " publishedMs=" + publishedMs);
            scheduleProof();
            if (currentSession && lastCapture == capture) {
                showTransientStatus(capture.picked == null ? message : "已拾色 · " + message, 1800);
            }
            else if (ready && !isCapturing()) setStatus();
        });
    }

    private void actionFailed(Capture capture, String message) {
        if (!finishCapture(capture)) return;
        notifyPendingSaveFinished();
        refreshControls();
        scheduleProof();
        if (capture.session == run && lastCapture == capture) showTransientStatus(message, 3000);
        else if (ready && !isCapturing()) setStatus();
    }

    private void notifyPendingSaveFinished() {
        if (activeViewer != null && pendingSaves == 0) activeViewer.onPendingSaveFinished();
    }

    private void loadLastPhoto() {
        int generation = ++lastPhotoLoadGeneration;
        Uri previous = lastPhoto;
        FILES.execute(() -> {
            List<PhotoStore.PhotoEntry> recent = PhotoStore.listPhotos(getApplicationContext(), 1);
            SharedPreferences prefs = getPreferences(MODE_PRIVATE);
            String saved = prefs.getString("last", null);
            long recentTime = !recent.isEmpty() ? recent.get(0).takenAt : prefs.getLong("lastTime", 0);
            Uri resolved = !recent.isEmpty() ? recent.get(0).uri : (saved != null ? Uri.parse(saved) : null);
            Bitmap thumb = null;
            try {
                if (resolved != null) thumb = PhotoStore.readThumbnail(getApplicationContext(), resolved, 200);
            } catch (IOException | RuntimeException ex) {
                Log.w("TrueHue", "Cannot load the album thumbnail", ex);
            }
            Bitmap thumbnail = thumb;
            main.post(() -> {
                if (isDestroyed() || generation != lastPhotoLoadGeneration || !Objects.equals(previous, lastPhoto)) return;
                lastPhoto = thumbnail == null && recent.isEmpty() ? null : resolved;
                if (lastPhoto != null) {
                    prefs.edit().putString("last", lastPhoto.toString()).putLong("lastTime", recentTime).apply();
                } else {
                    prefs.edit().remove("last").remove("lastTime").apply();
                }
                ui.showThumbnail(thumbnail, false);
                ui.setGalleryHasPhoto(lastPhoto != null);
            });
        });
    }

    private void updateThumbnail(Uri uri, boolean animate) {
        FILES.execute(() -> {
            try {
                Bitmap thumb = PhotoStore.readThumbnail(getApplicationContext(), uri, 200);
                main.post(() -> {
                    if (!isDestroyed() && uri.equals(lastPhoto)) ui.showThumbnail(thumb, animate && foreground);
                });
            } catch (IOException | RuntimeException ex) {
                main.post(() -> {
                    if (!isDestroyed() && uri.equals(lastPhoto)) {
                        ui.showThumbnail(null, false);
                        ui.setGalleryHasPhoto(true);
                    }
                });
            }
        });
    }

    private void review() {
        if ((lastPhoto == null && pendingSaves == 0) || dialogOpen || !foreground || isFinishing() || isDestroyed()) {
            return;
        }
        setTrayOpen(CameraScreen.TRAY_LENS);
        dialogOpen = true;
        invalidateProof();
        if (renderer != null) renderer.setReviewing(true);
        Bitmap latent = pendingSaves > 0 ? latestLatentPreview : null;
        activeViewer = PhotoViewer.open(this, ui, lastPhoto, pendingSaves > 0, latent, new PhotoViewer.Host() {
            @Override public void onShootColor(int color) {
                startColorSeries(color);
            }

            @Override public void onShare(Uri uri) {
                sharePhoto(uri);
            }

            @Override public void onOpenInGallery(Uri uri) {
                openInGallery(uri);
            }

            @Override public void onLibraryChanged(Uri newestUri, long newestTakenAt) {
                if (isDestroyed()) return;
                SharedPreferences prefs = getPreferences(MODE_PRIVATE);
                if (Objects.equals(lastPhoto, newestUri) && prefs.getLong("lastTime", 0) == newestTakenAt) return;
                ++lastPhotoLoadGeneration;
                lastPhoto = newestUri;
                SharedPreferences.Editor edit = prefs.edit();
                if (newestUri != null) {
                    edit.putString("last", newestUri.toString()).putLong("lastTime", newestTakenAt).apply();
                    updateThumbnail(newestUri, false);
                } else {
                    edit.remove("last").remove("lastTime").apply();
                    ui.showThumbnail(null, false);
                }
            }

            @Override public void onPhotoDeleted(Uri uri) {
                if (!isDestroyed() && uri.equals(lastPhoto)) loadLastPhoto();
            }

            @Override public void onDismiss() {
                activeViewer = null;
                if (renderer != null) renderer.setReviewing(false);
                ui.updateTelemetry(latestTelemetry, highlightProtecting, userEvBias);
                dialogOpen = false;
                scheduleProof();
            }
        });
    }

    private void sharePhoto(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType("image/jpeg")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "分享照片"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有找到可用于分享的应用", Toast.LENGTH_SHORT).show();
        }
    }

    private void openInGallery(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有找到能打开照片的相册", Toast.LENGTH_SHORT).show();
        }
    }
}
