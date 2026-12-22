package com.truehue.camera;

import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Aligns and merges a handheld burst of Bayer RAW frames into a 12-bit-precision mosaic.
 * All shifts remain strictly even-aligned so Bayer CFA parity is preserved without resampling.
 */
final class BurstRawMerger {
    static final class Result {
        final ShortBuffer bayer12;
        final float[] black12;
        final float white12;
        final float effectiveFrames;
        final int frameCount;

        Result(ShortBuffer bayer12, float[] black12, float white12, float effectiveFrames, int frameCount) {
            this.bayer12 = bayer12;
            this.black12 = black12;
            this.white12 = white12;
            this.effectiveFrames = effectiveFrames;
            this.frameCount = frameCount;
        }
    }

    private static final int WEIGHT_UNIT = 16;
    private static final int TILE_4X = 32; // 32 * 4 = 128 px full-res tile

    final int width, height;
    private final int[] channel;
    private final float[] black;
    private final float white, blackMean, range, noiseSlope, noiseOffset;
    private final int w4, h4, w8, h8;
    private short[] ref;
    private float[] refGreen4, refGreen8;
    private float refSharpness;
    private int[] accum;
    private short[] weightSum;
    private int frameCount;
    boolean useNative = RawKernels.AVAILABLE;
    boolean usedNative;
    private final float[] pairVariance = new float[1 << 16];

    BurstRawMerger(int width, int height, int[] channel, float[] black, float white,
                   float noiseSlope, float noiseOffset) {
        if ((width & 1) != 0 || (height & 1) != 0 || width < 16 || height < 16) {
            throw new IllegalArgumentException("BurstRawMerger 需要偶数尺寸 RAW 图像");
        }
        this.width = width;
        this.height = height;
        this.channel = channel.clone();
        this.black = black.clone();
        this.white = white;
        this.blackMean = 0.25f * (black[0] + black[1] + black[2] + black[3]);
        this.range = Math.max(1f, white - blackMean);
        this.noiseSlope = noiseSlope > 0 ? noiseSlope : 0.0004f;
        this.noiseOffset = noiseOffset > 0 ? noiseOffset : 2e-6f;
        // Identical shot/read noise model for every occurrence of a given sensor code.
        for (int dn = 0; dn < pairVariance.length; dn++) pairVariance[dn] = pairNoiseVar(dn);
        this.w4 = width / 4;
        this.h4 = height / 4;
        this.w8 = w4 / 2;
        this.h8 = h4 / 2;
    }

    static short[] extractActive(ShortBuffer src, int stride, int left, int top, int width, int height) {
        ShortBuffer dup = src.duplicate();
        short[] out = new short[width * height];
        for (int y = 0; y < height; y++) {
            dup.position((top + y) * stride + left);
            dup.get(out, y * width, width);
        }
        return out;
    }

    void setReference(short[] bayer) {
        setReference(bayer, measureSharpness(bayer, width, height, channel));
    }

    void setReference(short[] bayer, float sharpness) {
        if (bayer.length != width * height) throw new IllegalArgumentException("RAW 帧尺寸不匹配");
        this.ref = bayer;
        this.refGreen4 = buildGreen4(bayer);
        this.refGreen8 = buildGreen8(refGreen4);
        this.refSharpness = sharpness;
        int n = bayer.length;
        this.accum = new int[n];
        this.weightSum = new short[n];
        for (int i = 0; i < n; i++) {
            accum[i] = (bayer[i] & 0xffff) * WEIGHT_UNIT;
            weightSum[i] = WEIGHT_UNIT;
        }
        this.frameCount = 1;
    }

    void mergeFrame(short[] alt, ExecutorService pool) {
        mergeFrame(alt, pool, measureSharpness(alt, width, height, channel));
    }

