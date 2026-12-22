package com.truehue.camera;

/** Optional CPU kernels. The portable Java path also runs the JDK reference checks. */
final class RawKernels {
    static final boolean AVAILABLE = load();

    private RawKernels() {}

    private static boolean load() {
        try {
            System.loadLibrary("truehue");
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    static native boolean encode(float[] y, float[] cr, float[] cb, float[] grid,
            int width, int top, int rows, int rotation, float[] constants, float[] filmic,
            byte[] gamma, int[] output, byte[] gain);

    static native boolean align(float[] ref4, float[] alt4, short[] ref, short[] alt,
            int width, int height, int green, int tileRow, int gx, int gy,
            int[] shiftX, int[] shiftY);

    // Each triplet of shorts encodes four complete 12-bit samples. A frame with
    // even one larger value stays unpacked, regardless of the nominal white level.
    static short[] compact(short[] raw) {
        if (!AVAILABLE || raw.length % 4 != 0) return raw;
        short[] packed;
        try {
            packed = new short[(raw.length / 4) * 3];
        } catch (OutOfMemoryError unavailable) {
            // The queue reserved the original frame. Packing it is optional.
            return raw;
        }
        return pack(raw, packed) ? packed : raw;
    }

    static native boolean pack(short[] raw, short[] packed);
    static native boolean unpack(short[] packed, short[] raw);
}
