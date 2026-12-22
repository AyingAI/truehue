package com.truehue.camera;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;

/** Zoom dial artwork and the developing animation for a pending photograph. */
final class OpticalMaterials {
    private static Bitmap knob3d;

    private OpticalMaterials() {}

    private static Bitmap decode(Context context, int resId) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inScaled = false;
        return BitmapFactory.decodeResource(context.getResources(), resId, opts);
    }

    static Bitmap knob3d(Context context) {
        if (knob3d == null) knob3d = decode(context, R.drawable.th_knob3d);
        return knob3d;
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