    void mergeFrame(short[] alt, ExecutorService pool, float altSharpness) {
        if (ref == null) {
            setReference(alt, altSharpness);
            return;
        }
        if (alt.length != width * height) return;
        if (refSharpness > 1e-5f && altSharpness < 0.72f * refSharpness) {
            return;
        }
        float[] altGreen4 = buildGreen4(alt);
        float[] altGreen8 = buildGreen8(altGreen4);

        // 1. Coarse global shift on 8x green pyramid (+/-20 steps = +/-160 full-res px).
        int[] global8 = searchGlobal8(altGreen8, pool);
        int gx4 = global8[0] * 2;
        int gy4 = global8[1] * 2;

        // 2. Per-tile alignment (4x grid -> full-res even Bayer quad refinement).
        int tileCols = Math.max(1, (w4 + TILE_4X - 1) / TILE_4X);
        int tileRows = Math.max(1, (h4 + TILE_4X - 1) / TILE_4X);
        int[] shiftX = new int[tileCols * tileRows];
        int[] shiftY = new int[tileCols * tileRows];

        runRows(pool, tileRows, ty -> {
            int green = (channel[0] == 1 || channel[0] == 2) ? 0 : 1;
            if (useNative && RawKernels.AVAILABLE && TILE_4X == 32
                    && RawKernels.align(refGreen4, altGreen4, ref, alt, width, height,
                            green, ty, gx4, gy4, shiftX, shiftY)) {
                if (ty == 0) usedNative = true;
                return;
            }
            int y4Start = ty * TILE_4X;
            int y4End = Math.min(h4, y4Start + TILE_4X);
            for (int tx = 0; tx < tileCols; tx++) {
                int x4Start = tx * TILE_4X;
                int x4End = Math.min(w4, x4Start + TILE_4X);
                int[] best4 = searchTile4(altGreen4, x4Start, y4Start, x4End, y4End, gx4, gy4);
                int[] fine = refineTileBayer(alt, x4Start * 4, y4Start * 4, x4End * 4, y4End * 4,
                        best4[0] * 4, best4[1] * 4);
                int idx = ty * tileCols + tx;
                shiftX[idx] = fine[0];
                shiftY[idx] = fine[1];
            }
        });

        // 3. Motion-robust temporal fusion in 16x16 blocks (each strip is height=16 aligned to 2).
        int blockRows = (height + 15) / 16;
        runRows(pool, blockRows, by -> {
            int y0 = by * 16;
            int y1 = Math.min(height, y0 + 16);
            int ty = Math.min(tileRows - 1, ((y0 + y1) / 2) / (TILE_4X * 4));
            for (int x0 = 0; x0 < width; x0 += 16) {
                int x1 = Math.min(width, x0 + 16);
                int tx = Math.min(tileCols - 1, ((x0 + x1) / 2) / (TILE_4X * 4));
                int dx = shiftX[ty * tileCols + tx];
                int dy = shiftY[ty * tileCols + tx];
                // Keep dx, dy strictly even so CFA parity stays identical!
                dx &= ~1;
                dy &= ~1;
                if (y0 + dy < 0 || y1 + dy > height || x0 + dx < 0 || x1 + dx > width) continue;

                // Measure 16x16 block residual against expected pair shot/read noise.
                double sqSum = 0;
                double varSum = 0;
                int count = 0;
                for (int y = y0; y < y1; y += 2) {
                    int rRow = y * width;
                    int aRow = (y + dy) * width + dx;
                    for (int x = x0; x < x1; x += 2) {
                        int rv = ref[rRow + x] & 0xffff;
                        int av = alt[aRow + x] & 0xffff;
                        float d = av - rv;
                        sqSum += d * d;
                        varSum += pairVariance[rv];
                        count++;
                    }
                }
                if (count == 0) continue;
                float blockRatio = (float) (sqSum / Math.max(1.0, varSum * 3.0));
                if (blockRatio > 4.0f) continue;

                for (int y = y0; y < y1; y++) {
                    int rRow = y * width;
                    int aRow = (y + dy) * width + dx;
                    for (int x = x0; x < x1; x++) {
                        int idx = rRow + x;
                        int rv = ref[idx] & 0xffff;
                        int av = alt[aRow + x] & 0xffff;
                        float d = av - rv;
                        float pVar = pairVariance[rv];
                        float pixelRatio = (d * d) / (pVar * 6.5f);
                        float score = Math.max(blockRatio, pixelRatio);
                        if (score <= 4.0f) {
                            int w = Math.round((float) WEIGHT_UNIT / (1f + score * score));
                            if (w > 0) {
                                accum[idx] += av * w;
                                weightSum[idx] = (short) Math.min(32000, weightSum[idx] + w);
                            }
                        }
                    }
                }
            }
        });
        frameCount++;
    }

    Result finish() { return finish(null); }

    Result finish(ExecutorService pool) {
        if (ref == null) throw new IllegalStateException("未设置参考帧");
        int n = width * height;
        short[] out = new short[n];
        float scale = Math.min(4f, 65535f / white);
        long[] rowWeights = new long[height];
        runRows(pool, height, y -> {
            long sum = 0;
            for (int i = y * width, end = i + width; i < end; i++) {
                int w = weightSum[i] & 0xffff;
                sum += w;
                int scaled = Math.round(scale * accum[i] / w);
                out[i] = (short) Math.max(0, Math.min(65535, scaled));
            }
            rowWeights[y] = sum;
        });
        long totalWeights = 0;
        for (long sum : rowWeights) totalWeights += sum;
        float[] black12 = {black[0] * scale, black[1] * scale, black[2] * scale, black[3] * scale};
        float effectiveFrames = Math.max(1f, (float) ((double) totalWeights / ((double) n * WEIGHT_UNIT)));
        return new Result(ShortBuffer.wrap(out), black12, white * scale, effectiveFrames, frameCount);
    }

