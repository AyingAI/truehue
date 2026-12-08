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
        default void onSceneLight(int ambientColor, int[] swatches) {}
        void onRenderError(String message);
    }

    private static final String VERTEX =
            "attribute vec2 position;\n" +
            "uniform mat4 cameraTransform;\n" +
            "uniform vec2 turn;\n" +
            "uniform float flipY;\n" +
            "uniform float previewZoom;\n" +
            "varying vec2 uv;\n" +
            "varying float screenX;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(position, 0.0, 1.0);\n" +
            "  screenX = 0.5 + 0.5 * position.x;\n" +
            "  vec2 p = vec2(position.x, position.y * flipY) / max(previewZoom, 1.0);\n" +
            "  p = mat2(turn.x, turn.y, -turn.y, turn.x) * p;\n" +
            "  uv = (cameraTransform * vec4(0.5 + 0.5 * p, 0.0, 1.0)).xy;\n" +
            "}\n";

    private static final String FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 uv;
            varying float screenX;
            uniform samplerExternalOES cameraImage;
            // grade: (highlights, shadows, desaturation)
            uniform vec3 grade;
            // look: (vibrance, monochrome, masterLook)
            uniform vec3 look;
            // wbShift: (warmth, tint)
            uniform vec2 wbShift;
            uniform float splitPos;
            void main() {
              vec3 c = texture2D(cameraImage, uv).rgb;
              bool splitActive = splitPos > 0.001 && splitPos < 0.999;
              bool applyGrade = !(splitActive && screenX < splitPos);
              bool hasLook = (applyGrade && (any(notEqual(grade, vec3(0.0))) || any(notEqual(look, vec3(0.0)))))
                      || any(notEqual(wbShift, vec2(0.0)));
              if (hasLook) {
                vec3 rgb = mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c));
                if (any(notEqual(wbShift, vec2(0.0)))) {
                  rgb *= vec3(1.0 + wbShift.x, 1.0 - wbShift.y * 0.14, 1.0 - wbShift.x * 0.90);
                  rgb = clamp(rgb, 0.0, 1.0);
                }
                if (applyGrade && (any(notEqual(grade, vec3(0.0))) || any(notEqual(look, vec3(0.0))))) {
                  if (look.y > 0.5) {
                    float m = clamp(dot(rgb, vec3(0.26, 0.64, 0.10)), 0.0, 1.0);
                    float light = smoothstep(0.25, 0.82, m);
                    float shade = smoothstep(0.025, 0.10, m) * (1.0 - smoothstep(0.10, 0.40, m));
                    float fade = 1.0 - smoothstep(0.86, 1.0, m);
                    float gain = 1.0 + grade.x * light * fade + grade.y * shade;
                    if (gain > 1.0 && m > 0.0) gain = min(gain, 1.0 / m);
                    rgb = vec3(clamp(m * gain, 0.0, 1.0));
                  } else {
                    float y = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                    bool isMaster = look.z > 0.5;
                    float peak0 = max(rgb.r, max(rgb.g, rgb.b));
                    float light = isMaster ? smoothstep(0.20, 0.76, y) : smoothstep(0.25, 0.82, y);
                    float shade = isMaster
                        ? smoothstep(0.015, 0.055, y) * (1.0 - smoothstep(0.075, 0.22, y))
                        : smoothstep(0.025, 0.10, y) * (1.0 - smoothstep(0.10, 0.40, y));
                    float fade = isMaster
                        ? 1.0 - smoothstep(0.68, 0.90, max(y, peak0))
                        : 1.0 - smoothstep(0.86, 1.0, y);
                    if (grade.z > 0.0) {
                      rgb = mix(rgb, vec3(y), grade.z * light * fade);
                    }
                    float lumBias = 0.0;
                    float blueDepth = 0.0;
                    if (isMaster && y > 0.02 && y < 0.92) {
                      float pk = max(rgb.r, max(rgb.g, rgb.b));
                      float mn = min(rgb.r, min(rgb.g, rgb.b));
                      float chroma = pk > 0.0001 ? (pk - mn) / pk : 0.0;
                      float cMask = smoothstep(0.06, 0.24, chroma) * smoothstep(0.02, 0.10, y) * (1.0 - smoothstep(0.65, 0.92, y));
                      if (cMask > 0.0) {
                        vec3 opp = rgb - vec3(y);
                        vec3 n = opp / (length(opp) + 0.00001);
                        float blueW = smoothstep(0.35, 0.80, n.b);
                        float warmW = smoothstep(0.35, 0.80, n.r) * smoothstep(0.15, 0.60, -n.b);
                        float yGreenW = smoothstep(0.25, 0.70, n.g) * smoothstep(-0.10, 0.35, n.r);
                        lumBias = (-0.040 * blueW + 0.025 * warmW * (1.0 - smoothstep(0.25, 0.55, y))) * cMask;
                        blueDepth = 0.08 * blueW * cMask;
                        if (yGreenW > 0.0) {
                          float shift = 0.045 * yGreenW * cMask;
                          rgb.r = max(0.0, rgb.r - shift * max(0.0, rgb.r - rgb.b) * 0.45);
                          rgb.b = min(1.0, rgb.b + shift * max(0.0, rgb.g - rgb.b) * 0.18);
                        }
                      }
                    }
                    if ((look.x > 0.0 || blueDepth > 0.0) && y > 0.02 && (isMaster || y < 0.78)) {
                      float pk = max(rgb.r, max(rgb.g, rgb.b));
                      float mn = min(rgb.r, min(rgb.g, rgb.b));
                      float chroma = pk > 0.0001 ? (pk - mn) / pk : 0.0;
                      float yGate = isMaster ? max(y, pk) : y;
                      float boost = look.x * smoothstep(0.05, 0.25, chroma) * (1.0 - smoothstep(0.55, 0.88, chroma))
                          * smoothstep(0.02, 0.12, y) * (1.0 - smoothstep(isMaster ? 0.50 : 0.48, isMaster ? 0.82 : 0.78, yGate))
                          + blueDepth;
                      rgb = clamp(vec3(y) + (rgb - vec3(y)) * (1.0 + boost), 0.0, 1.0);
                    }
                    float peak = max(rgb.r, max(rgb.g, rgb.b));
                    float gain = 1.0 + grade.x * light * fade + grade.y * shade + lumBias;
                    if (gain > 1.0 && peak > 0.0) gain = min(gain, 1.0 / peak);
                    rgb = clamp(rgb * gain, 0.0, 1.0);
                  }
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
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicInteger generation = new AtomicInteger();
    private final AtomicBoolean pendingFrame = new AtomicBoolean();
    private final FloatBuffer quad = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] transform = new float[16];
    private PhotoFilter filter = PhotoFilter.ORIGINAL;
    private float wbWarmth, wbTint, previewZoom = 1f, splitPos = 0f;
    private final HighlightMeter meter = new HighlightMeter();
    private boolean metering, histogramEnabled = true, ambientEnabled = true, meterFailed;
    private long lastMeterFrame;
    private int meterPassCount, lastAmbientSent;

    // All camera texture and OpenGL state below belongs to the GLSurfaceView render thread.
    private SurfaceTexture input;
    private boolean hasFrame;
    private boolean failed;
    private int contextGeneration;
    private int program, externalTexture, meterFbo, meterTex;
    private ByteBuffer meterBuf;
    private int position, cameraTransform, turn, flipY, previewZoomLoc, grade, look, wbShift, splitPosLoc, cameraImage;
    private int viewWidth, viewHeight, imageWidth, imageHeight;

    public FrameRenderer(GLSurfaceView view, Listener listener) {
        this.view = view;
        this.listener = listener;
        quad.put(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f}).position(0);
    }

    void setFilter(PhotoFilter selected) {
        view.queueEvent(() -> {
            filter = selected;
            view.requestRender();
        });
    }

    void setWhiteBalancePreview(float manualKelvin, float manualTint) {
        float warmth = SensorColorMatrix.previewWarmth(manualKelvin);
        float tint = manualKelvin >= 2000f ? Math.max(-1f, Math.min(1f, manualTint)) : 0f;
        view.queueEvent(() -> {
            wbWarmth = warmth;
            wbTint = tint;
            view.requestRender();
        });
    }

    void setPreviewZoom(float zoom) {
        float clamped = Math.max(1f, zoom);
        view.queueEvent(() -> {
            if (Math.abs(clamped - previewZoom) >= 0.002f) {
                previewZoom = clamped;
                view.requestRender();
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

    public void setHighlightMetering(boolean enabled) {
        view.queueEvent(() -> {
            metering = enabled;
            meterFailed = false;
            lastMeterFrame = 0;
            meter.reset();
        });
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
            view.requestRender();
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
        meterFbo = 0;
        meterTex = 0;
        meterBuf = null;
        program = 0;
        try {
            program = makeProgram();
            position = glGetAttribLocation(program, "position");
            cameraTransform = glGetUniformLocation(program, "cameraTransform");
            turn = glGetUniformLocation(program, "turn");
            flipY = glGetUniformLocation(program, "flipY");
            previewZoomLoc = glGetUniformLocation(program, "previewZoom");
            grade = glGetUniformLocation(program, "grade");
            look = glGetUniformLocation(program, "look");
            wbShift = glGetUniformLocation(program, "wbShift");
            splitPosLoc = glGetUniformLocation(program, "splitPos");
            cameraImage = glGetUniformLocation(program, "cameraImage");
            glDisable(GL_DITHER);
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
        } catch (RuntimeException e) {
            failed = true;
            report(epoch, "无法初始化相机预览", e);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        viewWidth = width;
        viewHeight = height;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glClearColor(0f, 0f, 0f, 1f);
        glClear(GL_COLOR_BUFFER_BIT);
        if (failed || input == null || viewWidth == 0 || viewHeight == 0 ||
                imageWidth <= 0 || imageHeight <= 0) return;

        int epoch = contextGeneration;
        if (generation.get() != epoch) return;
        try {
            boolean firstFrame = !hasFrame;
            if (pendingFrame.getAndSet(false)) {
                input.updateTexImage();
                input.getTransformMatrix(transform);
                hasFrame = true;
            }
            if (!hasFrame) return;

            float scale = Math.min((float) viewWidth / imageWidth, (float) viewHeight / imageHeight);
            int width = Math.max(1, Math.round(imageWidth * scale));
            int height = Math.max(1, Math.round(imageHeight * scale));
            glViewport((viewWidth - width) / 2, (viewHeight - height) / 2, width, height);
            draw(filter, wbWarmth, wbTint, 0, false, splitPos);
            if (firstFrame) {
                checkGl();
                notifyCurrent(epoch, listener::onFrameReady);
            }
            long frame = input.getTimestamp();
            long interval = histogramEnabled ? 340_000_000L : 650_000_000L;
            if ((metering || histogramEnabled || ambientEnabled) && !meterFailed
                    && (lastMeterFrame == 0 || frame - lastMeterFrame >= interval)) {
                lastMeterFrame = frame;
                try {
                    ByteBuffer sample = readMeterPixels();
                    if (metering || histogramEnabled) {
                        boolean protect = meter.update(sample.duplicate());
                        if (metering) {
                            notifyCurrent(epoch, () -> listener.onHighlightMeter(protect));
                        }
                        if (histogramEnabled) {
                            float[] bins = meter.histogramCopy();
                            float clip = meter.clipFraction();
                            notifyCurrent(epoch, () -> listener.onHistogram(bins, clip));
                        }
                    }
                    if (ambientEnabled && (meterPassCount++ & 1) == 0) {
                        int[] light = sampleSceneLight(sample.duplicate());
                        int ambient = light[0];
                        int diff = Math.abs(android.graphics.Color.red(ambient) - android.graphics.Color.red(lastAmbientSent))
                                + Math.abs(android.graphics.Color.green(ambient) - android.graphics.Color.green(lastAmbientSent))
                                + Math.abs(android.graphics.Color.blue(ambient) - android.graphics.Color.blue(lastAmbientSent));
                        if (lastAmbientSent == 0 || diff >= 12) {
                            lastAmbientSent = ambient;
                            int[] swatches = new int[]{light[1], light[2], light[3]};
                            notifyCurrent(epoch, () -> listener.onSceneLight(ambient, swatches));
                        }
                    }
                } catch (RuntimeException e) {
                    meterFailed = true;
                    notifyCurrent(epoch, () -> listener.onHighlightMeter(false));
                    Log.w("TrueHue", "Highlight metering unavailable", e);
                }
            }
        } catch (RuntimeException e) {
            failed = true;
            report(epoch, "相机预览中断", e);
        }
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

    private static int[] sampleSceneLight(ByteBuffer rgba) {
        int count = rgba.remaining() / 4;
        if (count <= 0) return new int[]{0xffe89b3c, 0xff22201e, 0xff706a62, 0xffd8c2a0};
        long sumR = 0, sumG = 0, sumB = 0;
        long darkR = 0, darkG = 0, darkB = 0, darkN = 0;
        long midR = 0, midG = 0, midB = 0, midN = 0;
        long hiR = 0, hiG = 0, hiB = 0, hiN = 0;
        for (int i = 0; i < count; i++) {
            int r = rgba.get() & 255;
            int g = rgba.get() & 255;
            int b = rgba.get() & 255;
            rgba.get();
            sumR += r;
            sumG += g;
            sumB += b;
            int lum = (54 * r + 183 * g + 19 * b) >> 8;
            if (lum < 72) {
                darkR += r;
                darkG += g;
                darkB += b;
                darkN++;
            } else if (lum < 175) {
                midR += r;
                midG += g;
                midB += b;
                midN++;
            } else {
                hiR += r;
                hiG += g;
                hiB += b;
                hiN++;
            }
        }
        float ar = (float) sumR / count;
        float ag = (float) sumG / count;
        float ab = (float) sumB / count;
        // Lift chroma & normalize luminance gently so scene color warms/cools metallic shutter highlights tastefully
        float avgLum = 0.2126f * ar + 0.7152f * ag + 0.0722f * ab;
        float boost = 1.45f;
        float lr = avgLum + (ar - avgLum) * boost;
        float lg = avgLum + (ag - avgLum) * boost;
        float lb = avgLum + (ab - avgLum) * boost;
        float maxC = Math.max(1f, Math.max(lr, Math.max(lg, lb)));
        float targetPeak = 225f;
        int ambient = 0xff000000
                | (clampByte(lr * (targetPeak / maxC)) << 16)
                | (clampByte(lg * (targetPeak / maxC)) << 8)
                | clampByte(lb * (targetPeak / maxC));

        int s0 = darkN > 0
                ? rgb((int) (darkR / darkN), (int) (darkG / darkN), (int) (darkB / darkN))
                : 0xff22201e;
        int s1 = midN > 0
                ? rgb((int) (midR / midN), (int) (midG / midN), (int) (midB / midN))
                : rgb(Math.round(ar), Math.round(ag), Math.round(ab));
        int s2 = hiN > 0
                ? rgb((int) (hiR / hiN), (int) (hiG / hiN), (int) (hiB / hiN))
                : rgb(Math.min(255, Math.round(ar * 1.25f)), Math.min(255, Math.round(ag * 1.25f)), Math.min(255, Math.round(ab * 1.25f)));
        return new int[]{ambient, s0, s1, s2};
    }

    private static int rgb(int r, int g, int b) {
        return 0xff000000 | (clampByte(r) << 16) | (clampByte(g) << 8) | clampByte(b);
    }

    private static int clampByte(float v) {
        return Math.max(0, Math.min(255, Math.round(v)));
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

    private ByteBuffer readMeterPixels() {
        final int mw = 32, mh = 24;
        if (meterFbo == 0) {
            int[] fbo = new int[1];
            int[] tex = new int[1];
            glGenFramebuffers(1, fbo, 0);
            glGenTextures(1, tex, 0);
            configureTexture(GL_TEXTURE_2D, tex[0]);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, mw, mh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[0], 0);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                glDeleteFramebuffers(1, fbo, 0);
                glDeleteTextures(1, tex, 0);
                throw new IllegalStateException("Incomplete meter framebuffer");
            }
            meterFbo = fbo[0];
            meterTex = tex[0];
            meterBuf = ByteBuffer.allocateDirect(mw * mh * 4).order(ByteOrder.nativeOrder());
        }
        glBindFramebuffer(GL_FRAMEBUFFER, meterFbo);
        glViewport(0, 0, mw, mh);
        draw(PhotoFilter.ORIGINAL, 0f, 0f, 0, true, 0f);
        meterBuf.clear();
        glReadPixels(0, 0, mw, mh, GL_RGBA, GL_UNSIGNED_BYTE, meterBuf);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        meterBuf.rewind();
        return meterBuf;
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
            draw(selected, applyWb ? wbWarmth : 0f, applyWb ? wbTint : 0f, rotation, true, 0f);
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
                      boolean inverted, float split) {
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture);
        glUniform1i(cameraImage, 0);
        glUniformMatrix4fv(cameraTransform, 1, false, transform, 0);
        double rad = Math.toRadians(clockwise);
        glUniform2f(turn, (float) Math.cos(rad), (float) Math.sin(rad));
        glUniform1f(flipY, inverted ? -1f : 1f);
        glUniform1f(previewZoomLoc, Math.max(1f, previewZoom));
        glUniform3f(grade, selected.highlights, selected.shadows, selected.desaturation);
        glUniform3f(look, selected.vibrance, selected.monochrome ? 1f : 0f, selected.masterLook ? 1f : 0f);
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
            if (meterTex != 0) glDeleteTextures(1, new int[]{meterTex}, 0);
            if (meterFbo != 0) glDeleteFramebuffers(1, new int[]{meterFbo}, 0);
            if (program != 0) glDeleteProgram(program);
            externalTexture = 0;
            meterTex = 0;
            meterFbo = 0;
            meterBuf = null;
            program = 0;
        });
    }
}
