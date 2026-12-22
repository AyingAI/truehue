package com.truehue.camera;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLSurfaceView;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

import static android.opengl.GLES20.*;

/** Renders a latched Camera2 preview buffer with live optical looks, WB preview, and histogram metering. */
public final class FrameRenderer implements GLSurfaceView.Renderer {
    public interface Listener {
        void onInputReady(SurfaceTexture input);
        void onFrameReady();
        void onHighlightMeter(boolean protect);
        default void onHistogram(float[] bins, float clipFraction) {}
        default void onSceneLight(int[] swatches, int reference, int match) {}
        default void onSceneMotion() {}
        default void onLoupe(ScenePalette.Point at, int[] patch) {}
        default void onPickupUnavailable() {}
        void onRenderError(String message);
    }

    private static final String VERTEX = """
            attribute vec2 position;
            void main() { gl_Position = vec4(position, 0.0, 1.0); }
            """;

    private static final String FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform mat4 cameraTransform;
            uniform vec2 turn;
            uniform float flipY;
            uniform float previewZoom;
            // Offset in full-image pixels, then reciprocal image dimensions.
            uniform vec4 region;
            uniform samplerExternalOES cameraImage;
            uniform vec2 grade; // (shadows, highlights)
            // wbShift: (warmth, tint)
            uniform vec2 wbShift;
            uniform float splitPos;
            void main() {
              // Identical pixel centres for both passes. A negative viewport or
              // interpolating UVs across two differently sized quads can drift.
              vec2 screen = (gl_FragCoord.xy + region.xy) * region.zw;
              float screenX = screen.x;
              vec2 p = (2.0 * screen - 1.0) * vec2(1.0, flipY) / max(previewZoom, 1.0);
              p = mat2(turn.x, turn.y, -turn.y, turn.x) * p;
              vec2 uv = (cameraTransform * vec4(0.5 + 0.5 * p, 0.0, 1.0)).xy;
              vec3 c = texture2D(cameraImage, uv).rgb;
              bool splitActive = splitPos > 0.001 && splitPos < 0.999;
              bool applyGrade = !(splitActive && screenX < splitPos);
              bool applyTone = applyGrade && any(notEqual(grade, vec2(0.0)));
              bool adjustWhite = any(notEqual(wbShift, vec2(0.0)));
              if (applyTone || adjustWhite) {
                vec3 rgb = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
                if (adjustWhite) {
                  rgb *= vec3(1.0 + wbShift.x, 1.0 - wbShift.y * 0.14, 1.0 - wbShift.x * 0.90);
                  rgb /= max(1.0, max(rgb.r, max(rgb.g, rgb.b)));
                }
                // Keep in sync with PhotoFilter.encode for JPEG and RAW.
                if (applyTone) {
                  float y = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                  float low = smoothstep(0.001, 0.025, y) * (1.0 - smoothstep(0.035, 0.22, y));
                  float high = smoothstep(0.22, 0.55, y);
                  float peak = max(rgb.r, max(rgb.g, rgb.b));
                  rgb *= 1.0 + (grade.x * low + grade.y * high) * (1.0 - smoothstep(0.46, 1.0, peak));
                }
                c = mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0/2.4)) - 0.055, step(0.0031308, rgb));
              }
              if (splitActive && abs(screenX - splitPos) < 0.0028) {
                c = mix(c, vec3(0.910, 0.608, 0.235), 0.88);
              }
              gl_FragColor = vec4(c, 1.0);
            }
            """;

    private final GLSurfaceView view;
    private volatile Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger generation = new AtomicInteger();
    private final AtomicBoolean pendingFrame = new AtomicBoolean();
    private final FloatBuffer quad = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] transform = new float[16];
    private PhotoFilter filter = PhotoFilter.ORIGINAL;
    private float wbWarmth, wbTint, previewZoom = 1f, splitPos = 0f;
    private final HighlightMeter meter = new HighlightMeter();
    private boolean metering, histogramEnabled = true, meterFailed;
    private long lastMeterFrame;
    private final LivePicker picker = new LivePicker();
    private boolean useWindowForPicker;
    private volatile boolean reviewing;
    private static final int METER_WIDTH = 32, METER_HEIGHT = 24;
    private final PreviewMotion motion = new PreviewMotion(METER_WIDTH, METER_HEIGHT);
    private boolean trackMotion;
    private volatile boolean watchProof;
    private long lastMotionFrame;
    private static final Executor PALETTES = Executors.newSingleThreadExecutor(r -> {
        Thread worker = new Thread(r, "TrueHue-Palette");
        worker.setDaemon(true);
        return worker;
    });
    private final AtomicBoolean palettePending = new AtomicBoolean();
    private static final PhotoFilter[] TONES = PhotoFilter.values();
    private static final int SAMPLE_W = 96, SAMPLE_H = 42;
    private final AtomicBoolean samplesPending = new AtomicBoolean();
    private volatile Consumer<Bitmap> sampleSink;
    private ByteBuffer sampleBuffer;
    private long sampleTime;
    private boolean samplesFailed;
    private final int[] scene = new int[METER_WIDTH * METER_HEIGHT];
    private volatile int colorReference;

    // All camera texture and OpenGL state below belongs to the GLSurfaceView render thread.
    private SurfaceTexture input;
    private boolean hasFrame;
    private boolean failed;
    private int contextGeneration;
    private int program, externalTexture, analysisFbo, analysisTex;
    private ByteBuffer meterBuf;
    private int position, region, cameraTransform, turn, flipY, previewZoomLoc, grade, wbShift, splitPosLoc, cameraImage;
    private int viewWidth, viewHeight, imageWidth, imageHeight;

    public FrameRenderer(GLSurfaceView view, Listener listener) {
        this.view = view;
        this.listener = listener;
        quad.put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f}).position(0);
    }

    void setToneSamples(Consumer<Bitmap> sink) {
        sampleSink = sink;
        if (sink != null) view.queueEvent(() -> {
            sampleTime = 0;
            view.requestRender();
        });
    }

    void setColorReference(int color) {
        colorReference = color;
    }

    void setFilter(PhotoFilter selected) {
        view.queueEvent(() -> {
            filter = selected;
            splitPos = 0f;
            if (hasFrame) view.requestRender();
        });
    }

    void setWhiteBalancePreview(float manualKelvin, float manualTint, float sceneKelvin) {
        float warmth = SensorColorMatrix.previewWarmth(manualKelvin, sceneKelvin);
        float tint = manualKelvin >= 2000f ? Math.max(-1f, Math.min(1f, manualTint)) : 0f;
        view.queueEvent(() -> {
            if (warmth == wbWarmth && tint == wbTint) return;
            wbWarmth = warmth;
            wbTint = tint;
            if (hasFrame) view.requestRender();
        });
    }

    void setPreviewZoom(float zoom) {
        float clamped = Math.max(1f, zoom);
        view.queueEvent(() -> {
            if (Math.abs(clamped - previewZoom) >= 0.002f) {
                previewZoom = clamped;
                if (hasFrame) view.requestRender();
            }
        });
    }

    void setFilterSplit(float pos) {
        float clamped = Math.max(0f, Math.min(1f, pos));
        view.queueEvent(() -> {
            if (Math.abs(clamped - splitPos) >= 0.002f) {
                splitPos = clamped;
                view.requestRender();
            }
        });
    }

    void setMetering(boolean highlights, boolean rawPreview) {
        view.queueEvent(() -> {
            metering = highlights;
            trackMotion = highlights && rawPreview;
            motion.reset();
            meterFailed = false;
            lastMeterFrame = 0;
            meter.reset();
        });
    }

    void watchRawPreview(boolean enabled) {
        watchProof = enabled;
    }

    public void setHistogramEnabled(boolean enabled) {
        view.queueEvent(() -> {
            histogramEnabled = enabled;
            if (!enabled) meter.reset();
        });
    }

    /** Camera2 includes the sensor's orientation in the SurfaceTexture sampling matrix. */
    public void setGeometry(int width, int height, int clockwiseDegrees) {
        boolean swap = Math.floorMod(clockwiseDegrees, 180) == 90;
        view.queueEvent(() -> {
            imageWidth = swap ? height : width;
            imageHeight = swap ? width : height;
            hasFrame = false;
            if (pendingFrame.get()) view.requestRender();
        });
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        int epoch = generation.incrementAndGet();
        contextGeneration = epoch;
        releaseInput();
        hasFrame = false;
        failed = false;
        externalTexture = 0;
        analysisFbo = 0;
        analysisTex = 0;
        meterBuf = null;
        useWindowForPicker = false;
        meterFailed = false;
        program = 0;
        try {
            program = makeProgram();
            position = glGetAttribLocation(program, "position");
            region = glGetUniformLocation(program, "region");
            cameraTransform = glGetUniformLocation(program, "cameraTransform");
            turn = glGetUniformLocation(program, "turn");
            flipY = glGetUniformLocation(program, "flipY");
            previewZoomLoc = glGetUniformLocation(program, "previewZoom");
            grade = glGetUniformLocation(program, "grade");
            wbShift = glGetUniformLocation(program, "wbShift");
            splitPosLoc = glGetUniformLocation(program, "splitPos");
            cameraImage = glGetUniformLocation(program, "cameraImage");
            glDisable(GL_DITHER);
            createInput(epoch);
        } catch (RuntimeException e) {
            failed = true;
            report(epoch, "无法初始化相机预览", e);
        }
    }

    // Keep the GL context, shaders, view and metering buffers. A fresh texture queue
    // prevents the outgoing lens's last buffer from unlocking the new shutter.
    void replaceInput(Listener next) {
        int epoch = generation.incrementAndGet();
        listener = next;
        view.queueEvent(() -> {
            if (generation.get() != epoch) return;
            contextGeneration = epoch;
            releaseInput();
            if (externalTexture != 0) glDeleteTextures(1, new int[]{externalTexture}, 0);
            try {
                createInput(epoch);
            } catch (RuntimeException e) {
                report(epoch, "无法切换取景画面", e);
            }
        });
    }

    private void createInput(int epoch) {
        hasFrame = false;
        imageWidth = imageHeight = 0;
        splitPos = 0f;
        previewZoom = 1f;
        lastMeterFrame = 0L;
        lastMotionFrame = 0L;
        motion.reset();
        sampleTime = 0L;
        samplesFailed = false;
        int[] texture = new int[1];
        glGenTextures(1, texture, 0);
        externalTexture = texture[0];
        configureTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture);
        checkGl();
        input = new SurfaceTexture(externalTexture);
        SurfaceTexture created = input;
        input.setOnFrameAvailableListener(ignored -> {
            if (generation.get() == epoch && !pendingFrame.getAndSet(true)) {
                view.requestRender();
            }
        }, main);
        notifyCurrent(epoch, () -> listener.onInputReady(created));
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewWidth = width;
        viewHeight = height;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        if (failed || input == null || viewWidth == 0 || viewHeight == 0 ||
                imageWidth <= 0 || imageHeight <= 0) return;

        int epoch = contextGeneration;
        if (generation.get() != epoch) return;
        try {
            boolean firstFrame = !hasFrame;
            boolean newFrame = pendingFrame.getAndSet(false);
            if (newFrame) {
                input.updateTexImage();
                input.getTransformMatrix(transform);
                hasFrame = true;
            }
            if (!hasFrame) return;

            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glClearColor(0f, 0f, 0f, 1f);
            glClear(GL_COLOR_BUFFER_BIT);
            float scale = Math.min((float) viewWidth / imageWidth, (float) viewHeight / imageHeight);
            int width = Math.max(1, Math.round(imageWidth * scale));
            int height = Math.max(1, Math.round(imageHeight * scale));
            // Finish tiny analysis passes before submitting the expensive display
            // pass. Reading from the window can stall a tile-based GPU until it has
            // resolved the entire viewfinder, even for a single pixel.
            LivePicker.Tile tile = picker.begin(width, height, System.nanoTime(), newFrame);
            if (tile != null && !useWindowForPicker) {
                try {
                    bindAnalysisBuffer();
                    glViewport(0, 0, tile.width, tile.height);
                    draw(filter, wbWarmth, wbTint, 0, false, splitPos,
                            tile.left, tile.bottom, width, height);
                    readLoupe(epoch, tile, 0, 0);
                    tile = null;
                } catch (RuntimeException e) {
                    useWindowForPicker = true;
                    Log.w("TrueHue", "Using window for colour sampling", e);
                } finally {
                    glBindFramebuffer(GL_FRAMEBUFFER, 0);
                }
            }
            // Present the incoming lens before asking the GPU for any readback.
            if (!reviewing && !firstFrame) {
                if (newFrame) updateMeter(epoch);
                if (sampleSink != null) updateToneSamples(epoch);
            }
            int left = (viewWidth - width) / 2, bottom = (viewHeight - height) / 2;
            glViewport(left, bottom, width, height);
            draw(filter, wbWarmth, wbTint, 0, false, splitPos, -left, -bottom, width, height);
            if (firstFrame) {
                checkGl();
                notifyCurrent(epoch, listener::onFrameReady);
            }
            if (tile != null) {
                try {
                    readLoupe(epoch, tile, left + tile.left, bottom + tile.bottom);
                } catch (RuntimeException unavailable) {
                    // A driver readback error must never take down the camera.
                    Log.w("TrueHue", "Picker readback unavailable", unavailable);
                    LivePicker.Tile missed = tile;
                    main.post(() -> {
                        boolean current = picker.reject(missed);
                        if (current && generation.get() == epoch) listener.onPickupUnavailable();
                        else if (picker.needsRead()) view.requestRender();
                    });
                }
            }
        } catch (RuntimeException e) {
            failed = true;
            report(epoch, "相机预览中断", e);
        }
    }

    // Render the same centre crop for each choice into one small atlas. The
    // existing analysis FBO is reused and there is only one readback per strip.
    private void updateToneSamples(int epoch) {
        Consumer<Bitmap> sink = sampleSink;
        long now = System.nanoTime();
        if (sink == null || samplesFailed || (sampleTime != 0 && now - sampleTime < 330_000_000L)
                || !samplesPending.compareAndSet(false, true)) return;
        sampleTime = now;
        try {
            int rows = TONES.length * SAMPLE_H;
            if (sampleBuffer == null) {
                sampleBuffer = ByteBuffer.allocateDirect(SAMPLE_W * rows * 4).order(ByteOrder.nativeOrder());
            }
            bindAnalysisBuffer();
            int fullH = Math.max(SAMPLE_H, Math.round(SAMPLE_W * (float) imageHeight / imageWidth));
            for (int i = 0; i < TONES.length; i++) {
                int bottom = i * SAMPLE_H;
                glViewport(0, bottom, SAMPLE_W, SAMPLE_H);
                draw(TONES[i], wbWarmth, wbTint, 0, true, 0f, 0,
                        (fullH - SAMPLE_H) / 2 - bottom, SAMPLE_W, fullH);
            }
            sampleBuffer.clear();
            glReadPixels(0, 0, SAMPLE_W, rows, GL_RGBA, GL_UNSIGNED_BYTE, sampleBuffer);
            checkGl();
            sampleBuffer.rewind();
            Bitmap strip = Bitmap.createBitmap(SAMPLE_W, rows, Bitmap.Config.ARGB_8888);
            strip.copyPixelsFromBuffer(sampleBuffer);
            main.post(() -> {
                samplesPending.set(false);
                if (epoch == generation.get() && sink == sampleSink && !reviewing) sink.accept(strip);
                else strip.recycle();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            samplesPending.set(false);
            samplesFailed = true;
            Log.w("TrueHue", "Tone thumbnails unavailable", unavailable);
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    private void updateMeter(int epoch) {
        boolean picking = picker.active();
        boolean needHistogram = histogramEnabled && !picking;
        boolean needPalette = !picking && !palettePending.get();
        long frame = input.getTimestamp();
        boolean regular = lastMeterFrame == 0 || frame - lastMeterFrame >= 340_000_000L;
        // Reuse the ungraded sample. Only poll faster while a RAW proof might
        // obscure live motion, without speeding up palette or histogram work.
        boolean track = trackMotion && !picking && sampleSink == null;
        boolean probe = track && watchProof && frame - lastMotionFrame >= 85_000_000L;
        if (!meterFailed && (probe || (regular && (needPalette || metering || needHistogram)))) {
            if (regular) lastMeterFrame = frame;
            try {
                boolean needMeter = metering || needHistogram;
                ByteBuffer sample = readMeterPixels(!needMeter);
                if (track) {
                    lastMotionFrame = frame;
                    if (motion.changed(sample)) notifyCurrent(epoch, listener::onSceneMotion);
                }
                if (!regular) return;
                if (needMeter) {
                    boolean protect = meter.update(sample.duplicate());
                    if (metering) {
                        notifyCurrent(epoch, () -> listener.onHighlightMeter(protect));
                    }
                    if (needHistogram) {
                        float[] bins = meter.histogramCopy();
                        float clip = meter.clipFraction();
                        notifyCurrent(epoch, () -> listener.onHistogram(bins, clip));
                    }
                }
                if (needPalette) {
                    if (needMeter && (filter != PhotoFilter.ORIGINAL || wbWarmth != 0 || wbTint != 0)) {
                        sample = readMeterPixels(true);
                    }
                    for (int i = 0; i < scene.length; i++) scene[i] = ScenePalette.argb(sample, i * 4);
                    int reference = colorReference;
                    palettePending.set(true);
                    PALETTES.execute(() -> {
                        try {
                            int[] palette = ScenePalette.extract(scene);
                            int match = ScenePalette.match(scene, reference, 3);
                            notifyCurrent(epoch, () -> {
                                if (!reviewing) listener.onSceneLight(palette, reference, match);
                            });
                        } finally {
                            palettePending.set(false);
                        }
                    });
                }
            } catch (RuntimeException e) {
                meterFailed = true;
                notifyCurrent(epoch, () -> listener.onHighlightMeter(false));
                Log.w("TrueHue", "Highlight metering unavailable", e);
            }
        }
    }

    void setReviewing(boolean open) {
        reviewing = open;
    }

    /** Captures a small instant latent preview from the latched viewfinder frame for darkroom developing UI. */
    public void captureLatentPreview(int extraClockwiseDegrees, PhotoFilter selected, Consumer<Bitmap> onPreview) {
        int epoch = generation.get();
        view.queueEvent(() -> {
            if (generation.get() != epoch || !hasFrame || failed || imageWidth <= 0 || imageHeight <= 0) {
                main.post(() -> onPreview.accept(null));
                return;
            }
            try {
                boolean swap = Math.floorMod(extraClockwiseDegrees, 180) == 90;
                int srcW = swap ? imageHeight : imageWidth;
                int srcH = swap ? imageWidth : imageHeight;
                int targetLong = 180;
                int tw = srcW >= srcH ? targetLong : Math.max(24, Math.round(targetLong * (float) srcW / srcH));
                int th = srcH > srcW ? targetLong : Math.max(24, Math.round(targetLong * (float) srcH / srcW));
                ByteBuffer pixels = readPixels(tw, th, selected, true, extraClockwiseDegrees);
                Bitmap bitmap = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
                bitmap.copyPixelsFromBuffer(pixels);
                main.post(() -> {
                    if (generation.get() == epoch) onPreview.accept(bitmap);
                    else {
                        bitmap.recycle();
                        onPreview.accept(null);
                    }
                });
            } catch (RuntimeException | OutOfMemoryError e) {
                main.post(() -> onPreview.accept(null));
            }
        });
    }

    // UI thread. Most fine adjustments need no GL round trip. Only a miss
    // schedules a draw, and a move during a transfer replaces the destination.
    boolean setPickup(ScenePalette.Point point) {
        if (picker.move(point, System.nanoTime())) {
            listener.onLoupe(point, picker.patch);
            return true;
        }
        if (picker.needsRead()) view.requestRender();
        return false;
    }

    private void readLoupe(int epoch, LivePicker.Tile tile, int left, int bottom) {
        tile.bytes.clear();
        glReadPixels(left, bottom, tile.width, tile.height, GL_RGBA, GL_UNSIGNED_BYTE, tile.bytes);
        checkGl();
        tile.readPixels();
        main.post(() -> {
            ScenePalette.Point point = picker.finish(tile, generation.get() == epoch);
            if (point != null) listener.onLoupe(point, picker.patch);
            if (picker.needsRead()) view.requestRender();
        });
    }

    /** Queued before latching any subsequent camera buffer, preserving the last rendered frame. */
    public void shoot(int extraClockwiseDegrees, PhotoFilter selected, Consumer<Bitmap> onPhoto) {
        int epoch = generation.get();
        view.queueEvent(() -> {
            if (generation.get() != epoch) return;
            if (!hasFrame || failed) {
                notifyCurrent(epoch, () -> listener.onRenderError("等待相机画面后再试"));
                return;
            }
            try {
                boolean swap = Math.floorMod(extraClockwiseDegrees, 180) == 90;
                int width = swap ? imageHeight : imageWidth;
                int height = swap ? imageWidth : imageHeight;
                ByteBuffer pixels = readPixels(width, height, selected, true, extraClockwiseDegrees);
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                bitmap.copyPixelsFromBuffer(pixels);
                main.post(() -> {
                    if (generation.get() == epoch) onPhoto.accept(bitmap);
                    else bitmap.recycle();
                });
            } catch (RuntimeException | OutOfMemoryError e) {
                report(epoch, "读取照片失败", e);
            }
        });
    }

    private void bindAnalysisBuffer() {
        if (analysisFbo == 0) {
            int[] fbo = new int[1];
            int[] tex = new int[1];
            glGenFramebuffers(1, fbo, 0);
            glGenTextures(1, tex, 0);
            configureTexture(GL_TEXTURE_2D, tex[0]);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, LivePicker.SIDE, LivePicker.SIDE,
                    0, GL_RGBA, GL_UNSIGNED_BYTE, null);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[0], 0);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                glDeleteFramebuffers(1, fbo, 0);
                glDeleteTextures(1, tex, 0);
                throw new IllegalStateException("Incomplete analysis framebuffer");
            }
            analysisFbo = fbo[0];
            analysisTex = tex[0];
            meterBuf = ByteBuffer.allocateDirect(METER_WIDTH * METER_HEIGHT * 4).order(ByteOrder.nativeOrder());
        }
        glBindFramebuffer(GL_FRAMEBUFFER, analysisFbo);
    }

    private ByteBuffer readMeterPixels(boolean graded) {
        try {
            bindAnalysisBuffer();
            glViewport(0, 0, METER_WIDTH, METER_HEIGHT);
            draw(graded ? filter : PhotoFilter.ORIGINAL, graded ? wbWarmth : 0f, graded ? wbTint : 0f,
                    0, true, 0f, 0, 0, METER_WIDTH, METER_HEIGHT);
            meterBuf.clear();
            glReadPixels(0, 0, METER_WIDTH, METER_HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, meterBuf);
            meterBuf.rewind();
            return meterBuf;
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    private ByteBuffer readPixels(int width, int height, PhotoFilter selected, boolean applyWb, int rotation) {
        int[] framebuffer = new int[1];
        int[] texture = new int[1];
        try {
            glGenFramebuffers(1, framebuffer, 0);
            glGenTextures(1, texture, 0);
            configureTexture(GL_TEXTURE_2D, texture[0]);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, null);
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture[0], 0);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Incomplete framebuffer " + width + "x" + height);
            }
            glViewport(0, 0, width, height);
            draw(selected, applyWb ? wbWarmth : 0f, applyWb ? wbTint : 0f,
                    rotation, true, 0f, 0, 0, width, height);
            ByteBuffer bytes = ByteBuffer.allocateDirect(Math.multiplyExact(4, Math.multiplyExact(width, height)))
                    .order(ByteOrder.nativeOrder());
            glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, bytes);
            checkGl();
            bytes.rewind();
            return bytes;
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(1, framebuffer, 0);
            glDeleteTextures(1, texture, 0);
        }
    }

    private void draw(PhotoFilter selected, float warmth, float tint, int clockwise,
                      boolean inverted, float split, int offsetX, int offsetY, int width, int height) {
        glUseProgram(program);
        glUniform4f(region, offsetX, offsetY, 1f / width, 1f / height);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture);
        glUniform1i(cameraImage, 0);
        glUniformMatrix4fv(cameraTransform, 1, false, transform, 0);
        double rad = Math.toRadians(clockwise);
        glUniform2f(turn, (float) Math.cos(rad), (float) Math.sin(rad));
        glUniform1f(flipY, inverted ? -1f : 1f);
        glUniform1f(previewZoomLoc, Math.max(1f, previewZoom));
        glUniform2f(grade, selected.shadows, selected.highlights);
        glUniform2f(wbShift, warmth, tint);
        glUniform1f(splitPosLoc, split);
        glEnableVertexAttribArray(position);
        glVertexAttribPointer(position, 2, GL_FLOAT, false, 0, quad);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glDisableVertexAttribArray(position);
    }

    private static void configureTexture(int target, int name) {
        glBindTexture(target, name);
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    }

    private static int makeProgram() {
        int vertex = compile(GL_VERTEX_SHADER, VERTEX);
        int fragment = compile(GL_FRAGMENT_SHADER, FRAGMENT);
        int id = glCreateProgram();
        glAttachShader(id, vertex);
        glAttachShader(id, fragment);
        glLinkProgram(id);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        int[] success = new int[1];
        glGetProgramiv(id, GL_LINK_STATUS, success, 0);
        if (success[0] != GL_TRUE) throw new IllegalStateException(glGetProgramInfoLog(id));
        return id;
    }

    private static int compile(int type, String source) {
        int id = glCreateShader(type);
        glShaderSource(id, source);
        glCompileShader(id);
        int[] success = new int[1];
        glGetShaderiv(id, GL_COMPILE_STATUS, success, 0);
        if (success[0] != GL_TRUE) throw new IllegalStateException(glGetShaderInfoLog(id));
        return id;
    }

    private static void checkGl() {
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error));
    }

    private void report(int epoch, String message, Throwable cause) {
        Log.e("TrueHue", message, cause);
        notifyCurrent(epoch, () -> listener.onRenderError(message));
    }

    private void notifyCurrent(int epoch, Runnable action) {
        main.post(() -> {
            if (generation.get() == epoch) action.run();
        });
    }

    private void releaseInput() {
        if (input != null) {
            input.setOnFrameAvailableListener(null);
            input.release();
            input = null;
        }
        pendingFrame.set(false);
    }

    public void release() {
        int epoch = generation.incrementAndGet();
        view.queueEvent(() -> {
            if (generation.get() != epoch) return;
            releaseInput();
            hasFrame = false;
            if (externalTexture != 0) glDeleteTextures(1, new int[]{externalTexture}, 0);
            if (analysisTex != 0) glDeleteTextures(1, new int[]{analysisTex}, 0);
            if (analysisFbo != 0) glDeleteFramebuffers(1, new int[]{analysisFbo}, 0);
            if (program != 0) glDeleteProgram(program);
            externalTexture = 0;
            analysisTex = 0;
            analysisFbo = 0;
            meterBuf = null;
            program = 0;
        });
    }
}