    private float pairNoiseVar(int dn) {
        float norm = Math.max(0f, (dn - blackMean) / range);
        float singleVar = Math.max(12f, (noiseSlope * norm + noiseOffset) * range * range);
        return 2.0f * singleVar;
    }

    /** Computes phase-invariant center-crop sharpness on 2x2 Bayer green quads (zero full-frame allocation). */
    static float measureSharpness(short[] bayer, int width, int height, int[] channel) {
        if (bayer == null || bayer.length < width * height || width < 16 || height < 16) return 0f;
        int w2 = width / 2, h2 = height / 2;
        int x0 = Math.max(1, w2 / 5), x1 = Math.min(w2 - 1, w2 - w2 / 5);
        int y0 = Math.max(1, h2 / 5), y1 = Math.min(h2 - 1, h2 - h2 / 5);
        int cw = x1 - x0 + 2;
        if (cw < 4 || y1 - y0 < 2) return 0f;
        int gA = (channel[0] == 1 || channel[0] == 2) ? 0 : 1;
        int gB = (channel[2] == 1 || channel[2] == 2) ? 0 : 1;
        float[] prev = new float[cw], curr = new float[cw], next = new float[cw];
        loadGreen2Row(bayer, width, y0 - 1, x0 - 1, cw, gA, gB, prev);
        loadGreen2Row(bayer, width, y0, x0 - 1, cw, gA, gB, curr);
        double gradSum = 0.0, sigSum = 0.0;
        int count = 0;
        for (int y2 = y0; y2 < y1; y2++) {
            loadGreen2Row(bayer, width, y2 + 1, x0 - 1, cw, gA, gB, next);
            for (int c = 1; c < cw - 1; c++) {
                float val = curr[c];
                float gx = Math.abs(curr[c + 1] - curr[c - 1]);
                float gy = Math.abs(next[c] - prev[c]);
                gradSum += gx + gy;
                sigSum += val;
                count++;
            }
            float[] tmp = prev;
            prev = curr;
            curr = next;
            next = tmp;
        }
        if (count == 0) return 0f;
        double mean = sigSum / count;
        return (float) ((gradSum / count) / Math.max(1.0, mean));
    }

    private static void loadGreen2Row(short[] bayer, int width, int y2, int x2Start, int len,
                                      int gA, int gB, float[] dst) {
        int r0 = (y2 * 2) * width;
        int r1 = r0 + width;
        for (int i = 0; i < len; i++) {
            int x = (x2Start + i) * 2;
            dst[i] = 0.5f * ((bayer[r0 + x + gA] & 0xffff) + (bayer[r1 + x + gB] & 0xffff));
        }
    }

    private float[] buildGreen4(short[] bayer) {
        float[] out = new float[w4 * h4];
        // Each Bayer row has one green per pair. The eight unsigned samples
        // sum exactly in an int, including full-range 16-bit sensor values.
        int green = (channel[0] == 1 || channel[0] == 2) ? 0 : 1;
        int oddOffset = width + 1 - 2 * green;
        for (int y = 0; y < h4; y++) {
            int i = y * 4 * width + green;
            for (int x = 0; x < w4; x++, i += 4) {
                int j = i + oddOffset;
                int k = i + 2 * width;
                int l = j + 2 * width;
                int sum = (bayer[i] & 0xffff) + (bayer[i + 2] & 0xffff)
                        + (bayer[j] & 0xffff) + (bayer[j + 2] & 0xffff)
                        + (bayer[k] & 0xffff) + (bayer[k + 2] & 0xffff)
                        + (bayer[l] & 0xffff) + (bayer[l + 2] & 0xffff);
                out[y * w4 + x] = sum * 0.125f;
            }
        }
        return out;
    }

    private float[] buildGreen8(float[] green4) {
        if (w8 < 1 || h8 < 1) return new float[0];
        float[] out = new float[w8 * h8];
        for (int y = 0; y < h8; y++) {
            int y4 = y * 2;
            for (int x = 0; x < w8; x++) {
                int x4 = x * 2;
                out[y * w8 + x] = 0.25f * (green4[y4 * w4 + x4] + green4[y4 * w4 + x4 + 1]
                        + green4[(y4 + 1) * w4 + x4] + green4[(y4 + 1) * w4 + x4 + 1]);
            }
        }
        return out;
    }

