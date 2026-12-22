package com.truehue.camera;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.media.ExifInterface;
import android.media.Image;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.CheckBox;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.GridView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Connected-device check. Takes one photo per native rear lens and one companion DNG. */
public final class LensSmoke extends Instrumentation {
    private static final String DNG_OPTION = "同时保存 RAW 底片（DNG）";
    private Bundle args;
    private long peakJavaBytes, peakNativeBytes;
    private boolean samplingSeries;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        if (Boolean.parseBoolean(args.getString("kernelsOnly", "false"))) {
            Bundle report = new Bundle();
            int result = Activity.RESULT_OK;
            try {
                report.putString("result", RawKernelsCheck.verify());
            } catch (Throwable error) {
                result = Activity.RESULT_CANCELED;
                report.putString("error", error.toString());
                android.util.Log.e("TrueHue.LensSmoke", "Native comparison failed", error);
            }
            finish(result, report);
            return;
        }
        Context target = getTargetContext();
        SharedPreferences prefs = target.getSharedPreferences("MainActivity", Context.MODE_PRIVATE);
        Map<String, ?> before = new HashMap<>(prefs.getAll());
        String[] choices = args.getString("lenses", "主摄,超广角,长焦").split(",");
        boolean includeDng = Boolean.parseBoolean(args.getString("dng", "true"));
        boolean allDng = Boolean.parseBoolean(args.getString("allDng", "false"));
        boolean pickerOnly = Boolean.parseBoolean(args.getString("pickerOnly", "false"));
        boolean previewOnly = Boolean.parseBoolean(args.getString("previewOnly", "false"));
        boolean framingOnly = Boolean.parseBoolean(args.getString("framingOnly", "false"));
        boolean paired = Boolean.parseBoolean(args.getString("compare", "false"));
        boolean exposureOnly = Boolean.parseBoolean(args.getString("exposureOnly", "false"));
        boolean panelsOnly = Boolean.parseBoolean(args.getString("panelsOnly", "false"));
        boolean regressionsOnly = Boolean.parseBoolean(args.getString("regressionsOnly", "false"));
        boolean seriesOnly = Boolean.parseBoolean(args.getString("seriesOnly", "false"));
        boolean tele = seriesOnly && Boolean.parseBoolean(args.getString("tele", "false"));
        boolean burst = Boolean.parseBoolean(args.getString("multi", Boolean.toString(tele)));
        boolean proof = Boolean.parseBoolean(args.getString("liveRaw", "false"));
        Bundle out = new Bundle();
        int code = Activity.RESULT_OK;
        MainActivity activity = null;
        try {
            prefs.edit().putBoolean("sameFrame", false).putBoolean("liveRaw", !exposureOnly && !panelsOnly
                            && !regressionsOnly && !pickerOnly && (!seriesOnly || proof))
                    .putBoolean("multiFrame", !regressionsOnly && (!seriesOnly || burst)).putBoolean("ultraHdr", android.os.Build.VERSION.SDK_INT >= 34)
                    .putBoolean("keepDng", includeDng && !regressionsOnly).putBoolean("guideShown", !panelsOnly)
                    .putBoolean("guideOffered", !panelsOnly)
                    .putString("photoFilter", PhotoFilter.ORIGINAL.id).commit();
            Intent open = new Intent(target, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityMonitor monitor = addMonitor(MainActivity.class.getName(), null, false);
            sendLine("正在打开本色相机");
            target.startActivity(open);
            activity = (MainActivity) waitForMonitorWithTimeout(monitor, 20000);
            if (activity == null) throw new AssertionError("本色相机未进入前台");
            MainActivity launched = activity;
            if (paired) {
                var comparison = MainActivity.class.getDeclaredField("compareBaseline");
                comparison.setAccessible(true);
                comparison.setBoolean(launched, true);
            }
            CameraScreen ui = onUi(() -> (CameraScreen) ((ViewGroup) launched.findViewById(android.R.id.content)).getChildAt(0));
            if (seriesOnly) {
                samplingSeries = true;
                try {
                    verifyColorSeries(launched, ui, prefs, includeDng, tele);
                } finally {
                    samplingSeries = false;
                    sendLine("轮询采样峰值 · Java 堆 " + (peakJavaBytes >> 20) + "/"
                            + (Runtime.getRuntime().maxMemory() >> 20) + " MiB · Native 已分配 "
                            + (peakNativeBytes >> 20) + " MiB");
                }
                out.putString("result", "Colour reference, consecutive captures, photo card and repeat shooting passed.");
            } else if (pickerOnly) {
                verifyPickupTiming(launched, ui);
                out.putString("result", "Live pickup checks passed. Times end at UI draw, not physical display.");
            } else if (previewOnly) {
                verifyMovingPreview(launched, ui);
                out.putString("result", "Stable RAW preview, simulated pan and recovery passed.");
            } else if (framingOnly) {
                verifyFraming(launched, ui);
                out.putString("result", "Stable framing, lens changes, exposure and RAW preference passed.");
            } else if (regressionsOnly) {
                verifyReleaseRegressions(launched, ui);
                out.putString("result", "Capture ownership, album paging and deletion, and DNG recovery passed.");
            } else if (exposureOnly) {
                await("主摄测光就绪", () -> onUi(() -> ui.shutter.isEnabled()), ui);
                verifyExposureControl(launched, ui);
                out.putString("result", "Exposure metering passed.");
            } else if (panelsOnly || Boolean.parseBoolean(args.getString("settingsOnly", "false"))) {
                verifyPanels(target, prefs, ui, includeDng, panelsOnly);
                if (panelsOnly) {
                    out.putString("result", "Camera controls and panels passed.");
                } else {
                    verifyFilters(target, prefs, ui);
                    out.putString("result", "Settings, photo review, filter selection, RAW and viewfinder filter saves passed.");
                }
            } else {
                for (int i = 0; i < choices.length; i++) {
                    checkLens(target, prefs, ui, choices[i], includeDng && (allDng || paired || i == 0), paired);
                    if (includeDng && !allDng && !paired && i == 0 && choices.length > 1) toggleDng(prefs, ui);
                }
                out.putString("result", "All requested lenses passed.");
            }
        } catch (Throwable e) {
            code = Activity.RESULT_CANCELED;
            out.putString("error", e.toString());
            android.util.Log.e("TrueHue.LensSmoke", "Instrumentation failed", e);
        } finally {
            if (activity != null && !finishCamera(activity)) {
                code = Activity.RESULT_CANCELED;
                out.putString("teardownError", "相机关闭或页面退出超时");
            }
            SharedPreferences.Editor edit = prefs.edit();
            for (String k : new String[]{"sameFrame", "liveRaw", "multiFrame", "ultraHdr", "keepDng", "guideShown", "guideOffered", "showProInfo", "showHistogram"}) {
                if (before.containsKey(k)) edit.putBoolean(k, (Boolean) before.get(k));
                else edit.remove(k);
            }
            if (before.containsKey("photoFilter")) edit.putString("photoFilter", (String) before.get("photoFilter"));
            else edit.remove("photoFilter");
            if (regressionsOnly) {
                edit.putString("last", (String) before.get("last"));
                if (before.containsKey("lastTime")) edit.putLong("lastTime", (Long) before.get("lastTime"));
                else edit.remove("lastTime");
            }
            edit.commit();
            finish(code, out);
        }
    }

    // Instrumentation.finish terminates the host process. Keep the preview surface alive
    // through Camera2.close, then give the Activity time to run onPause/onDestroy.
    private boolean finishCamera(MainActivity activity) {
        CountDownLatch released = new CountDownLatch(1);
        runOnMainSync(() -> {
            CameraInput camera = (CameraInput) field(activity, "camera");
            if (camera == null) released.countDown();
            else camera.close(released::countDown);
        });
        boolean closed = false;
        try {
            closed = released.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            runOnMainSync(activity::finish);
        }
        boolean destroyed = waitFor(5000, () -> onUi(activity::isDestroyed));
        android.util.Log.i("TrueHue.LensSmoke", "cameraReleased=" + closed + " activityDestroyed=" + destroyed);
        return closed && destroyed;
    }

