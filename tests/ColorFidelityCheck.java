package com.truehue.camera;

import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.Locale;

/** Synthetic regression signals, not a measurement of a camera or display. */
public final class ColorFidelityCheck {
    private static final float[] I = {1,0,0, 0,1,0, 0,0,1};
    private static final float[] WHITE = {1,1,1};
    private static final float[] ONE = {1,1,1,1};
    private static final int[] CFA = {0,1,2,3};

    private static double linear(int byteValue) {
        double s = byteValue / 255.;
        return s <= .04045 ? s / 12.92 : Math.pow((s + .055) / 1.055, 2.4);
    }

    private static double hue(double r, double g, double b, boolean p3) {
        if (p3) {
            double sr = 1.2249402*r - .2249402*g;
            double sg = 1.042057*g - .042057*r;
            double sb = -.0196376*r - .078636*g + 1.0982736*b;
            r = sr; g = sg; b = sb;
        }
        double l = Math.cbrt(.412221471*r + .536332536*g + .051445993*b);
        double m = Math.cbrt(.211903498*r + .680699545*g + .107396957*b);
        double s = Math.cbrt(.088302462*r + .281718838*g + .629978701*b);
        return Math.toDegrees(Math.atan2(.025904037*l + .782771766*m - .808675766*s,
                1.977998495*l - 2.428592205*m + .450593710*s));
    }

    private static double hueError(double expected, int out, boolean p3) {
        double actual = hue(linear(out >> 16 & 255), linear(out >> 8 & 255), linear(out & 255), p3);
        return Math.abs(Math.IEEEremainder(actual - expected, 360));
    }

    private static int render(float[] rgb, boolean p3, int mm) {
        return render(rgb, p3, mm, PhotoFilter.ORIGINAL);
    }

    private static int render(float[] rgb, boolean p3, int mm, PhotoFilter tone) {
        int width = 20;
        short[] data = new short[width * width];
        for (int y = 0; y < width; y++) for (int x = 0; x < width; x++) {
            int c = (x & 1) + (y & 1);
            data[y * width + x] = (short)Math.round(rgb[c] * 16383);
        }
        BayerPipeline raw = new BayerPipeline(ShortBuffer.wrap(data), width, 0, 0, width, width,
                CFA, new float[4], 16383f, ONE, p3 ? SensorColorMatrix.srgbMatrixToDisplayP3(I) : I,
                null, 0, 0);
        BayerPipeline.Options opt = new BayerPipeline.Options();
        opt.natural = true;
        opt.filter = tone;
        opt.sceneEv = 12;
        opt.wideGamut = p3;
        opt.equivalentMm = mm;
        opt.iso = 100;
        int[] result = new int[1];
        raw.render(0, opt, (pixels, x, y, w, h) -> result[0] = pixels[w * (h / 2) + w / 2]);
        return result[0];
    }

    // Midtones below the highlight shoulder. Changing exposure should not
    // deliberately rotate greens, deepen blue or tint a particular lens.
    private static void checkMidtones(boolean p3) {
        double[] errors = new double[3 * 6 * 16];
        int i = 0, mismatches = 0;
        for (float level : new float[]{.06f, .12f, .24f}) {
            for (int k = 0; k < 3; k++) for (int side = 0; side < 2; side++) {
                for (int j = 0; j < 16; j++) {
                    float[] rgb = new float[3];
                    rgb[k] = level;
                    rgb[(k + 1 + side) % 3] = level * .20f;
                    rgb[(k + 2 - side) % 3] = level * (.20f + (.8f * (j + .5f) / 16));
                    int out = render(rgb, p3, 23);
                    if (out != render(rgb, p3, 60)) mismatches++;
                    errors[i++] = hueError(hue(rgb[0], rgb[1], rgb[2], false), out, p3);
                }
            }
        }
        Arrays.sort(errors);
        double p95 = errors[(int)Math.ceil(i * .95) - 1];
        System.out.printf(Locale.ROOT, "%s %d patches, absolute OKLab hue error median %.3f°, P95 %.3f°, max %.3f°, lens mismatches %d%n",
                p3 ? "Display P3" : "sRGB", i, errors[i / 2], p95, errors[i - 1], mismatches);
        if (mismatches != 0 || p95 > 2.0 || errors[i-1] > 4.0) throw new AssertionError("RAW midtone hue drift");
    }

