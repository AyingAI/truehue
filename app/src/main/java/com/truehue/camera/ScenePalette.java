package com.truehue.camera;

/** Shared by the preview, the swatch fan and the exported print. Input is packed sRGB. */
final class ScenePalette {
    static final int SIZE = 5;
    static final int PATCH = 65;

    static int argb(java.nio.ByteBuffer data, int offset) {
        return 0xff000000 | (data.get(offset) & 255) << 16 | (data.get(offset + 1) & 255) << 8
                | (data.get(offset + 2) & 255);
    }

    private ScenePalette() {}

    // CSS/sRGB uses red first, no Android alpha byte. Preserve leading zeroes.
    static String hex(int argb) {
        char[] out = new char[7];
        out[0] = '#';
        for (int i = 6; i > 0; i--, argb >>>= 4) {
            out[i] = "0123456789ABCDEF".charAt(argb & 15);
        }
        return new String(out);
    }

    static String hexLines(int[] colors) {
        StringBuilder lines = new StringBuilder();
        for (int color : colors) {
            if (lines.length() > 0) lines.append('\n');
            lines.append(hex(color));
        }
        return lines.toString();
    }

    static final class Point {
        final float x, y;
        Point(float x, float y) {
            this.x = Math.max(0, Math.min(1, x));
            this.y = Math.max(0, Math.min(1, y));
        }

        Point rotated(int clockwise) {
            return switch (Math.floorMod(clockwise, 360)) {
                case 90 -> new Point(1 - y, x);
                case 180 -> new Point(1 - x, 1 - y);
                case 270 -> new Point(y, 1 - x);
                default -> this;
            };
        }

        long pack() {
            return ((long) Math.round(x * 65535) << 16) | Math.round(y * 65535);
        }

        // Old records only use the low 32 bits. Bit 56 distinguishes true
        // black from a missing readout (e.g. shutter pressed during a jump).
        long pack(int preview) {
            return pack() | (preview == 0 ? 0 : (1L << 56) | ((preview & 0xffffffL) << 32));
        }

        static int previewColor(long value) {
            return value < 0 || (value & (1L << 56)) == 0 ? 0 : 0xff000000 | (int) (value >>> 32);
        }

        static Point unpack(long value) {
            return value < 0 ? null : new Point(((value >>> 16) & 65535) / 65535f, (value & 65535) / 65535f);
        }
    }

    // Pick representative pixels, not a more saturated approximation. Starting with
    // the mean's nearest sample, favour clusters with both area and colour separation.
    static int[] extract(int[] pixels) {
        if (pixels.length == 0) throw new IllegalArgumentException("No scene samples");
        int[] palette = new int[SIZE];
        palette[0] = closestPixel(pixels, average(pixels));
        int[] labels = new int[pixels.length];
        for (int k = 1; k < SIZE; k++) {
            int far = 0;
            for (int p : pixels) {
                int d = distance(p, palette[0]);
                for (int j = 1; j < k; j++) d = Math.min(d, distance(p, palette[j]));
                if (d > far) {
                    palette[k] = p;
                    far = d;
                }
            }
            if (far == 0) palette[k] = palette[k - 1];
        }
        int[] r = new int[SIZE], g = new int[SIZE], b = new int[SIZE], n = new int[SIZE];
        for (int pass = 0; pass < 5; pass++) {
            for (int i = 0; i < SIZE; i++) r[i] = g[i] = b[i] = n[i] = 0;
            for (int i = 0; i < pixels.length; i++) {
                int p = pixels[i], j = nearest(palette, p);
                labels[i] = j;
                r[j] += (p >> 16) & 255;
                g[j] += (p >> 8) & 255;
                b[j] += p & 255;
                n[j]++;
            }
            for (int i = 0; i < SIZE; i++) {
                if (n[i] > 0) palette[i] = rgb(r[i] / n[i], g[i] / n[i], b[i] / n[i]);
            }
        }
        int[] means = palette.clone();
        java.util.Arrays.fill(n, Integer.MAX_VALUE);
        for (int i = 0; i < pixels.length; i++) {
            int j = labels[i], d = distance(pixels[i], means[j]);
            if (d < n[j]) {
                n[j] = d;
                palette[j] = pixels[i];
            }
        }
        for (int i = 1; i < SIZE; i++) {
            int p = palette[i], j = i;
            while (j > 0 && luma(palette[j - 1]) > luma(p)) {
                palette[j] = palette[j - 1];
                j--;
            }
            palette[j] = p;
        }
        return palette;
    }

    static int patchColor(int[] patch) {
        int r = 0, g = 0, b = 0;
        for (int y = -2; y <= 2; y++) {
            int row = PATCH * (PATCH / 2 + y) + PATCH / 2;
            for (int x = -2; x <= 2; x++) {
                int p = patch[row + x];
                r += (p >> 16) & 255;
                g += (p >> 8) & 255;
                b += p & 255;
            }
        }
        return rgb((r + 12) / 25, (g + 12) / 25, (b + 12) / 25);
    }

    static int average(int[] pixels) {
        int r = 0, g = 0, b = 0;
        for (int p : pixels) {
            r += (p >> 16) & 255;
            g += (p >> 8) & 255;
            b += p & 255;
        }
        int n = pixels.length;
        return rgb((r + n / 2) / n, (g + n / 2) / n, (b + n / 2) / n);
    }

    private static int rgb(int r, int g, int b) {
        return 0xff000000 | r << 16 | g << 8 | b;
    }

    private static int closestPixel(int[] pixels, int color) {
        return pixels[nearest(pixels, color)];
    }

    static int nearest(int[] palette, int color) {
        int best = Integer.MAX_VALUE, index = 0;
        for (int i = 0; i < palette.length; i++) {
            int d = distance(palette[i], color);
            if (d < best) {
                index = i;
                best = d;
            }
        }
        return index;
    }

    // Match on the same unmodified sRGB samples used for the swatches. A
    // single hot pixel must not light the indicator. Zero means unavailable,
    // while an opaque black target is valid.
    static int match(int[] pixels, int reference, int minSamples) {
        if (reference == 0 || minSamples <= 0) return 0;
        int nearest = 0, best = Integer.MAX_VALUE, count = 0;
        for (int pixel : pixels) {
            int d = distance(pixel, reference);
            if (d > 48 * 48) continue;
            count++;
            if (d < best) {
                best = d;
                nearest = pixel;
            }
        }
        return count >= minSamples ? nearest : 0;
    }

    private static int luma(int c) {
        return 54 * ((c >> 16) & 255) + 183 * ((c >> 8) & 255) + 19 * (c & 255);
    }

    static int distance(int a, int b) {
        int r = ((a >> 16) & 255) - ((b >> 16) & 255);
        int g = ((a >> 8) & 255) - ((b >> 8) & 255);
        int d = (a & 255) - (b & 255);
        // Weight hue differences as well as value. This keeps a small coloured
        // object from disappearing into several brightness levels of the wall.
        int scaleA = 115 + peak(a), scaleB = 115 + peak(b);
        int x = redGreen(a) / scaleA - redGreen(b) / scaleB;
        int y = blueGreen(a) / scaleA - blueGreen(b) / scaleB;
        return r * r + g * g + d * d + 3 * (x * x + y * y + (x - y) * (x - y));
    }

    private static int peak(int c) {
        return Math.max((c >> 16) & 255, Math.max((c >> 8) & 255, c & 255));
    }

    private static int redGreen(int c) {
        return 255 * (((c >> 16) & 255) - ((c >> 8) & 255));
    }

    private static int blueGreen(int c) {
        return 255 * ((c & 255) - ((c >> 8) & 255));
    }
}