    private void verifyColorSeries(MainActivity activity, CameraScreen ui, SharedPreferences prefs,
                                   boolean dng, boolean tele) throws Exception {
        int count = Integer.parseInt(args.getString("shots", "2"));
        if (count < 2 || count > 5) throw new IllegalArgumentException("连拍测试支持 2 到 5 张");
        boolean requireBurst = Boolean.parseBoolean(args.getString("requireBurst", "false"));
        String name = tele ? "长焦" : "主摄";
        selectLens(ui, name);
        await("原彩直出", () -> onUi(() -> ui.shutter.isEnabled()
                && Integer.valueOf(ImageFormat.RAW_SENSOR).equals(field(activity, "stillFormat"))), ui);
        Object framing = onUi(() -> finderBounds(ui));
        onUi(ui.pickupButton::performClick);
        await("参照色", () -> onUi(() -> ui.pickReadout.isEnabled()
                && field(ui.pickReadout, "drawnCode") != null), ui);
        int target = onUi(() -> {
            int drawn = (int) field(ui.pickReadout, "drawnColor");
            ui.shootColor.performClick();
            return drawn;
        });
        if (target == 0 || !onUi(() -> ui.endSeries.isShown() && !ui.pickReadout.isShown()
                && framing.equals(finderBounds(ui)) && Integer.valueOf(target).equals(field(ui, "reference"))
                && field(activity, "pickup") == null && field(activity, "filter") == PhotoFilter.ORIGINAL)) {
            throw new AssertionError("参照色、影调或构图异常");
        }
        // Immediately after a lens switch, the first preview can precede the new
        // sensor's exposure metadata. Wait only before starting the timed series.
        if (requireBurst) {
            await("暗光多帧就绪，请在暗处放稳手机", () -> onUi(() -> ui.shutter.isEnabled()
                    && (int) invoke(activity, "nextFrameCount", new Class<?>[0]) >= 3), ui);
        }
        Object[] shots = new Object[count];
        for (int i = 0; i < shots.length; i++) {
            await("快门可再次响应", () -> onUi(ui.shutter::isEnabled), ui);
            shots[i] = onUi(() -> {
                ui.shutter.performClick();
                return field(activity, "lastCapture");
            });
            if (shots[i] == null || (i > 0 && shots[i] == shots[i - 1]))
                throw new AssertionError("第 " + (i + 1) + " 次快门未接收");
            sendLine(name + " 第 " + (i + 1) + " 次快门距首次 "
                    + ((long) field(shots[i], "startMs") - (long) field(shots[0], "startMs")) + " ms");
        }
        // Open review while the last shot is still developing. Do not send
        // anything. The share action must never target the preceding frame.
        onUi(ui.gallery::performClick);
        if (!waitFor(45000, () -> onUi(() -> {
            boolean pending = (int) field(activity, "pendingSaves") > 0;
            Object viewer = field(activity, "activeViewer");
            if (pending && viewer != null && ((View) field(viewer, "shareButton")).isEnabled())
                throw new AssertionError("显影期间误开放上一张分享");
            return !pending && ui.shutter.isEnabled() && Integer.valueOf(count).equals(field(ui, "seriesCount"));
        }))) {
            throw new AssertionError("连拍未按快门次数生成同色照片");
        }
        await("最新成片可分享", () -> onUi(() -> {
            Object viewer = field(activity, "activeViewer");
            return viewer != null && ((View) field(viewer, "shareButton")).isEnabled()
                    && prefs.getString("last", "").equals(String.valueOf(field(viewer, "displayedUri")));
        }), ui);
        sendLine("末张快门至回看分享按钮可用（含轮询） "
                + (SystemClock.elapsedRealtime() - (long) field(shots[count - 1], "startMs")) + " ms");
        long lastStart = (long) field(shots[count - 1], "startMs");
        sendLine("首张按下到末张发布 "
                + (lastStart - (long) field(shots[0], "startMs") + (long) field(shots[count - 1], "publishedMs"))
                + " ms · 原生计算 " + RawKernels.AVAILABLE);
        ContentResolver resolver = activity.getContentResolver();
        Uri newest = null;
        long lastSensor = -1;
        if ((long) onUi(() -> field(activity, "pendingRawBytes")) != 0L)
            throw new AssertionError("显影完成后未释放 RAW 排队额度");
        for (Object shot : shots) {
            long sensor = (long) field(shot, "firstSensorNs");
            int planned = (int) field(shot, "frames");
            int copied = (int) field(shot, "copiedFrames");
            int fused = (int) field(shot, "mergedFrames");
            if (sensor <= 0 || sensor <= lastSensor || copied != planned)
                throw new AssertionError("传感器时间戳或 RAW 帧数异常 " + sensor + " " + copied + "/" + planned);
            if (requireBurst && (planned < 3 || fused < 2))
                throw new AssertionError("本次未覆盖暗光多帧合成，请在暗处放稳手机后重试");
            sendLine("首帧传感器间隔 " + (lastSensor < 0 ? "首张" : (sensor - lastSensor) / 1_000_000 + " ms")
                    + " · RAW " + copied + "/" + planned + " · " + (planned == 1 ? "单帧" : "参与合成 " + fused));
            lastSensor = sensor;
            long stamp = (long) field(shot, "stamp");
            String filename = new SimpleDateFormat("'TH_'yyyyMMdd_HHmmss_SSS'.jpg'", Locale.ROOT)
                    .format(new Date(stamp));
            Uri images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            try (Cursor cursor = resolver.query(images, new String[]{"_id"},
                    "relative_path = ? AND _display_name = ? AND is_pending = 0",
                    new String[]{"DCIM/TrueHue/", filename}, null)) {
                if (cursor == null || !cursor.moveToFirst()) throw new AssertionError("未找到 " + filename);
                newest = ContentUris.withAppendedId(images, cursor.getLong(0));
            }
            if (PhotoStore.reference(activity, newest) != target || PhotoStore.pickedPoint(activity, newest) != null)
                throw new AssertionError("参考色混入了成片实测色号");
            verifyOutput(resolver, newest, name, dng, false, -1);
            if ((long) field(shot, "readyAgainMs") < 0 || (long) field(shot, "publishedMs") < 0)
                throw new AssertionError("拍摄计时缺失");
            sendLine("DNG=" + dng + " · 反馈请求 " + field(shot, "feedbackMs") + " ms · 回看小图 "
                    + field(shot, "smallPreviewMs") + " ms · 可再拍 " + field(shot, "readyAgainMs")
                    + " ms · 成片发布 " + field(shot, "publishedMs") + " ms");
        }
        if (count >= 3 && (int) field(shots[0], "frames") == 1
                && (int) field(shots[1], "frames") == 1 && Runtime.getRuntime().maxMemory() >= (512L << 20)
                && (long) field(shots[2], "startMs") - (long) field(shots[0], "startMs")
                    >= (long) field(shots[0], "publishedMs"))
            throw new AssertionError("第三张仍在等待首张保存");
        if (!newest.toString().equals(prefs.getString("last", ""))) throw new AssertionError("相册顺序错误");
        await("回看页一键再拍", () -> onUi(() -> clickContentDesc("沿用参照色 " + ScenePalette.hex(target))), ui);
        await("沿用原组与张数", () -> onUi(() -> field(activity, "activeViewer") == null
                && ui.endSeries.isShown() && Integer.valueOf(count).equals(field(ui, "seriesCount"))
                && Integer.valueOf(target).equals(field(ui, "reference"))), ui);
        onUi(ui.endSeries::performClick);
        if (onUi(() -> ui.endSeries.isShown() || field(activity, "series") != null))
            throw new AssertionError("未退出同色连拍");
        onUi(ui.gallery::performClick);
        await("可分享成片", () -> onUi(() -> dialogText("色卡") != null && dialogText("色卡").isEnabled()), ui);
        clickDialogText("色卡");
        await("显示同色参照", () -> onUi(() -> hasText("继续拍同色") && hasText("点色票复制 HEX")), ui);
        await("继续拍同色", () -> onUi(() -> clickContentDesc("继续拍同色 " + ScenePalette.hex(target))), ui);
        await("按原参照色再拍", () -> onUi(() -> field(activity, "activeViewer") == null
                && ui.endSeries.isShown() && Integer.valueOf(target).equals(field(ui, "reference"))), ui);
        onUi(ui.gallery::performClick);
        clickDialogText("色卡");
        clickDialogText("拍同色");
        int[] swatch = new int[1];
        await("从成片另选颜色", () -> onUi(() -> {
            View tile = findContentDesc("以此色连拍");
            if (!(tile instanceof TextView label)) return false;
            swatch[0] = android.graphics.Color.parseColor(label.getText().toString());
            return tile.performClick();
        }), ui);
        await("回到取景", () -> onUi(() -> field(activity, "activeViewer") == null && ui.endSeries.isShown()
                && Integer.valueOf(swatch[0]).equals(field(ui, "reference"))
                && framing.equals(finderBounds(ui)) && ui.shutter.isEnabled()), ui);
        onUi(ui.endSeries::performClick);
    }