    // Exercise the shoulder separately. Channel-by-channel rolloff can rotate
    // a saturated sign or flower even when the midtone check is perfect.
    private static void checkBrightColors(boolean p3, PhotoFilter tone) {
        double[] errors = new double[4 * 6 * 16];
        int n = 0;
        for (float level : new float[]{.38f, .60f, .82f, .96f}) {
            for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++) {
                for (int j = 0; j < 16; j++) {
                    float[] rgb = new float[3];
                    rgb[axis] = level;
                    rgb[(axis + 1 + side) % 3] = level * .08f;
                    rgb[(axis + 2 - side) % 3] = level * (.08f + .92f * (j + .5f) / 16);
                    int pixel = render(rgb, p3, 23, tone);
                    errors[n++] = hueError(hue(rgb[0], rgb[1], rgb[2], false), pixel, p3);
                }
            }
        }
        Arrays.sort(errors);
        double p95 = errors[(int)Math.ceil(n * .95) - 1];
        System.out.printf(Locale.ROOT, "%s %s %d bright patches, hue error median %.3f°, P95 %.3f°, max %.3f°%n",
                p3 ? "Display P3" : "sRGB", tone.id, n, errors[n / 2], p95, errors[n - 1]);
        if (p95 > 1.0 || errors[n - 1] > 2.0) throw new AssertionError("RAW highlight hue drift");
    }

    private static void checkEncoding() {
        for (int i = 0; i <= 65536; i++) {
            float v = i / 65536f;
            double encoded = v <= .0031308 ? 12.92 * v : 1.055 * Math.pow(v, 1 / 2.4) - .055;
            int expected = (int) Math.round(255 * encoded);
            if (PhotoFilter.ORIGINAL.encode(v, v, v) != (0xff000000 | expected * 0x010101)) {
                throw new AssertionError("Incorrect sRGB encoding at " + i);
            }
        }
        System.out.println("PASS: all 65537 linear inputs match the sRGB transfer function");
    }

    private static void checkToneGrid() {
        int n = 0;
        for (int i = 0; i <= 32; i++) for (int j = 0; j <= 32; j++) for (int k = 0; k <= 32; k++) {
            int color = 0xff000000 | Math.round(i * 255f / 32) << 16 | Math.round(j * 255f / 32) << 8
                    | Math.round(k * 255f / 32);
            if (PhotoFilter.ORIGINAL.apply(color) != color) throw new AssertionError("Original changed sRGB");
            for (PhotoFilter f : PhotoFilter.values()) {
                int out = f.apply(color);
                int peak = Math.max(color & 255, Math.max(color >> 8 & 255, color >> 16 & 255));
                int high = Math.max(out & 255, Math.max(out >> 8 & 255, out >> 16 & 255));
                if (peak < 255 && high == 255) throw new AssertionError("Channel clipped");
                if (peak == 255 && color != out) throw new AssertionError("Boundary moved");
                if (peak <= 8) continue;
                for (int bit = 0; bit <= 16; bit += 8) {
                    double ratio = linear(color >> bit & 255) / linear(peak);
                    double delta = Math.abs(linear(out >> bit & 255) - linear(high) * ratio);
                    if (delta > .01) throw new AssertionError("Tone changed channel proportions");
                }
            }
            n++;
        }
        System.out.println("PASS: " + n + " sRGB inputs, neutral path, channel ratios and highlight boundaries");
    }

    private static void checkRamps() {
        // Vary intensity at fixed RGB ratios. In particular, a saturated blue
        // pixel can still have low luminance as its blue channel approaches 1.
        float[] rgb = new float[3];
        int count = 0;
        for (PhotoFilter f : PhotoFilter.values()) for (boolean p3 : new boolean[]{false, true}) {
            for (int axis = 0; axis < 3; axis++) for (int j = 0; j <= 16; j++) for (int k = 0; k <= 16; k++) {
                int last = 0;
                for (int level = 0; level <= 1024; level++) {
                    rgb[axis] = level / 1024f;
                    rgb[(axis + 1) % 3] = rgb[axis] * j / 16f;
                    rgb[(axis + 2) % 3] = rgb[axis] * k / 16f;
                    int out = f.encode(rgb[0], rgb[1], rgb[2], p3);
                    for (int bit = 0; bit <= 16; bit += 8) {
                        if ((out >> bit & 255) < (last >> bit & 255)) {
                            throw new AssertionError(f + " intensity reversed at " + Arrays.toString(rgb));
                        }
                    }
                    last = out;
                }
                count++;
            }
        }
        System.out.println("PASS: " + count + " monotonically increasing colour ramps");
    }

    private static void checkWhiteBalance() {
        float[] last = null;
        float maxJump = 0;
        for (int k = 2800; k <= 8000; k++) {
            SensorColorMatrix.Result r = SensorColorMatrix.fromDngCalibrated(
                    WHITE, I, I, I, I, null, null, 17, 21, true, k, 0);
            if (last != null) for (int j = 0; j < 3; j++) maxJump = Math.max(maxJump, Math.abs(r.neutral[j] - last[j]));
            last = r.neutral;
        }
        System.out.printf(Locale.ROOT, "Largest white-point step per kelvin %.6f%n", maxJump);
        if (maxJump > .001) throw new AssertionError("Abrupt white-point jump");
        if (SensorColorMatrix.previewWarmth(4000, 3200) <= 0 || SensorColorMatrix.previewWarmth(4000, 6500) >= 0
                || SensorColorMatrix.previewWarmth(4000, 4000) != 0 || SensorColorMatrix.previewWarmth(0, 4000) != 0
                || SensorColorMatrix.previewWarmth(4000, 0) != SensorColorMatrix.previewWarmth(4000))
            throw new AssertionError("RAW preview ignored its scene white");
        for (int k : new int[]{2800, 3600, 5500, 7200, 8000}) {
            int p = PhotoFilter.ORIGINAL.apply(0xff808080, SensorColorMatrix.previewWarmth(k), 0);
            if (Integer.compare(p >> 16 & 255, p & 255) != Integer.compare(k, 5500))
                throw new AssertionError("Wrong JPEG warmth at " + k);
        }
    }

    public static void main(String[] args) {
        checkMidtones(false);
        checkMidtones(true);
        for (PhotoFilter tone : PhotoFilter.values()) {
            checkBrightColors(false, tone);
            checkBrightColors(true, tone);
        }
        checkEncoding();
        checkToneGrid();
        checkRamps();
        checkWhiteBalance();
    }
}
