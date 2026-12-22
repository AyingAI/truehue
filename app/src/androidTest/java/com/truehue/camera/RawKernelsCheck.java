package com.truehue.camera;

import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.Random;

/** Run the same native/reference checks on a host JDK and inside the installed APK. */
public final class RawKernelsCheck {
    private static final int[][] CFA = {{0, 1, 2, 3}, {1, 0, 3, 2}, {1, 3, 0, 2}, {3, 1, 2, 0}};
    private static final float[] BLACK = {65, 64, 63, 62};
    private static final float[] GAINS = {1.9f, 1.01f, 1f, 1.35f};
    private static final float[] MATRIX = {1.38f, -.24f, -.14f, -.11f, 1.21f, -.1f, .04f, -.34f, 1.30f};

    private static void checkPacking() {
        // Every code appears in every slot, crossing multiple native chunks.
        short[] source = new short[4 * 4096 + 4];
        for (int i = 0; i < source.length; i++) source[i] = (short) ((i / 4 + i % 4 * 131) & 4095);
        short[] original = source.clone();
        short[] packed = RawKernels.compact(source);
        short[] restored = new short[source.length];
        if (packed.length * 4 != source.length * 3 || !RawKernels.unpack(packed, restored)
                || !Arrays.equals(source, original) || !Arrays.equals(restored, original))
            throw new AssertionError("12-bit RAW did not round-trip");
        for (int value : new int[]{4096, 16383, 32768, 65535}) {
            short[] over = original.clone();
            over[over.length - 1] = (short) value;
            if (RawKernels.compact(over) != over || (over[over.length - 1] & 65535) != value)
                throw new AssertionError("Wide sensor code was truncated");
        }
        if (RawKernels.unpack(new short[4], new short[4])) throw new AssertionError("Malformed RAW accepted");
    }

    private static short[] image(int w, int h, int frame, int maximum) {
        short[] raw = new short[w * h];
        Random rand = new Random(7101 + frame);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sx = x - frame * 6, sy = y + frame * 4;
                int signal = Math.floorMod(sx * 9 + sy * 27 + (sx / 37 ^ sy / 11) * 271, maximum - 100);
                if (sx > 38 && sx < 162) signal = 74 + sy / 12;
                if (frame == 2 && x < 58 && y < 50) signal = maximum - 100;
                raw[y * w + x] = (short) (64 + signal + rand.nextInt(17));
            }
        }
        return raw;
    }

    private static void checkFusion(int w, int h, int[] cfa, int white) {
        BurstRawMerger legacy = new BurstRawMerger(w, h, cfa, BLACK, white, .0006f, .00001f);
        legacy.useNative = false;
        BurstRawMerger fast = new BurstRawMerger(w, h, cfa, BLACK, white, .0006f, .00001f);
        for (int i = 0; i < 4; i++) {
            short[] raw = image(w, h, i, white);
            legacy.mergeFrame(raw, BayerPipeline.POOL);
            fast.mergeFrame(raw, BayerPipeline.POOL);
        }
        BurstRawMerger.Result a = legacy.finish(), b = fast.finish(BayerPipeline.POOL);
        if (legacy.usedNative || !fast.usedNative) throw new AssertionError("Alignment path not exercised");
        if (!a.bayer12.equals(b.bayer12) || a.frameCount != b.frameCount
                || a.effectiveFrames != b.effectiveFrames || !Arrays.equals(a.black12, b.black12)
                || a.white12 != b.white12) throw new AssertionError("RAW fusion or weights changed");
    }

    private static void checkRender(int w, int h, int[] cfa, int rotation, PhotoFilter filter, boolean hdr) {
        short[] raw = image(w, h, 0, 4095);
        int[] reference = new int[w * h];
        int[] accelerated = new int[w * h];
        int stride = rotation % 180 == 0 ? w : h;
        byte[] gain = null;
        for (int pass = 0; pass < 2; pass++) {
            int[] rgb = pass == 0 ? reference : accelerated;
            BayerPipeline pipe = new BayerPipeline(ShortBuffer.wrap(raw), w, 0, 0, w, h,
                    cfa, BLACK, 4095, GAINS, MATRIX, null, 0, 0);
            BayerPipeline.Options opt = new BayerPipeline.Options();
            opt.useNative = pass != 0;
            opt.filter = filter;
            opt.wideGamut = opt.buildGainmap = hdr;
            opt.iso = hdr ? 1600 : 200;
            opt.sceneEv = hdr ? 3.25f : 9.5f;
            opt.equivalentMm = hdr ? 60 : 23;
            BayerPipeline.GainmapData map = pipe.render(rotation, opt, (data, x, y, cols, rows) -> {
                for (int i = 0; i < rows; i++) System.arraycopy(data, i * cols, rgb, (y + i) * stride + x, cols);
            });
            if (opt.usedNative != opt.useNative) throw new AssertionError("Color path not exercised");
            if (hdr && map == null) throw new AssertionError("Missing gainmap");
            if (pass == 0) gain = hdr ? map.pixels : null;
            else if (!Arrays.equals(reference, accelerated) || (hdr && !Arrays.equals(gain, map.pixels)))
                throw new AssertionError("Color or HDR mismatch " + filter + " rotation " + rotation);
        }
    }

    static String verify() {
        if (!RawKernels.AVAILABLE) throw new AssertionError("Native library unavailable");
        checkPacking();
        for (int i = 0; i < CFA.length; i++) {
            checkFusion(396, 268, CFA[i], 4095);
            checkFusion(396, 268, CFA[i], 65535);
            for (PhotoFilter f : PhotoFilter.values()) {
                checkRender(268, 196, CFA[i], i * 90, f, false);
                checkRender(268, 196, CFA[i], i * 90, f, true);
            }
        }
        return "PASS 12-bit packing and wide-sample fallback, 8 fusion and 24 RGB/HDR comparisons.";
    }

    public static void main(String[] args) { System.out.println(verify()); }
}