    private void verifyMovingPreview(MainActivity activity, CameraScreen ui) {
        Supplier<Boolean> proofVisible = () -> onUi(() -> ui.shutter.isEnabled()
                && ui.rawPreview.getVisibility() == View.VISIBLE && ui.rawPreview.getDrawable() != null);
        await("静止时原彩预览", proofVisible, ui);
        var first = onUi(ui.rawPreview::getDrawable);
        SystemClock.sleep(1600);
        if (!onUi(() -> first == ui.rawPreview.getDrawable() && !(boolean) field(activity, "proofInFlight"))) {
            throw new AssertionError("静止时重复生成了原彩预览，请在固定场景中测试");
        }
        sendLine("开始模拟转动，检查实时取景与快门");
        long start = SystemClock.elapsedRealtime();
        int samples = 0;
        do {
            if (!onUi(() -> {
                activity.onAngularVelocity(0f, .12f, 0f);
                return ui.rawPreview.getVisibility() != View.VISIBLE && ui.rawPreview.getDrawable() == null
                        && !(boolean) field(activity, "proofInFlight") && ui.shutter.isEnabled();
            })) throw new AssertionError("移动时静态预览遮住取景、正在请求 RAW 或快门不可用");
            samples++;
            SystemClock.sleep(20);
        } while (SystemClock.elapsedRealtime() - start < 10000);
        long still = SystemClock.elapsedRealtime();
        sendLine("连续转动 " + (still - start) + " ms，检查 " + samples + " 次");
        if (!onUi(() -> (boolean) field(ui.light, "received"))) throw new AssertionError("未收到实时色卡");
        await("停稳后恢复原彩预览", proofVisible, ui);
        sendLine("停稳至原彩预览恢复（含轮询等待） " + (SystemClock.elapsedRealtime() - still) + " ms");

        // Start and invalidate a real request in one UI turn so the callback cannot win the race.
        if (!onUi(() -> {
            invoke(activity, "invalidateProof", new Class<?>[0]);
            invoke(activity, "requestRawPreview", new Class<?>[0]);
            activity.onAngularVelocity(.2f, 0f, 0f);
            return (boolean) field(activity, "proofInFlight");
        })) throw new AssertionError("未发起待取消的原彩预览");
        await("移动时丢弃未完成的原彩预览", () -> onUi(() -> !(boolean) field(activity, "proofInFlight")), ui);
        if (proofVisible.get()) throw new AssertionError("过期预览重新遮住了实时取景");
        await("丢弃旧预览后再次停稳", proofVisible, ui);
        sendLine("移动时丢弃过期预览，再次停稳后恢复成功");
    }

    private Rect finderBounds(CameraScreen ui) {
        Rect r = new Rect(0, 0, ui.viewport.getWidth(), ui.viewport.getHeight());
        ui.offsetDescendantRectToMyCoords(ui.viewport, r);
        return r;
    }

