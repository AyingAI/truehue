package com.truehue.camera;

import java.nio.ByteBuffer;

/** Detect changes that inertial sensors miss, e.g. a moving subject or a slow slide. */
final class PreviewMotion {
    private final int columns, stride;
    private final int[] reference, current;
    private boolean initialized;

    PreviewMotion(int width, int height) {
        columns = width / 2;
        stride = width * 4;
        reference = new int[columns * (height / 2)];
        current = new int[reference.length];
    }

    void reset() {
        initialized = false;
    }

    // Use 2x2 averages of the ungraded meter samples to suppress low-light noise.
    // Keep the reference until a real change so slow motion can accumulate.
    boolean changed(ByteBuffer rgba) {
        int changed = 0, total = 0;
        for (int i = 0; i < current.length; i++) {
            int p = (i / columns) * 2 * stride + (i % columns) * 8;
            int r = average(rgba, p, stride);
            int g = average(rgba, p + 1, stride);
            int b = average(rgba, p + 2, stride);
            current[i] = (r << 16) | (g << 8) | b;
            int old = reference[i];
            int diff = Math.max(Math.abs(r - (old >> 16)), Math.max(
                    Math.abs(g - ((old >> 8) & 255)), Math.abs(b - (old & 255))));
            if (diff >= 24) changed++;
            total += diff;
        }
        // Either 4% of tiles change markedly, or the whole frame drifts.
        if (initialized && changed * 100 < 4 * current.length && total < 8 * current.length) return false;
        System.arraycopy(current, 0, reference, 0, current.length);
        boolean moved = initialized;
        initialized = true;
        return moved;
    }

    private static int average(ByteBuffer data, int p, int stride) {
        return ((data.get(p) & 255) + (data.get(p + 4) & 255) +
                (data.get(p + stride) & 255) + (data.get(p + stride + 4) & 255)) / 4;
    }
}