    private int[] searchGlobal8(float[] alt8, ExecutorService pool) {
        if (w8 < 16 || h8 < 16) return new int[]{0, 0};
        int marginX = Math.max(4, w8 / 5), marginY = Math.max(4, h8 / 5);
        int maxShift = Math.min(20, Math.min(marginX, marginY) - 1);
        int side = 2 * maxShift + 1;
        double[] costs = new double[side * side];
        runRows(pool, side, row -> {
            int dy = row - maxShift;
            for (int dx = -maxShift; dx <= maxShift; dx++) {
                double sad = 0;
                for (int y = marginY; y < h8 - marginY; y += 2) {
                    int rRow = y * w8;
                    int aRow = (y + dy) * w8 + dx;
                    for (int x = marginX; x < w8 - marginX; x += 2)
                        sad += Math.abs(refGreen8[rRow + x] - alt8[aRow + x]);
                }
                costs[row * side + dx + maxShift] = sad;
            }
        });
        // Reduce in the original dy/dx order, including ties on flat scenes.
        int best = 0;
        for (int i = 1; i < costs.length; i++) if (costs[i] < costs[best]) best = i;
        return new int[]{best % side - maxShift, best / side - maxShift};
    }

    private int[] searchTile4(float[] alt4, int x0, int y0, int x1, int y1, int gx4, int gy4) {
        int bestDx = gx4, bestDy = gy4;
        double bestCost = Double.MAX_VALUE;
        int radius = 5;
        for (int dy = gy4 - radius; dy <= gy4 + radius; dy++) {
            candidate: for (int dx = gx4 - radius; dx <= gx4 + radius; dx++) {
                int ys = Math.max(y0, -dy), ye = Math.min(y1, h4 - dy);
                int xs = Math.max(x0, -dx), xe = Math.min(x1, w4 - dx);
                if (ye <= ys || xe <= xs) continue;
                int cnt = (ye - ys) * (xe - xs);
                if (cnt < 16) continue;
                double sad = 0, limit = bestCost * cnt;
                for (int y = ys; y < ye; y++) {
                    int rRow = y * w4;
                    int aRow = (y + dy) * w4 + dx;
                    for (int x = xs; x < xe; x++)
                        sad += Math.abs(refGreen4[rRow + x] - alt4[aRow + x]);
                    // Remaining residuals and regularization are non-negative.
                    if (sad > limit) continue candidate;
                }
                double cost = sad / cnt + 0.08 * (Math.abs(dx - gx4) + Math.abs(dy - gy4));
                if (cost < bestCost) {
                    bestCost = cost;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }
        return new int[]{bestDx, bestDy};
    }

    private int[] refineTileBayer(short[] alt, int x0, int y0, int x1, int y1, int baseDx, int baseDy) {
        baseDx &= ~1;
        baseDy &= ~1;
        int gCol = (channel[0] == 1 || channel[0] == 2) ? 0 : 1;
        int bestDx = baseDx, bestDy = baseDy;
        double bestCost = Double.MAX_VALUE;
        for (int qy = -2; qy <= 2; qy++) {
            int dy = baseDy + qy * 2;
            candidate: for (int qx = -2; qx <= 2; qx++) {
                int dx = baseDx + qx * 2;
                int ys = Math.max(y0, -dy), ye = Math.min(y1, height - dy);
                int xs = Math.max(x0, -dx) + gCol, xe = Math.min(x1, width - dx);
                if (ye <= ys || xe <= xs) continue;
                int cnt = ((ye - ys + 1) / 2) * ((xe - xs + 1) / 2);
                if (cnt < 16) continue;
                // At most 64 x 64 unsigned 16-bit residuals per tile fit in an int.
                int sad = 0;
                double limit = bestCost * cnt;
                for (int y = ys; y < ye; y += 2) {
                    int rRow = y * width;
                    int aRow = (y + dy) * width + dx;
                    for (int x = xs; x < xe; x += 2)
                        sad += Math.abs((ref[rRow + x] & 0xffff) - (alt[aRow + x] & 0xffff));
                    if (sad > limit) continue candidate;
                }
                double cost = (double) sad / cnt + 0.1 * (Math.abs(qx) + Math.abs(qy));
                if (cost < bestCost) {
                    bestCost = cost;
                    bestDx = dx;
                    bestDy = dy;
                }
            }
        }
        return new int[]{bestDx, bestDy};
    }

    interface IntTask { void run(int index); }

    private static void runRows(ExecutorService pool, int count, IntTask task) {
        if (pool == null || count <= 1) {
            for (int i = 0; i < count; i++) task.run(i);
            return;
        }
        int workers = Math.min(count, 6);
        int chunk = (count + workers - 1) / workers;
        List<Callable<Void>> jobs = new ArrayList<>(workers);
        for (int w = 0; w < workers; w++) {
            int s = w * chunk, e = Math.min(count, s + chunk);
            if (s >= e) break;
            jobs.add(() -> {
                for (int i = s; i < e; i++) task.run(i);
                return null;
            });
        }
        try {
            for (Future<Void> f : pool.invokeAll(jobs)) f.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            for (int i = 0; i < count; i++) task.run(i);
        } catch (ExecutionException ex) {
            throw new RuntimeException(ex.getCause());
        }
    }
}
