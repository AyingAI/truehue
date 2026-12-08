package com.truehue.camera;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;

/** Loads Blender 3D perspective hardware renders and drives AGSL relighting & darkroom liquid shaders. */
final class OpticalMaterials {
    private static Bitmap shutterAlbedo, shutterNormal, filmSlot, knob3d, deckGrain;

    private OpticalMaterials() {}

    private static Bitmap decode(Context context, int resId) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        return BitmapFactory.decodeResource(context.getResources(), resId, opts);
    }

    static Bitmap shutterAlbedo3d(Context context) {
        if (shutterAlbedo == null) shutterAlbedo = decode(context, R.drawable.th_shutter3d_0);
        return shutterAlbedo;
    }

    static Bitmap shutterNormal3d(Context context) {
        if (shutterNormal == null) shutterNormal = decode(context, R.drawable.th_shutter3d_normal);
        return shutterNormal;
    }

    static Bitmap filmSlot(Context context) {
        if (filmSlot == null) filmSlot = decode(context, R.drawable.th_film_slot);
        return filmSlot;
    }

    static Bitmap knob3d(Context context) {
        if (knob3d == null) knob3d = decode(context, R.drawable.th_knob3d);
        return knob3d;
    }

    static Bitmap deckGrain(Context context) {
        if (deckGrain == null) deckGrain = decode(context, R.drawable.th_deck_grain);
        return deckGrain;
    }

    /** Dark Gunmetal Titanium or Pure Obsidian machined top-plate background. */
    static Drawable topPlateDrawable(Context context, boolean titaniumFinish) {
        Bitmap tile = deckGrain(context);
        float density = context.getResources().getDisplayMetrics().density;
        return new Drawable() {
            private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint metalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final BitmapShader tileShader = tile != null
                    ? new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) : null;
            private final Matrix matrix = new Matrix();
            private int lastW = -1, lastH = -1;

            {
                basePaint.setColor(titaniumFinish ? 0xff141312 : 0xff0b0b0c);
                if (tileShader != null) {
                    float s = Math.max(0.5f, density * 0.45f);
                    matrix.setScale(s, s);
                    tileShader.setLocalMatrix(matrix);
                    metalPaint.setShader(tileShader);
                    metalPaint.setAlpha(titaniumFinish ? 58 : 0);
                }
            }

            @Override public void draw(Canvas canvas) {
                Rect b = getBounds();
                if (b.isEmpty()) return;
                canvas.drawRect(b, basePaint);
                if (titaniumFinish && tileShader != null) {
                    canvas.drawRect(b, metalPaint);
                }
                if (lastW != b.width() || lastH != b.height()) {
                    lastW = b.width();
                    lastH = b.height();
                    if (titaniumFinish) {
                        sheenPaint.setShader(new LinearGradient(
                                0, b.top, b.width(), b.bottom,
                                new int[]{0x18e8dfd2, 0x00000000, 0x36050505},
                                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
                    } else {
                        sheenPaint.setShader(null);
                    }
                }
                if (titaniumFinish) {
                    canvas.drawRect(b, sheenPaint);
                }
                float sw = Math.max(1f, density * 0.75f);
                edgePaint.setStrokeWidth(sw);
                if (titaniumFinish) {
                    edgePaint.setColor(0xff262320);
                    canvas.drawLine(b.left, b.top + sw * 0.5f, b.right, b.top + sw * 0.5f, edgePaint);
                    edgePaint.setColor(0xff070707);
                    canvas.drawLine(b.left, b.bottom - sw * 0.5f, b.right, b.bottom - sw * 0.5f, edgePaint);
                } else {
                    edgePaint.setColor(0xff191817);
                    canvas.drawLine(b.left, b.bottom - sw * 0.5f, b.right, b.bottom - sw * 0.5f, edgePaint);
                }
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter cf) {}
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    /** Sculpted 3D lower mechanical deck: dark gunmetal titanium bezel + recessed obsidian vulcanite grip island. */
    static Drawable sculptedDeckDrawable(Context context, boolean titaniumFinish) {
        Bitmap gripTile = deckGrain(context);
        float density = context.getResources().getDisplayMetrics().density;
        return new Drawable() {
            private final Paint platePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint grainOverlayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint gripPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint gripShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF island = new RectF();
            private final BitmapShader plateShader = gripTile != null
                    ? new BitmapShader(gripTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) : null;
            private final BitmapShader gripShader = gripTile != null
                    ? new BitmapShader(gripTile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) : null;
            private final Matrix matrix = new Matrix();
            private int lastW = -1, lastH = -1;

            {
                float s = Math.max(0.5f, density * 0.45f);
                matrix.setScale(s, s);
                if (plateShader != null) {
                    plateShader.setLocalMatrix(matrix);
                    grainOverlayPaint.setShader(plateShader);
                    grainOverlayPaint.setAlpha(titaniumFinish ? 50 : 0);
                }
                if (gripShader != null) {
                    gripShader.setLocalMatrix(matrix);
                    gripPaint.setShader(gripShader);
                } else {
                    gripPaint.setColor(0xff100f0e);
                }
            }

            @Override public void draw(Canvas canvas) {
                Rect b = getBounds();
                if (b.isEmpty()) return;
                if (lastW != b.width() || lastH != b.height()) {
                    lastW = b.width();
                    lastH = b.height();
                    platePaint.setShader(new LinearGradient(
                            0, b.top, 0, b.bottom,
                            titaniumFinish ? new int[]{0xff1b1917, 0xff151412, 0xff121110}
                                    : new int[]{0xff0e0e0f, 0xff0b0b0c},
                            null, Shader.TileMode.CLAMP));
                    gripShadow.setShader(new LinearGradient(
                            0, b.top + 8 * density, 0, b.bottom - 6 * density,
                            new int[]{0x60000000, 0x16000000, 0x46000000},
                            new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
                }
                canvas.drawRect(b, platePaint);
                if (titaniumFinish && plateShader != null) {
                    canvas.drawRect(b, grainOverlayPaint);
                }

                // Top machined step highlight
                linePaint.setStyle(Paint.Style.STROKE);
                linePaint.setStrokeWidth(Math.max(1f, density));
                linePaint.setColor(titaniumFinish ? 0xff3b3630 : 0xff1f1d1b);
                canvas.drawLine(b.left, b.top + density * 0.5f, b.right, b.top + density * 0.5f, linePaint);

                if (titaniumFinish) {
                    // Sculpted recessed matte obsidian vulcanite leatherette island with titanium bevel rim
                    float padX = 8f * density;
                    float padTop = 7f * density;
                    float padBot = 6f * density;
                    float r = 22f * density;
                    island.set(b.left + padX, b.top + padTop, b.right - padX, b.bottom - padBot);
                    canvas.drawRoundRect(island, r, r, gripPaint);
                    canvas.drawRoundRect(island, r, r, gripShadow);

                    linePaint.setStrokeWidth(Math.max(1f, density * 1.0f));
                    linePaint.setColor(0xff2a2622);
                    canvas.drawRoundRect(island, r, r, linePaint);
                }
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter cf) {}
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    /** Single-texture 3D perspective plunging shutter renderer with NaN-safe AGSL scene-light relighting. */
    static final class ShutterRenderer {
        private final Bitmap albedo;
        private final Bitmap normalMap;
        private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF dst = new RectF();
        private final AgslShutter agsl;

        ShutterRenderer(Context context) {
            albedo = shutterAlbedo3d(context);
            normalMap = shutterNormal3d(context);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && albedo != null && normalMap != null) {
                agsl = new AgslShutter(albedo, normalMap);
            } else {
                agsl = null;
            }
        }

        void draw(Canvas canvas, int width, int height, float tiltX, float tiltY,
                  int sceneColor, float pressFraction) {
            if (width <= 0 || height <= 0) return;
            float clamped = Math.max(0f, Math.min(1f, pressFraction));
            float scale = 1f - 0.045f * clamped;
            float plungeY = height * 0.02f * clamped;
            canvas.save();
            canvas.translate(width * 0.5f, height * 0.5f + plungeY);
            canvas.scale(scale, scale);
            canvas.translate(-width * 0.5f, -height * 0.5f);
            if (agsl != null) {
                agsl.draw(canvas, width, height, tiltX, tiltY, sceneColor, clamped);
                canvas.restore();
                return;
            }
            if (albedo != null) {
                dst.set(0f, 0f, width, height);
                canvas.drawBitmap(albedo, null, dst, fallbackPaint);
            }

            float cx = width * (0.5f - Math.max(-0.20f, Math.min(0.20f, tiltX * 0.20f)));
            float cy = height * (0.40f + Math.max(-0.20f, Math.min(0.20f, tiltY * 0.20f)));
            int r = Color.red(sceneColor), g = Color.green(sceneColor), b = Color.blue(sceneColor);
            int glow = Color.argb(Math.round(44 * (1f - 0.35f * clamped)), r, g, b);
            sheenPaint.setShader(new RadialGradient(cx, cy, width * 0.45f,
                    new int[]{glow, 0}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(width * 0.5f, height * 0.48f, width * 0.40f, sheenPaint);
            canvas.restore();
        }

        @TargetApi(Build.VERSION_CODES.TIRAMISU)
        private static final class AgslShutter {
            private static final String SHADER = """
                    uniform shader uAlbedo;
                    uniform shader uNormal;
                    uniform float3 uLightDir;
                    uniform float3 uAmbient;
                    uniform float uPressed;

                    half4 main(float2 fragCoord) {
                        half4 base = uAlbedo.eval(fragCoord);
                        float a = float(base.a);
                        if (a <= 0.004) return half4(0.0);

                        float3 albedo = float3(base.rgb) / max(a, 0.001);
                        float3 nRaw = float3(uNormal.eval(fragCoord).rgb) * 2.0 - 1.0;
                        float3 n = normalize(nRaw + float3(0.0, 0.0, 0.0001));
                        float3 l = normalize(uLightDir);
                        float3 v = float3(0.0, 0.0, 1.0);
                        float3 h = normalize(l + v);

                        float ndotl = clamp(dot(n, l), 0.0, 1.0);
                        float ndoth = clamp(dot(n, h), 0.0, 1.0);
                        float ndotv = clamp(dot(n, v), 0.0, 1.0);
                        float spec = pow(max(ndoth, 0.0001), 28.0) * smoothstep(0.02, 0.12, ndoth);
                        float fresnel = pow(max(1.0 - ndotv, 0.0001), 2.4);

                        float depthDim = 1.0 - 0.14 * uPressed;
                        float lightWeight = 1.0 - 0.45 * uPressed;
                        float3 lit = albedo * (0.95 * depthDim + 0.10 * ndotl * uAmbient * lightWeight)
                                   + uAmbient * (0.16 * spec + 0.07 * fresnel * ndotl) * lightWeight;
                        lit = clamp(lit, 0.0, 1.0);
                        return half4(half3(lit * a), half(a));
                    }
                    """;

            private final RuntimeShader runtime = new RuntimeShader(SHADER);
            private final BitmapShader albedoShader;
            private final BitmapShader normalShader;
            private final Matrix matrix = new Matrix();
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final float srcW, srcH, normW, normH;
            private int lastW = -1, lastH = -1;

            AgslShutter(Bitmap albedo, Bitmap normal) {
                albedoShader = new BitmapShader(albedo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                normalShader = new BitmapShader(normal, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                srcW = albedo.getWidth();
                srcH = albedo.getHeight();
                normW = normal.getWidth();
                normH = normal.getHeight();
                runtime.setInputShader("uAlbedo", albedoShader);
                runtime.setInputShader("uNormal", normalShader);
                paint.setShader(runtime);
            }

            void draw(Canvas canvas, int w, int h, float tiltX, float tiltY, int sceneColor, float pressFraction) {
                if (w != lastW || h != lastH) {
                    lastW = w;
                    lastH = h;
                    matrix.setScale(w / srcW, h / srcH);
                    albedoShader.setLocalMatrix(matrix);
                    runtime.setInputShader("uAlbedo", albedoShader);
                    matrix.setScale(w / normW, h / normH);
                    normalShader.setLocalMatrix(matrix);
                    runtime.setInputShader("uNormal", normalShader);
                }
                float lx = Math.max(-0.85f, Math.min(0.85f, -0.35f - tiltX * 0.60f));
                float ly = Math.max(-0.85f, Math.min(0.85f, 0.40f + tiltY * 0.60f));
                float lz = 0.84f;
                float len = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
                runtime.setFloatUniform("uLightDir", lx / len, ly / len, lz / len);
                runtime.setFloatUniform("uAmbient",
                        Color.red(sceneColor) / 255f,
                        Color.green(sceneColor) / 255f,
                        Color.blue(sceneColor) / 255f);
                runtime.setFloatUniform("uPressed", pressFraction);
                canvas.drawRect(0f, 0f, w, h, paint);
            }
        }
    }

    /** Renders slow darkroom chemical developer ripples & warm safelight waves over a latent print. */
    static final class DarkroomLiquidRenderer {
        private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix sweepMatrix = new Matrix();
        private final LinearGradient sweepGrad = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{0x00e89b3c, 0x3fe89b3c, 0x00e89b3c},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        private final ColorMatrixColorFilter sepiaFilter;
        private final AgslLiquid agsl;

        DarkroomLiquidRenderer() {
            sweepPaint.setShader(sweepGrad);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0.18f);
            cm.postConcat(new ColorMatrix(new float[]{
                    1.05f, 0, 0, 0, 8,
                    0, 0.90f, 0, 0, 2,
                    0, 0, 0.72f, 0, -4,
                    0, 0, 0, 1, 0
            }));
            sepiaFilter = new ColorMatrixColorFilter(cm);
            agsl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ? new AgslLiquid() : null;
        }

        void draw(Canvas canvas, Bitmap latent, RectF dst, float phase) {
            if (latent == null || latent.isRecycled() || dst.isEmpty()) return;
            if (agsl != null) {
                agsl.draw(canvas, latent, dst, phase);
                return;
            }
            fallbackPaint.setColorFilter(sepiaFilter);
            fallbackPaint.setAlpha(Math.round(190 + 45 * (float) Math.sin(phase * 2.0 * Math.PI)));
            canvas.drawBitmap(latent, null, dst, fallbackPaint);
            fallbackPaint.setAlpha(255);
            fallbackPaint.setColorFilter(null);

            float sy = dst.top - dst.height() * 0.4f + dst.height() * 1.8f * phase;
            sweepMatrix.setScale(1f, Math.max(1f, dst.height() * 0.45f));
            sweepMatrix.postTranslate(0f, sy);
            sweepGrad.setLocalMatrix(sweepMatrix);
            canvas.drawRect(dst, sweepPaint);
        }

        @TargetApi(Build.VERSION_CODES.TIRAMISU)
        private static final class AgslLiquid {
            private static final String SHADER = """
                    uniform shader uImage;
                    uniform float2 uOrigin;
                    uniform float2 uSize;
                    uniform float uPhase;

                    half4 main(float2 fragCoord) {
                        float2 uv = clamp((fragCoord - uOrigin) / max(uSize, float2(1.0)), 0.0, 1.0);
                        float t = uPhase * 6.2831853;
                        float waveX = sin(uv.y * 12.0 - t) * cos(uv.x * 5.0 + t * 0.5) * 0.008;
                        float waveY = cos(uv.x * 10.0 + t) * 0.006;
                        float2 samplePt = uOrigin + clamp(uv + float2(waveX, waveY), 0.002, 0.998) * uSize;

                        half4 s = uImage.eval(samplePt);
                        float lum = dot(float3(s.rgb), float3(0.299, 0.587, 0.114));
                        float3 warmMono = float3(lum * 1.06 + 0.03, lum * 0.89 + 0.01, lum * 0.71);
                        float3 mixed = mix(warmMono, float3(s.rgb), 0.24 + 0.14 * sin(t));

                        float band = exp(-pow(max(abs(uv.y - fract(uPhase * 1.1)), 0.0001) * 5.5, 2.0));
                        mixed += float3(0.91, 0.58, 0.22) * band * 0.22;
                        float vig = 1.0 - 0.18 * dot(uv - 0.5, uv - 0.5);
                        return half4(half3(clamp(mixed * vig, 0.0, 1.0)), 1.0);
                    }
                    """;

            private final RuntimeShader runtime = new RuntimeShader(SHADER);
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Matrix matrix = new Matrix();
            private Bitmap boundBmp;
            private BitmapShader boundShader;
            private float lastL, lastT, lastW, lastH;

            AgslLiquid() {
                paint.setShader(runtime);
            }

            void draw(Canvas canvas, Bitmap bmp, RectF dst, float phase) {
                if (bmp != boundBmp) {
                    boundBmp = bmp;
                    boundShader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    runtime.setInputShader("uImage", boundShader);
                    lastW = -1f;
                }
                if (dst.left != lastL || dst.top != lastT || dst.width() != lastW || dst.height() != lastH) {
                    lastL = dst.left;
                    lastT = dst.top;
                    lastW = dst.width();
                    lastH = dst.height();
                    matrix.setScale(dst.width() / Math.max(1f, bmp.getWidth()),
                            dst.height() / Math.max(1f, bmp.getHeight()));
                    matrix.postTranslate(dst.left, dst.top);
                    boundShader.setLocalMatrix(matrix);
                    runtime.setInputShader("uImage", boundShader);
                    runtime.setFloatUniform("uOrigin", dst.left, dst.top);
                    runtime.setFloatUniform("uSize", dst.width(), dst.height());
                }
                runtime.setFloatUniform("uPhase", phase);
                canvas.drawRect(dst, paint);
            }
        }
    }
}