    // Connected-device timing, intentionally separate from photo capture tests.
    // Feed events on display ticks. Measure only when the exact point is about to
    // draw with its own HEX. Report coalesced moves too, not just the fast ones.
    private void verifyPickupTiming(MainActivity activity, CameraScreen ui) throws Exception {
        await("取景就绪", () -> onUi(ui.shutter::isEnabled), ui);
        Rect bounds = onUi(() -> finderBounds(ui));
        onUi(ui.pickupButton::performClick);
        await("拾色首帧", () -> onUi(() -> ui.pickReadout.isEnabled()
                && field(ui.pickReadout, "drawnCode") != null), ui);
        class Stroke implements Choreographer.FrameCallback, ViewTreeObserver.OnDrawListener {
            final CountDownLatch done = new CountDownLatch(1);
            final List<Long> samples = new ArrayList<>();
            final int steps;
            final boolean sequential;
            boolean stopped, waiting;
            int sent;
            long first, last, previousDraw, longestGap, down, released;
            Object goal;

            Stroke(int steps, boolean sequential) {
                this.steps = steps;
                this.sequential = sequential;
            }

            void start() {
                ui.viewport.getViewTreeObserver().addOnDrawListener(this);
                Choreographer.getInstance().postFrameCallback(this);
            }

            @Override public void doFrame(long frameTimeNanos) {
                if (stopped || sent == steps) return;
                float f = sent / (steps - 1f);
                float x = sequential ? (sent % 2 == 0 ? .09f : .91f) : .08f + .84f * f;
                float y = sequential ? .08f + .84f * f : .49f + .18f * (float)Math.sin(6 * Math.PI * f);
                int action = sent == 0 ? MotionEvent.ACTION_DOWN
                        : sent == steps - 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                long now = SystemClock.uptimeMillis();
                if (sent == 0) down = now;
                MotionEvent event = MotionEvent.obtain(down, now, action,
                        x * ui.viewport.getWidth(), y * ui.viewport.getHeight(), 0);
                last = System.nanoTime();
                if (sent == 0) first = previousDraw = last;
                ui.viewport.dispatchTouchEvent(event);
                event.recycle();
                sent++;
                goal = field(activity, "pickup");
                waiting = true;
                if (!sequential && sent < steps) Choreographer.getInstance().postFrameCallback(this);
            }

            @Override public void onDraw() {
                if (!waiting || stopped || goal == null || !ui.pickReadout.isEnabled()
                        || field(ui.light.loupe, "sampled") != goal) return;
                if (!field(ui.light.loupe, "color").equals(field(ui.pickReadout, "displayed"))) return;
                long end = System.nanoTime();
                waiting = false;
                samples.add(end - last);
                longestGap = Math.max(longestGap, end - previousDraw);
                previousDraw = end;
                if (sent == steps) {
                    released = end - last;
                    done.countDown();
                } else if (sequential) Choreographer.getInstance().postFrameCallback(this);
            }

            void stop() {
                stopped = true;
                Choreographer.getInstance().removeFrameCallback(this);
                ui.viewport.getViewTreeObserver().removeOnDrawListener(this);
            }

            void report() {
                int n = samples.size();
                samples.sort(null);
                if (n < 2) throw new AssertionError("拖动期间没有持续更新");
                sendLine(String.format(Locale.ROOT,
                        "%s · 有效绘制 %d/%d · %.1f 次/秒 · 输入到绘制 P50 %.1f / P95 %.1f ms · 最长间隔 %.1f ms · 松手 %.1f ms",
                        sequential ? "跨区跳转" : "连续拖动", n, steps, (n - 1) * 1e9 / (previousDraw - first),
                        samples.get((n - 1) / 2) / 1e6, samples.get((int)Math.ceil(n * .95) - 1) / 1e6,
                        longestGap / 1e6, released / 1e6));
            }
        }
        for (Stroke stroke : new Stroke[]{new Stroke(40, true), new Stroke(180, false)}) {
            runOnMainSync(stroke::start);
            try {
                if (!stroke.done.await(15, TimeUnit.SECONDS)) throw new AssertionError("未画出松手位置的色号");
            } finally {
                runOnMainSync(stroke::stop);
            }
            stroke.report();
        }
        boolean held = onUi(() -> {
            ColorCodeBar bar = ui.pickReadout;
            String visible = (String) field(bar, "drawnCode");
            if (visible == null) return false;
            ScenePalette.Point here = (ScenePalette.Point) field(activity, "pickup");
            int previous = bar.drawnColorFor(here);
            if (previous == 0 || bar.drawnColorFor(new ScenePalette.Point(.1f, .1f)) != 0) return false;
            int changed = previous ^ 0x00ffffff;
            bar.display(here, changed);
            if (bar.drawnColorFor(here) != previous) return false;
            long time = SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 8, 8, 0);
            bar.dispatchTouchEvent(down);
            bar.display(here, changed);
            boolean frozen = visible.equals(field(bar, "code"));
            // Cancel so timing checks never overwrite the user's clipboard.
            down.setAction(MotionEvent.ACTION_CANCEL);
            bar.dispatchTouchEvent(down);
            down.recycle();
            return frozen;
        });
        if (!held) throw new AssertionError("没有固定按下前可见的色号");
        onUi(ui.pickupButton::performClick);
        waitForIdleSync();
        if (!onUi(() -> bounds.equals(finderBounds(ui)) && !ui.pickReadout.isShown()
                && field(activity, "pickup") == null)) throw new AssertionError("退出拾色后取景状态异常");
    }

    private void verifyFraming(MainActivity activity, CameraScreen ui) throws Exception {
        await("取景就绪", () -> onUi(ui.shutter::isEnabled), ui);
        Object renderer = onUi(() -> field(activity, "renderer"));
        Object surface = onUi(() -> field(activity, "surface"));
        Object session = onUi(() -> field(activity, "run"));
        Object selected = onUi(() -> field(activity, "selectedLens"));
        Object raw = onUi(() -> field(activity, "keepDng"));
        onUi(() -> {
            invoke(activity, "applyUserEv", new Class<?>[]{float.class}, 0.7f);
            invoke(activity, "applyContinuousZoom", new Class<?>[]{float.class, boolean.class}, 1.1f, false);
            return null;
        });
        waitForIdleSync();
        Rect bounds = onUi(() -> finderBounds(ui));
        Object zoom = onUi(() -> field(activity, "currentZoomFactor"));
        Object digital = onUi(() -> field(activity, "currentDigitalZoom"));
        onUi(ui.pickupButton::performClick);
        await("拾色放大镜实时采样", () -> onUi(() -> ui.light.loupe.isShown()
                && Boolean.TRUE.equals(field(ui.light.loupe, "filled"))), ui);
        onUi(() -> {
            long t = android.os.SystemClock.uptimeMillis();
            for (int a : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE,
                    android.view.MotionEvent.ACTION_UP}) {
                float y = a == android.view.MotionEvent.ACTION_DOWN ? .20f : .73f;
                android.view.MotionEvent e = android.view.MotionEvent.obtain(t, t, a,
                        ui.viewport.getWidth() * .34f, ui.viewport.getHeight() * y, 0);
                ui.viewport.dispatchTouchEvent(e);
                e.recycle();
            }
            return null;
        });
        await("松手位置的色号", () -> onUi(() -> ui.pickReadout.isEnabled()
                && field(ui.light.loupe, "sampled") == field(activity, "pickup")), ui);
        if (!onUi(() -> {
            ScenePalette.Point p = (ScenePalette.Point) field(activity, "pickup");
            return Math.abs(p.x - .34f) < .001f && Math.abs(p.y - .73f) < .001f
                    && Math.abs((float) field(activity, "userEvBias") - .7f) < .001f
                    && bounds.equals(finderBounds(ui)) && session.equals(field(activity, "run"))
                    && zoom.equals(field(activity, "currentZoomFactor")) && ui.shutter.isEnabled();
        })) throw new AssertionError("拾色改变了亮度、镜头或构图");
        if (!onUi(() -> ui.pickReadout.isEnabled() && ui.pickReadout.isShown()
                && ui.pickReadout.getContentDescription().toString().matches(".*#[0-9A-F]{6}"))) {
            throw new AssertionError("拾色时缺少可复制的 HEX 色号");
        }
        onUi(ui.pickupButton::performClick);
        if (!onUi(() -> !ui.pickReadout.isShown() && !ui.pickReadout.isEnabled() && !ui.light.loupe.isShown() && field(activity, "pickup") == null))
            throw new AssertionError("收起色扇后取样点仍在");
        onUi(ui.filterButton::performClick);
        await("同一画面的三档影调", () -> onUi(() -> ui.filterBar.getChildCount() == 3
                && field(ui, "toneSamples") != null && hasText("光线太硬") && hasText("日常记录")
                && hasText("画面偏灰")), ui);
        screenshot(getTargetContext(), "tone-open");
        for (PhotoFilter style : new PhotoFilter[]{PhotoFilter.SOFT, PhotoFilter.ORIGINAL,
                PhotoFilter.CONTRAST, PhotoFilter.ORIGINAL}) {
            onUi(() -> ui.filterBar.getChildAt(style.ordinal()).performClick());
            waitForIdleSync();
            if (!onUi(() -> ui.filterButton.isSelected() && style.label.contentEquals(ui.filterButton.getText())
                    && ui.filterButton.isActivated() == (style != PhotoFilter.ORIGINAL))) {
                throw new AssertionError("顶栏影调名称或选中状态没有跟随小样 " + style);
            }
            if (!onUi(() -> style == field(activity, "filter") && bounds.equals(finderBounds(ui))
                    && session.equals(field(activity, "run")) && selected.equals(field(activity, "selectedLens"))
                    && zoom.equals(field(activity, "currentZoomFactor"))
                    && digital.equals(field(activity, "currentDigitalZoom"))
                    && raw.equals(field(activity, "keepDng"))
                    && ui.rawPreview.getVisibility() != View.VISIBLE)) {
                throw new AssertionError("切换风格改变了构图、镜头或底片状态 " + style);
            }
        }
        onUi(ui.filterButton::performClick);
        waitForIdleSync();
        if (!onUi(() -> !ui.filterButton.isSelected() && bounds.equals(finderBounds(ui)) && field(ui, "toneSamples") == null))
            throw new AssertionError("收起面板后影调按钮、构图或缩略图未恢复");
        int lensCount = onUi(() -> ui.lensBar.getChildCount());
        if (lensCount < 2) return;
        // From the default middle lens, exercise every directed transition
        // between the three sensors, including two switches back to main.
        int[] path = lensCount == 3 ? new int[]{0, 2, 1, 2, 0, 1} : new int[]{0, lensCount - 1};
        for (int i : path) {
            Object from = onUi(() -> field(activity, "selectedLens"));
            Object to = onUi(() -> ui.lensBar.getChildAt(i).getTag());
            if (to.equals(from)) continue;
            Object oldRun = onUi(() -> field(field(activity, "camera"), "current"));
            Object oldDevice = onUi(() -> field(oldRun, "device"));
            long start = SystemClock.elapsedRealtime();
            onUi(() -> ui.lensBar.getChildAt(i).performClick());
            await("新镜头首帧", () -> onUi(() -> ui.shutter.isEnabled()
                    && to.equals(field(activity, "selectedLens"))), ui);
            if (!onUi(() -> {
                Object active = field(field(activity, "camera"), "current");
                Object device = field(active, "device");
                return oldDevice != null && device != null && oldDevice != device
                        && field(oldRun, "device") == null && field(oldRun, "session") == null;
            })) throw new AssertionError("切镜未释放旧设备或复用了相机连接 " + from + " → " + to);
            if (!onUi(() -> renderer == field(activity, "renderer") && surface == field(activity, "surface")
                    && Float.valueOf(0.7f).equals(field(activity, "userEvBias"))
                    && raw.equals(field(activity, "keepDng")))) throw new AssertionError("切镜重建取景器或重置设置");
            sendLine("切镜 " + from + " → " + to + " 至首帧（含轮询等待） "
                    + (SystemClock.elapsedRealtime() - start) + " ms");
        }
        onUi(() -> {
            ui.lensBar.getChildAt(0).performClick();
            ui.lensBar.getChildAt(ui.lensBar.getChildCount() - 1).performClick();
            ui.lensBar.getChildAt(0).performClick();
            return null;
        });
        await("快速连点以最后一次为准", () -> onUi(() -> ui.shutter.isEnabled()
                && ui.lensBar.getChildAt(0).getTag().equals(field(activity, "selectedLens"))), ui);
    }

    private void verifyReleaseRegressions(MainActivity activity, CameraScreen ui) throws Exception {
        ContentResolver resolver = activity.getContentResolver();
        List<Uri> fixtures = new ArrayList<>();
        Bitmap tile = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888);
        PhotoViewer viewer = null;
        try {
            long date = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
            for (int i = 0; i < 205; i++) {
                // Keep identical timestamps across page boundaries to exercise the MediaStore ID tie-breaker.
                fixtures.add(insertFixture(resolver, tile, "DCIM/TrueHue/", "TH_test_" + date + "_" + i + ".jpg", date));
            }
            Uri oldest = fixtures.get(0);
            String dngName = "TH_test_" + date + "_0.dng";
            Uri negative = insertFixture(resolver, null, "DCIM/TrueHue/", dngName, date);
            fixtures.add(negative);
            Uri backup = insertFixture(resolver, null, "DCIM/TrueHue/Archive/", dngName, date);
            fixtures.add(backup);
            if (!PhotoStore.hasPublishedDng(resolver, oldest)
                    || PhotoStore.hasPublishedDng(resolver, fixtures.get(1))) {
                throw new AssertionError("相册没有按同目录同名底片识别 RAW");
            }
            sendLine("分页与相册操作");
            Uri first = PhotoStore.listPhotos(activity, 1).get(0).uri;
            viewer = onUi(() -> PhotoViewer.open(activity, ui, first, true, new PhotoViewer.Host() {
                @Override public void onShootColor(int color) { throw new AssertionError("意外进入同色连拍"); }
                @Override public void onShare(Uri uri) { throw new AssertionError("加载期间触发了分享"); }
                @Override public void onOpenInGallery(Uri uri) { throw new AssertionError("加载期间打开了系统相册"); }
                @Override public void onLibraryChanged(Uri uri, long takenAt) {}
                @Override public void onPhotoDeleted(Uri uri) {}
                @Override public void onDismiss() {}
            }));
            PhotoViewer album = viewer;
            await("显影时载入相册目录", () -> onUi(() -> albumSize(album) >= 60), ui);
            if (!onUi(() -> field(album, "displayedUri") == null
                    && !((TextView) field(album, "shareButton")).isEnabled()
                    && !((TextView) field(album, "deleteButton")).isEnabled())) {
                throw new AssertionError("显影期间可误操作上一张照片");
            }
            runOnMainSync(() -> album.onPhotoSaved(first, date, false));
            await("首屏照片", () -> onUi(() -> first.equals(field(album, "displayedUri")) && albumSize(album) >= 60), ui);
            onUi(() -> ((View) field(album, "deleteButton")).performClick());
            await("删除前二次确认", () -> onUi(() -> hasText("删除这张照片？")), ui);
            clickDialogText("取消");
            await("取消删除", () -> onUi(() -> !hasText("删除这张照片？")
                    && first.equals(field(album, "displayedUri"))), ui);
            onUi(() -> {
                invoke(album, "showIndex", new Class<?>[]{int.class, int.class}, 5, 0);
                if (field(album, "displayedUri") != null
                        || ((TextView) field(album, "shareButton")).isEnabled()
                        || ((TextView) field(album, "deleteButton")).isEnabled()) {
                    throw new AssertionError("切图加载中仍可操作照片");
                }
                invoke(album, "setGridVisible", new Class<?>[]{boolean.class}, true);
                return null;
            });
            await("长按灯箱照片", () -> onUi(() -> {
                GridView grid = (GridView) field(album, "gridView");
                return grid.getChildCount() > 0 && grid.getOnItemLongClickListener().onItemLongClick(
                        grid, grid.getChildAt(0), grid.getFirstVisiblePosition(), 0);
            }), ui);
            await("照片操作菜单图标", () -> onUi(() -> {
                for (String label : new String[]{"查看大图", "分享", "查看色卡", "在相册中打开", "删除"}) {
                    TextView item = dialogText(label);
                    if (item == null || item.getCompoundDrawablesRelative()[0] == null
                            || item.getHeight() < ui.dp(48)) return false;
                }
                return true;
            }), ui);
            clickDialogText("取消");
            for (int i = 0; i < 5 && !onUi(() -> albumContains(album, oldest)); i++) {
                int count = onUi(() -> {
                    int size = albumSize(album);
                    ((GridView) field(album, "gridView")).setSelection(size - 1);
                    return size;
                });
                await("继续加载相册照片", () -> onUi(() -> albumSize(album) > count || albumContains(album, oldest)), ui);
            }
            if (!onUi(() -> albumSize(album) > 200 && albumContains(album, oldest))) {
                throw new AssertionError("相册无法浏览第 200 张之后的照片");
            }
            PhotoStore.rememberPick(activity, oldest, new ScenePalette.Point(.25f, .75f), 0xff000000);
            PhotoStore.rememberReference(activity, oldest, 0xff21708e);
            if (PhotoStore.pickedPreview(activity, oldest) != 0xff000000
                    || PhotoStore.reference(activity, oldest) != 0xff21708e
                    || PhotoStore.pickedPoint(activity, oldest) == null
                    || PhotoStore.pickedPreview(activity, first) != 0) {
                throw new AssertionError("拾色记录没有与照片对应");
            }
            if (PhotoStore.deletePhoto(activity, oldest) != PhotoStore.DeleteResult.DELETED
                    || PhotoStore.reference(activity, oldest) != 0
                    || PhotoStore.pickedPreview(activity, oldest) != 0 || PhotoStore.pickedPoint(activity, oldest) != null
                    || mediaExists(resolver, oldest) || mediaExists(resolver, negative) || !mediaExists(resolver, backup)) {
                throw new AssertionError("删除操作未正确处理同名底片");
            }
            fixtures.remove(oldest);
            fixtures.remove(negative);
            onUi(() -> { album.dismiss(); return null; });

            sendLine("快门状态和后台取消");
            await("快门就绪", () -> onUi(ui.shutter::isEnabled), ui);
            Object firstCapture = onUi(() -> {
                setField(activity, "proofInFlight", true);
                ui.shutter.performClick();
                Object capture = field(activity, "activeCapture");
                invoke(activity, "handOffCapture", new Class<?>[]{capture.getClass(), String.class}, capture, null);
                ui.shutter.performClick();
                invoke(activity, "photoSaved", new Class<?>[]{Uri.class, String.class, capture.getClass()},
                        first, "测试保存完成", capture);
                return capture;
            });
            onUi(() -> {
                invoke(activity, "actionFailed", new Class<?>[]{firstCapture.getClass(), String.class},
                        firstCapture, "重复回调");
                if (ui.shutter.isEnabled() || !Integer.valueOf(1).equals(field(activity, "pendingSaves"))) {
                    throw new AssertionError("上一张照片的回调改变了当前快门状态");
                }
                invoke(activity, "stopPreview", new Class<?>[0]);
                if (!Integer.valueOf(0).equals(field(activity, "pendingSaves"))
                        || !Long.valueOf(0).equals(field(activity, "pendingRawBytes"))) {
                    throw new AssertionError("等待原彩预览时取消拍摄留下了保存任务");
                }
                invoke(activity, "begin", new Class<?>[0]);
                return null;
            });
            await("恢复取景", () -> onUi(ui.shutter::isEnabled), ui);
            onUi(() -> {
                setField(activity, "sameFrame", true);
                ui.shutter.performClick();
                invoke(activity, "stopPreview", new Class<?>[0]);
                setField(activity, "sameFrame", false);
                if (!Integer.valueOf(0).equals(field(activity, "pendingSaves"))) {
                    throw new AssertionError("取景器关闭时快拍留下了保存任务");
                }
                invoke(activity, "begin", new Class<?>[0]);
                return null;
            });

            sendLine("单帧 RAW 显影失败恢复 DNG");
            await("RAW 就绪", () -> onUi(() -> ui.shutter.isEnabled()
                    && Integer.valueOf(ImageFormat.RAW_SENSOR).equals(field(activity, "stillFormat"))), ui);
            long stamp = onUi(() -> {
                Object originalFilter = field(activity, "filter");
                setField(activity, "filter", null); // Force the developer to fail after RAW extraction.
                ui.shutter.performClick();
                setField(activity, "filter", originalFilter);
                return (long) field(field(activity, "lastCapture"), "stamp");
            });
            await("DNG 恢复", () -> onUi(() -> ui.status.getText().toString().contains("已保存原始底片")), ui);
            Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            String dngFile = new SimpleDateFormat("'TH_'yyyyMMdd_HHmmss_SSS'.dng'", Locale.ROOT)
                    .format(new Date(stamp));
            try (Cursor cursor = resolver.query(collection, new String[]{"_id"},
                    "relative_path = ? AND _display_name = ?",
                    new String[]{"DCIM/TrueHue/", dngFile}, null)) {
                if (cursor == null || !cursor.moveToFirst()) throw new AssertionError("缺少恢复底片");
                Uri recovered = ContentUris.withAppendedId(collection, cursor.getLong(0));
                fixtures.add(recovered);
                try (DataInputStream in = new DataInputStream(resolver.openInputStream(recovered))) {
                    verifyRawDirectory(in);
                }
            }
        } finally {
            PhotoViewer album = viewer;
            if (album != null) onUi(() -> { album.dismiss(); return null; });
            tile.recycle();
            for (Uri uri : fixtures) {
                if (mediaExists(resolver, uri)) resolver.delete(uri, null, null);
            }
        }
    }

    private static Uri insertFixture(ContentResolver resolver, Bitmap jpeg, String path, String name, long date)
            throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.RELATIVE_PATH, path);
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, jpeg == null ? "image/x-adobe-dng" : "image/jpeg");
        values.put(MediaStore.Images.Media.DATE_TAKEN, date);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        try {
            try (OutputStream stream = resolver.openOutputStream(uri)) {
                if (jpeg == null) stream.write(0);
                else if (!jpeg.compress(Bitmap.CompressFormat.JPEG, 85, stream)) throw new AssertionError("测试图写入失败");
            }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) != 1) throw new AssertionError("测试图发布失败");
            return uri;
        } catch (Exception | AssertionError ex) {
            resolver.delete(uri, null, null);
            throw ex;
        }
    }

    private static boolean mediaExists(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{"_id"}, null, null, null)) {
            return cursor != null && cursor.moveToFirst();
        }
    }

    private static int albumSize(PhotoViewer album) {
        return ((List<?>) field(album, "photos")).size();
    }

    private static boolean albumContains(PhotoViewer album, Uri uri) {
        return (int) invoke(album, "indexOfUri", new Class<?>[]{Uri.class}, uri) >= 0;
    }

    private static Object field(Object target, String name) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void setField(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... arguments) {
        try {
            var method = target.getClass().getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method.invoke(target, arguments);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private void verifyFilters(Context context, SharedPreferences prefs, CameraScreen ui) throws Exception {
        await("影调入口", () -> onUi(ui.filterButton::isEnabled), ui);
        screenshot(context, "finder");
        onUi(() -> { ui.filterButton.performClick(); return null; });
        clickDialogText("柔光");
        await("选中柔光", () -> PhotoFilter.SOFT.id.equals(prefs.getString("photoFilter", "")), ui);
        if (!onUi(() -> ui.shutter.isEnabled() && hasText("画面偏灰")))
            throw new AssertionError("影调选项挡住了快门");
        screenshot(context, "filters");
        verifyFilteredPhoto(context, prefs, ui, PhotoFilter.SOFT, "TrueHue RAW");
        if (!getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)) {
            throw new AssertionError("系统返回操作不可用");
        }
        await("返回焦距选择", () -> onUi(() -> !hasText("画面偏灰") && ui.lensBar.isShown()), ui);

        onUi(() -> { ui.mode.performClick(); return null; });
        clickDialogText("极速快拍");
        clickDialogText("完成");
        await("同取景就绪", () -> prefs.getBoolean("sameFrame", false), ui);
        onUi(() -> { ui.filterButton.performClick(); return null; });
        clickDialogText("光影");
        verifyFilteredPhoto(context, prefs, ui, PhotoFilter.CONTRAST, "TrueHue Preview");
    }

    private void verifyFilteredPhoto(Context context, SharedPreferences prefs, CameraScreen ui,
                                     PhotoFilter filter, String software) throws Exception {
        String old = prefs.getString("last", "");
        long start = SystemClock.elapsedRealtime();
        onUi(() -> { ui.shutter.performClick(); return null; });
        await("影调成片落盘", () -> !old.equals(prefs.getString("last", "")), ui);
        Uri uri = Uri.parse(prefs.getString("last", ""));
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            ExifInterface exif = new ExifInterface(in);
            if (!filter.exif.equals(exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
                    || !software.equals(exif.getAttribute(ExifInterface.TAG_SOFTWARE))) {
                throw new AssertionError("照片未记录当前影调和拍摄来源");
            }
        }
        sendLine(software + " | " + filter.id + " | " + (SystemClock.elapsedRealtime() - start) + " ms | " + uri);
    }

    private void verifyPanels(Context context, SharedPreferences prefs, CameraScreen ui, boolean dng, boolean firstLaunch) throws Exception {
        await("原彩拍摄设置", () -> onUi(() -> ui.shutter.isEnabled() && ui.mode.isEnabled()), ui);
        onUi(() -> {
            verifyHeaderTargets(ui);
            Configuration config = new Configuration(ui.getResources().getConfiguration());
            config.fontScale = 2f;
            CameraScreen compact = new CameraScreen(ui.getContext().createConfigurationContext(config));
            compact.measure(View.MeasureSpec.makeMeasureSpec(compact.dp(320), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(compact.dp(600), View.MeasureSpec.EXACTLY));
            compact.layout(0, 0, compact.getMeasuredWidth(), compact.getMeasuredHeight());
            verifyHeaderTargets(compact);
            return null;
        });
        if (firstLaunch && onUi(() -> hasText("新手指南") || hasText("返回设置"))) {
            throw new AssertionError("首次取景不应被指南遮挡");
        }
        if (firstLaunch) {
            if (!prefs.getBoolean("guideOffered", false)) throw new AssertionError("未提供首次取景提示");
            if (prefs.getBoolean("guideShown", false)) throw new AssertionError("未拾色就将引导记为已读");
            onUi(ui.pickupButton::performClick);
            await("首次拾色引导", () -> prefs.getBoolean("guideShown", false)
                    && onUi(() -> ui.pickReadout.isShown() && ui.shootColor.isShown()
                    && hasText("色卡会标出这一点")), ui);
            onUi(ui.pickupButton::performClick);
            if (onUi(() -> ui.shootColor.isShown() || ui.endSeries.isShown()))
                throw new AssertionError("未启用同色连拍时首页出现了额外按钮");
        }
        boolean proInfo = prefs.getBoolean("showProInfo", false);
        boolean histogram = prefs.getBoolean("showHistogram", false);
        onUi(() -> { ui.mode.performClick(); return null; });
        clickDialogText("新手指南");
        await("新手指南", () -> onUi(() -> hasText("返回设置")), ui);
        verifyFixedFooter("返回设置");
        screenshot(context, "guide");
        clickDialogText("返回设置");
        await("从指南返回设置", () -> onUi(() -> !hasText("返回设置") && hasText("完成")), ui);
        String version = "版本 " + context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        await("设置显示安装版本", () -> onUi(() -> {
            TextView label = dialogText(version);
            return label != null && !label.isClickable();
        }), ui);
        verifyFixedFooter("完成");
        verifyDngOption(ui, true, dng);
        screenshot(context, "settings");
        clickDialogText(DNG_OPTION);
        clickDialogText("专业拍摄参数");
        clickDialogText("直方图");
        clickDialogText("取消");
        await("取消保留底片与拍照辅助偏好", () -> onUi(() -> !hasText("完成"))
                && prefs.getBoolean("keepDng", !dng) == dng
                && prefs.getBoolean("showProInfo", false) == proInfo
                && prefs.getBoolean("showHistogram", false) == histogram, ui);
        onUi(() -> { ui.mode.performClick(); return null; });
        clickDialogText("专业拍摄参数");
        clickDialogText("直方图");
        clickDialogText("完成");
        await("完成保存拍照辅助偏好", () -> onUi(() -> !hasText("完成"))
                && prefs.getBoolean("showProInfo", false) != proInfo
                && prefs.getBoolean("showHistogram", false) != histogram, ui);
        toggleDng(prefs, ui);
        verifyModePreferences(prefs, ui);
        if (prefs.getString("last", "").isEmpty()) return;
        await("缩略图就绪", () -> onUi(ui.gallery::isEnabled), ui);
        onUi(() -> { ui.gallery.performClick(); return null; });
        await("照片回看", () -> onUi(() -> findContentDesc("在相册中打开") != null
                && dialogText("色卡") != null && dialogText("色卡").isEnabled()
                && dialogText("色卡").getWidth() > 0), ui);
        if (!onUi(() -> {
            ViewGroup row = (ViewGroup) dialogText("色卡").getParent();
            String[] labels = {"分享", "色卡", "相册", "删除"};
            if (row.getChildCount() != labels.length) return false;
            for (int i = 0; i < labels.length; i++) {
                if (!(row.getChildAt(i) instanceof android.widget.Button b)
                        || !labels[i].contentEquals(b.getText()) || b.getCompoundDrawables()[1] == null
                        || b.getWidth() < ui.dp(48) || b.getHeight() < ui.dp(48) || !b.isEnabled()
                        || !b.isClickable() || b.getContentDescription() == null || b.getLineCount() != 1)
                    return false;
            }
            return true;
        })) throw new AssertionError("回看操作栏图标、触控范围或无障碍标签异常");
        if (Boolean.parseBoolean(args.getString("toolbar", "false"))) {
            saveToolbar(context, ui, false);
            saveToolbar(context, ui, true);
        }
        screenshot(context, "review");
        if (Boolean.parseBoolean(args.getString("screenshots", "false"))) {
            onUi(() -> clickContentDesc("全部照片"));
            await("暗房灯箱", () -> onUi(() -> hasText("暗房灯箱")), ui);
            screenshot(context, "lighttable");
            onUi(() -> clickContentDesc("返回单张查看"));
            await("返回单张", () -> onUi(() -> hasText("色卡")), ui);
            clickDialogText("色卡");
            await("色卡就绪", () -> onUi(() -> ((hasText("复制全部") && hasText("点色票复制 HEX")) || (hasText("复制五色") && hasText("成片五色")))), ui);
            screenshot(context, "printlight");
            clickDialogText("暗房炭黑");
            screenshot(context, "printdark");
            getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
            await("关闭色卡", () -> onUi(() -> !hasText("暗房炭黑") && findContentDesc("在相册中打开") != null), ui);
        }
        boolean returned = onUi(() -> clickContentDesc("回到取景"));
        if (!returned || !waitFor(4000, () -> onUi(() -> findContentDesc("在相册中打开") == null)))
            throw new AssertionError("未返回取景");
    }

    private boolean clickContentDesc(String desc) {
        View target = findContentDesc(desc);
        return target != null && target.performClick();
    }

    private View findContentDesc(String desc) {
        java.util.ArrayList<View> matches = new java.util.ArrayList<>();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            root.findViewsWithText(matches, desc, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        }
        return matches.stream().filter(View::isShown).findFirst().orElse(null);
    }

    private void verifyHeaderTargets(CameraScreen ui) {
        TextView tone = ui.filterButton;
        var icons = tone.getCompoundDrawablesRelative();
        int available = tone.getWidth() - tone.getCompoundPaddingLeft() - tone.getCompoundPaddingRight();
        if (icons[0] == null || icons[2] == null || tone.getPaint().measureText(tone.getText().toString()) > available + 1) {
            throw new AssertionError("影调按钮图标缺失或文字显示不全");
        }
        for (View button : new View[]{ui.filterButton, ui.hdrToggle, ui.gridButton, ui.mode}) {
            if (button == ui.hdrToggle && android.os.Build.VERSION.SDK_INT < 34) continue;
            Rect bounds = new Rect(0, 0, button.getWidth(), button.getHeight());
            ui.offsetDescendantRectToMyCoords(button, bounds);
            if (bounds.width() < ui.dp(48) || bounds.height() < ui.dp(48)
                    || bounds.left < 0 || bounds.right > ui.getWidth()) {
                throw new AssertionError("顶部按钮点击区不足 48 dp 或超出屏幕：" + button.getContentDescription());
            }
        }
    }

    private void verifyFixedFooter(String text) {
        if (!waitFor(4000, () -> onUi(() -> {
            TextView action = dialogText(text);
            Rect visible = new Rect();
            return action != null && action.getHeight() > 0 && action.getGlobalVisibleRect(visible)
                    && visible.height() == action.getHeight();
        }))) throw new AssertionError("底部按钮未完全显示：" + text);

        onUi(() -> {
            TextView action = dialogText(text);
            ViewGroup sheet = (ViewGroup) action.getParent();
            if (!(sheet.getChildAt(0) instanceof ScrollView)) sheet = (ViewGroup) sheet.getParent();
            ScrollView body = (ScrollView) sheet.getChildAt(0);
            Rect beforeScroll = new Rect();
            action.getGlobalVisibleRect(beforeScroll);
            int before = body.getScrollY();
            body.scrollTo(0, body.getChildAt(0).getHeight());
            if (body.getChildAt(0).getHeight() > body.getHeight() && body.getScrollY() == before) {
                throw new AssertionError("面板正文无法滚动");
            }
            Rect afterScroll = new Rect();
            if (!action.getGlobalVisibleRect(afterScroll) || !beforeScroll.equals(afterScroll)) {
                throw new AssertionError("底部按钮随正文滚动");
            }
            body.scrollTo(0, 0);
            return null;
        });
    }

    private void verifyDngOption(CameraScreen ui, boolean enabled, boolean checked) {
        await("底片保存选项状态", () -> onUi(() -> dialogText(DNG_OPTION) instanceof CheckBox box
                && box.isEnabled() == enabled && box.isChecked() == checked), ui);
    }

    private void verifyModePreferences(SharedPreferences prefs, CameraScreen ui) {
        boolean dng = prefs.getBoolean("keepDng", false);
        boolean hdr = prefs.getBoolean("ultraHdr", false);
        onUi(() -> { ui.mode.performClick(); return null; });
        verifyDngOption(ui, true, dng);
        clickDialogText("极速快拍");
        verifyDngOption(ui, false, dng);
        clickDialogText("完成");
        await("快拍暂停亮彩", () -> onUi(() -> prefs.getBoolean("sameFrame", false) && !hasText("完成")
                && !ui.hdrToggle.isEnabled() && !ui.hdrToggle.isSelected()), ui);
        onUi(() -> {
            ui.hdrToggle.performClick();
            ui.mode.performClick();
            return null;
        });
        verifyDngOption(ui, false, dng);
        if (prefs.getBoolean("keepDng", !dng) != dng || prefs.getBoolean("ultraHdr", !hdr) != hdr)
            throw new AssertionError("快拍模式修改了原彩开关偏好");
        clickDialogText("原彩直出");
        verifyDngOption(ui, true, dng);
        clickDialogText("完成");
        await("恢复原彩直出的底片和亮彩偏好", () -> onUi(() -> !prefs.getBoolean("sameFrame", true) && !hasText("完成")
                && prefs.getBoolean("keepDng", !dng) == dng
                && (android.os.Build.VERSION.SDK_INT < 34 || ui.hdrToggle.isEnabled()
                && ui.hdrToggle.isSelected() == hdr)), ui);
    }

    private boolean hasText(String text) {
        java.util.ArrayList<View> matches = new java.util.ArrayList<>();
        for (View root : WindowInspector.getGlobalWindowViews()) {
            root.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT);
        }
        return matches.stream().anyMatch(View::isShown);
    }

    // Render only the controls. Keep the photographer's image and filmstrip out of test artifacts.
    private void saveToolbar(Context context, CameraScreen ui, boolean compact) throws Exception {
        Bitmap image = onUi(() -> {
            ViewGroup row = (ViewGroup) dialogText("色卡").getParent();
            // Measure the real controls offscreen, restoring their bounds before the next draw.
            int width = row.getWidth(), height = row.getHeight();
            int left = row.getLeft(), top = row.getTop();
            int px = android.util.TypedValue.COMPLEX_UNIT_PX;
            float regular = ((TextView) row.getChildAt(0)).getTextSize();
            try {
                if (compact) {
                    for (int i = 0; i < row.getChildCount(); i++)
                        ((TextView) row.getChildAt(i)).setTextSize(px, ui.dp(24));
                    row.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(320), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());
                }
                for (int i = 0; i < row.getChildCount(); i++) {
                    TextView b = (TextView) row.getChildAt(i);
                    if (b.getWidth() < ui.dp(48) || b.getHeight() < ui.dp(48) || b.getLineCount() != 1
                            || b.getLayout().getEllipsisCount(0) > 0) return null;
                }
                Bitmap copy = Bitmap.createBitmap(row.getWidth(), row.getHeight(), Bitmap.Config.ARGB_8888);
                copy.eraseColor(CameraScreen.PANEL);
                row.draw(new android.graphics.Canvas(copy));
                return copy;
            } finally {
                if (compact) {
                    for (int i = 0; i < row.getChildCount(); i++)
                        ((TextView) row.getChildAt(i)).setTextSize(px, regular);
                    row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    row.layout(left, top, left + width, top + height);
                    row.requestLayout();
                }
            }
        });
        if (image == null) throw new AssertionError("暗房底栏按钮挤压或文字截断");
        String state = compact ? "actions-320" : "actions";
        try (FileOutputStream out = new FileOutputStream(new File(context.getCacheDir(), "ui-" + state + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }

    private void screenshot(Context context, String state) throws Exception {
        if (!Boolean.parseBoolean(args.getString("screenshots", "false"))) return;
        SystemClock.sleep(400);
        Bitmap image = getUiAutomation().takeScreenshot();
        if (image == null) throw new AssertionError("截图不可用");
        try (FileOutputStream out = new FileOutputStream(new File(context.getCacheDir(), "ui-" + state + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }

    // Isolate the hardware half of the loop from the room's current lighting.
    // The sampler and its hysteresis are exercised separately by RawDevelopmentCheck.
    private void verifyExposureControl(MainActivity activity, CameraScreen ui) throws Exception {
        java.lang.reflect.Field rendererField = MainActivity.class.getDeclaredField("renderer");
        java.lang.reflect.Field cameraField = MainActivity.class.getDeclaredField("camera");
        rendererField.setAccessible(true);
        cameraField.setAccessible(true);
        FrameRenderer renderer = (FrameRenderer) rendererField.get(activity);
        CameraInput camera = (CameraInput) cameraField.get(activity);
        renderer.setMetering(false, false);
        for (boolean guard : new boolean[]{true, false}) {
            float actual = Float.NaN;
            for (int attempt = 0; attempt < 5; attempt++) {
                camera.protectHighlights(guard);
                SystemClock.sleep(400);
                actual = captureBias(camera, false);
                if (guard ? (actual < -.2f && actual >= -1f) : actual == 0f) break;
            }
            if (!(guard ? (actual < -.2f && actual >= -1f) : actual == 0f))
                throw new AssertionError("镜头测光补偿与请求不符 " + actual);
            sendLine("物理主摄 RAW 测光补偿 " + actual + " EV");
        }

        var setEv = MainActivity.class.getDeclaredMethod("applyUserEv", float.class);
        setEv.setAccessible(true);
        onUi(() -> {
            try {
                setEv.invoke(activity, 1f);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            return null;
        });
        SystemClock.sleep(600);
        camera.focusAndMeter(.5f, .5f, true);
        SystemClock.sleep(600);
        if (captureBias(camera, true) != 1f) throw new AssertionError("锁定曝光后未保留 +1 EV");
        runOnMainSync(() -> { callActivityOnPause(activity); callActivityOnResume(activity); });
        await("恢复相机会话", () -> onUi(ui.shutter::isEnabled), ui);
        SystemClock.sleep(600);
        float restored = captureBias((CameraInput) cameraField.get(activity), false);
        if (restored != 1f) throw new AssertionError("恢复会话后 +1 EV 变为 " + restored);
        sendLine("单帧曝光锁生效，恢复会话前后实拍均为 +1 EV");
    }

    private float captureBias(CameraInput camera, boolean expectLock) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Float> bias = new AtomicReference<>(Float.NaN);
        AtomicReference<Boolean> locked = new AtomicReference<>();
        camera.capture(0, new CameraInput.PhotoCallback() {
            @Override public void onImage(Image image, CameraCharacteristics info, TotalCaptureResult shot, int angle) {
                bias.set(RawRenderer.meteredBias(info, shot));
                locked.set(shot.get(CaptureResult.CONTROL_AE_LOCK));
                done.countDown();
            }
            @Override public void onFailure(String message) { done.countDown(); }
        });
        if (!done.await(4, TimeUnit.SECONDS)) throw new AssertionError("测光曝光回调超时");
        if (expectLock && !Boolean.TRUE.equals(locked.get())) throw new AssertionError("单帧快门丢失测光锁");
        return bias.get();
    }

    private void toggleDng(SharedPreferences prefs, CameraScreen ui) {
        boolean before = prefs.getBoolean("keepDng", false);
        await("拍摄设置入口", () -> onUi(ui.mode::isEnabled), ui);
        onUi(ui.mode::performClick);
        verifyDngOption(ui, true, before);
        clickDialogText(DNG_OPTION);
        verifyDngOption(ui, true, !before);
        clickDialogText("完成");
        await("保存底片偏好", () -> !prefs.getBoolean("sameFrame", true)
                && prefs.getBoolean("keepDng", before) != before && onUi(() -> !hasText("完成")
                && ui.mode.getContentDescription().toString().contains("原彩直出")), ui);
    }

    private void clickDialogText(String text) {
        boolean found = waitFor(4000, () -> onUi(() -> {
            TextView view = dialogText(text);
            if (view == null || !view.isEnabled() || !view.isClickable()) return false;
            view.performClick();
            return true;
        }));
        if (!found) throw new AssertionError("未找到设置控件 " + text);
    }

    private TextView dialogText(String text) {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            TextView found = findText(root, text);
            if (found != null) return found;
        }
        return null;
    }

    private TextView findText(View root, String text) {
        if (root instanceof TextView && root.isShown()) {
            String label = ((TextView) root).getText().toString();
            if (label.equals(text) || label.startsWith(text + "\n")) {
                return (TextView) root;
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup children = (ViewGroup) root;
            for (int i = 0; i < children.getChildCount(); i++) {
                TextView found = findText(children.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void selectLens(CameraScreen ui, String name) {
        await("镜头列表 " + name, () -> onUi(() -> ui.shutter.isEnabled() && lens(ui, name) != null), ui);
        onUi(() -> { View choice = lens(ui, name); if (!choice.isSelected()) choice.performClick(); return null; });
        await("RAW 镜头就绪 " + name, () -> onUi(() -> ui.shutter.isEnabled() && lens(ui, name) != null && lens(ui, name).isSelected()
                && ui.mode.getContentDescription().toString().contains("原彩直出")), ui);
    }

    private void checkLens(Context context, SharedPreferences prefs, CameraScreen ui,
                           String name, boolean checkDng, boolean paired) throws Exception {
        selectLens(ui, name);
        boolean proof = waitFor(7500, () -> onUi(() -> ui.rawPreview.getVisibility() == View.VISIBLE));
        String old = prefs.getString("last", "");
        long start = SystemClock.elapsedRealtime();
        onUi(() -> { ui.shutter.performClick(); return null; });
        await("JPEG 落盘 " + name, () -> !old.equals(prefs.getString("last", "")), ui);
        Uri uri = Uri.parse(prefs.getString("last", ""));
        ContentResolver resolver = context.getContentResolver();
        verifyOutput(resolver, uri, name, checkDng, paired, start);
        if (!proof) throw new AssertionError(name + " RAW 预览未出现");
    }

    private void verifyOutput(ContentResolver resolver, Uri uri, String name, boolean checkDng,
                              boolean paired, long start) throws Exception {
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) { BitmapFactory.decodeStream(in, null, size); }
        if ((long) size.outWidth * size.outHeight != 4096L * 3072L) {
            throw new AssertionError("意外的成片尺寸 " + size.outWidth + "×" + size.outHeight);
        }
        try (InputStream in = resolver.openInputStream(uri)) {
            ExifInterface exif = new ExifInterface(in);
            int colorSpaceTag = exif.getAttributeInt(ExifInterface.TAG_COLOR_SPACE, 0);
            if (!"TrueHue RAW".equals(exif.getAttribute(ExifInterface.TAG_SOFTWARE))
                    || !PhotoFilter.ORIGINAL.exif.equals(exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
                    || colorSpaceTag != 65535) {
                throw new AssertionError("未找到 RAW 显影 / Display P3 标记: " + colorSpaceTag);
            }
            double focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0);
            double expected = name.equals("超广角") ? 2.57 : name.equals("长焦") ? 9.00 : 6.62;
            if (Math.abs(focal - expected) > 0.08) {
                throw new AssertionError(name + " 实际焦距 " + focal + " mm，应接近 " + expected);
            }
            if (paired) verifyBaseline(resolver, uri, exif);
            sendLine(name + " JPEG " + size.outWidth + "x" + size.outHeight + " | " +
                    focal + " mm focal | " +
                    "ISO " + exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS) +
                    (start < 0 ? "" : " | " + (SystemClock.elapsedRealtime() - start) + " ms (含校验)"));
        }
        try (InputStream in = resolver.openInputStream(uri)) {
            ByteArrayOutputStream headBytes = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while (headBytes.size() < 65536 && (r = in.read(buf)) > 0) {
                headBytes.write(buf, 0, r);
            }
            String headAscii = new String(headBytes.toByteArray(), StandardCharsets.ISO_8859_1);
            if (!headAscii.contains("ICC_PROFILE")) {
                throw new AssertionError("JPEG 缺少 Display P3 ICC_PROFILE");
            }
        }
        BitmapFactory.Options hdrOptions = new BitmapFactory.Options();
        hdrOptions.inSampleSize = 4;
        try (InputStream in = resolver.openInputStream(uri)) {
            Bitmap decoded = BitmapFactory.decodeStream(in, null, hdrOptions);
            if (decoded == null) throw new AssertionError("无法解码 RAW JPEG");
            try {
                if (!ColorSpace.get(ColorSpace.Named.DISPLAY_P3).equals(decoded.getColorSpace())) {
                    throw new AssertionError("成片色彩空间不是 Display P3: " + decoded.getColorSpace());
                }
                if (android.os.Build.VERSION.SDK_INT >= 34 && !decoded.hasGainmap()) {
                    throw new AssertionError("未找到 HDR 增益图");
                }
            } finally {
                decoded.recycle();
            }
        }
        if (checkDng != PhotoStore.hasPublishedDng(resolver, uri)) {
            throw new AssertionError("底片开关与实际 RAW 文件不一致 " + name);
        }
        if (checkDng) verifyDng(resolver, uri);
    }

    private void verifyBaseline(ContentResolver resolver, Uri jpeg, ExifInterface natural) throws Exception {
        String column = MediaStore.Images.Media.DISPLAY_NAME;
        String filename;
        try (Cursor c = resolver.query(jpeg, new String[]{column}, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new AssertionError("找不到自然光影成片");
            filename = c.getString(0).replace(".jpg", "_051.jpg");
        }
        Uri images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        try (Cursor c = resolver.query(images, new String[]{"_id"}, column + "=? AND relative_path=?",
                new String[]{filename, "DCIM/TrueHue/"}, null)) {
            if (c == null || !c.moveToFirst()) throw new AssertionError("找不到同底片基线");
            try (InputStream in = resolver.openInputStream(ContentUris.withAppendedId(images, c.getLong(0)))) {
                ExifInterface old = new ExifInterface(in);
                if (!"Baseline 0.5.1".equals(old.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION)))
                    throw new AssertionError("基线标记错误");
                for (String tag : new String[]{ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_FOCAL_LENGTH,
                        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_ISO_SPEED_RATINGS}) {
                    String value = natural.getAttribute(tag);
                    if (value == null || !value.equals(old.getAttribute(tag))) throw new AssertionError("曝光参数不一致 " + tag);
                }
            }
        }
    }

    private void verifyDng(ContentResolver resolver, Uri jpeg) throws Exception {
        String name;
        String displayName = MediaStore.Images.Media.DISPLAY_NAME;
        try (Cursor c = resolver.query(jpeg, new String[]{displayName}, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new AssertionError("JPEG 未发布");
            name = c.getString(0).replace(".jpg", ".dng");
        }
        Uri images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        try (Cursor c = resolver.query(images, new String[]{"_id", "_size"}, displayName + "=? AND relative_path=?",
                new String[]{name, "DCIM/TrueHue/"}, null)) {
            if (c == null || !c.moveToFirst() || c.getLong(1) <= 0)
                throw new AssertionError("DNG 原始底片不存在或过小");
            Uri dng = ContentUris.withAppendedId(images, c.getLong(0));
            try (InputStream in = resolver.openInputStream(dng)) {
                verifyRawDirectory(new DataInputStream(in));
            }
            sendLine("RAW DNG 4096x3072, " + c.getLong(1) + " bytes");
        }
    }

    // Read the RAW image directory. Android's ExifInterface may return a preview IFD or omit
    // raw-image tags on compressed DNG files. File length varies with the recorded scene.
    private void verifyRawDirectory(DataInputStream stream) throws Exception {
        byte[] header = new byte[8];
        stream.readFully(header);
        if (header[0] != header[1] || (header[0] != 'I' && header[0] != 'M')) throw new AssertionError("TIFF 字节序错误");
        ByteOrder order = header[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        ByteBuffer prefix = ByteBuffer.wrap(header).order(order);
        int offset = prefix.getInt(4);
        if (prefix.getShort(2) != 42 || offset < 8 || offset > 65536) throw new AssertionError("DNG/TIFF 文件头错误");
        stream.readFully(new byte[offset - 8]);
        byte[] count = new byte[2];
        stream.readFully(count);
        int entries = Short.toUnsignedInt(ByteBuffer.wrap(count).order(order).getShort());
        byte[] entry = new byte[12];
        int width = 0, height = 0, photometric = 0, version = 0;
        for (int i = 0; i < entries; i++) {
            stream.readFully(entry);
            ByteBuffer tag = ByteBuffer.wrap(entry).order(order);
            int id = Short.toUnsignedInt(tag.getShort(0));
            int value = tag.getShort(2) == 3 ? Short.toUnsignedInt(tag.getShort(8)) : tag.getInt(8);
            if (id == 256) width = value;
            if (id == 257) height = value;
            if (id == 262) photometric = value;
            if (id == 50706 && tag.getInt(4) == 4) version = entry[8];
        }
        if (width != 4096 || height != 3072 || photometric != 32803 || version != 1)
            throw new AssertionError("DNG RAW 目录缺少 Bayer 标记、版本或正确尺寸");
    }

    private View lens(CameraScreen ui, String name) {
        for (int i = 0; i < ui.lensBar.getChildCount(); i++) {
            TextView v = (TextView) ui.lensBar.getChildAt(i);
            if (v.getContentDescription().toString().startsWith(name + " ")) return v;
        }
        return null;
    }

    private void sendLine(String text) {
        Bundle status = new Bundle();
        status.putString("detail", text);
        sendStatus(0, status);
    }

    private <T> T onUi(Supplier<T> read) {
        AtomicReference<T> output = new AtomicReference<>();
        runOnMainSync(() -> output.set(read.get()));
        return output.get();
    }

    private boolean waitFor(long duration, Supplier<Boolean> check) {
        long end = SystemClock.elapsedRealtime() + duration;
        while (SystemClock.elapsedRealtime() < end) {
            if (samplingSeries) {
                Runtime vm = Runtime.getRuntime();
                peakJavaBytes = Math.max(peakJavaBytes, vm.totalMemory() - vm.freeMemory());
                peakNativeBytes = Math.max(peakNativeBytes, android.os.Debug.getNativeHeapAllocatedSize());
            }
            if (check.get()) return true;
            SystemClock.sleep(80);
        }
        return false;
    }

    private void await(String label, Supplier<Boolean> check, CameraScreen ui) {
        if (!waitFor(18000, check)) throw new AssertionError(label + " 超时，界面显示 " +
                onUi(() -> ui.status.getText() + " " + ui.prompt.getText() + " " + ui.mode.getContentDescription()));
    }
}
