package com.truehue.camera;

/** Three positions on one contrast control. A single gain preserves linear RGB ratios. */
enum PhotoFilter {
    SOFT("soft", "柔光", "光线太硬", "提亮阴影，压低亮部", "Soft light", .52f, -.16f),
    ORIGINAL("original", "原彩", "日常记录", "保留现场的明暗和冷暖", "Original color", 0f, 0f),
    CONTRAST("contrast", "光影", "画面偏灰", "加深阴影，提亮亮部", "Light and shade", -.40f, .12f);

    final String id, label, use, description, exif;
    final float shadows, highlights;

    // Preserve 16-bit linear precision into the sRGB transfer curve, especially
    // for the weakest channel of a dark or saturated colour.
    static final byte[] ENCODE = new byte[65537];
    private static final float[] DECODE = new float[256];
    static {
        // Compute only the boundaries between adjacent 8-bit codes at startup.
        int start = 0;
        for (int i = 0; i < DECODE.length; i++) {
            DECODE[i] = (float) linear(i / 255.0);
            int end = i == 255 ? ENCODE.length
                    : (int) Math.ceil(linear((i + .5) / 255.0) * (ENCODE.length - 1));
            java.util.Arrays.fill(ENCODE, start, end, (byte) i);
            start = end;
        }
    }

    private static double linear(double v) {
        return v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
    }

    PhotoFilter(String id, String label, String use, String description, String exif,
                float shadows, float highlights) {
        this.id = id;
        this.label = label;
        this.use = use;
        this.description = description;
        this.exif = exif;
        this.shadows = shadows;
        this.highlights = highlights;
    }

    static PhotoFilter fromId(String id) {
        if ("master".equals(id) || "detail".equals(id)) return CONTRAST;
        for (PhotoFilter filter : values()) if (filter.id.equals(id)) return filter;
        return ORIGINAL;
    }

    // Old photos describe the actual processing at capture time, even for retired looks.
    static String labelForExif(String desc) {
        if (desc != null) {
            if (desc.contains("Defined tones")) return "层次";
            if (desc.contains("Monochrome")) return "黑白";
            if (desc.contains("Master light")) return "光影";
            for (PhotoFilter f : values()) if (desc.contains(f.exif)) return f.label;
        }
        return ORIGINAL.label;
    }

    int apply(int argb) {
        return apply(argb, 0f, 0f);
    }

    /** Matches FrameRenderer for an already white-balanced sRGB camera image. */
    int apply(int argb, float warmth, float tint) {
        float r = DECODE[argb >> 16 & 255], g = DECODE[argb >> 8 & 255], b = DECODE[argb & 255];
        if (warmth != 0f || tint != 0f) {
            r *= 1f + warmth;
            g *= 1f - tint * .14f;
            b *= 1f - warmth * .90f;
            float peak = Math.max(r, Math.max(g, b));
            if (peak > 1f) {
                r /= peak;
                g /= peak;
                b /= peak;
            }
        }
        return encode(r, g, b);
    }

    int encode(float r, float g, float b) {
        return encode(r, g, b, false);
    }

    int encode(float r, float g, float b, boolean wideGamut) {
        if (this != ORIGINAL) {
            float y = wideGamut ? (.2290036f * r + .6917267f * g + .0792697f * b)
                    : (.2126f * r + .7152f * g + .0722f * b);
            // The two curves meet at middle grey. Ease back to unity for deep
            // blacks and near the gamut boundary, including saturated primaries.
            float low = smooth(.001f, .025f, y) * (1f - smooth(.035f, .22f, y));
            float high = smooth(.22f, .55f, y);
            float peak = Math.max(r, Math.max(g, b));
            // The roll-off must be wide enough that highly saturated blues
            // keep getting brighter even as their shadow lift fades away.
            float gain = 1f + (shadows * low + highlights * high) * (1f - smooth(.46f, 1f, peak));
            r *= gain;
            g *= gain;
            b *= gain;
        }
        return 0xff000000 | gamma(r) << 16 | gamma(g) << 8 | gamma(b);
    }

    private static float smooth(float lo, float hi, float value) {
        float t = Math.max(0, Math.min(1, (value - lo) / (hi - lo)));
        return t * t * (3 - 2 * t);
    }

    private static int gamma(float x) {
        int i = Math.round(x * (ENCODE.length - 1));
        return ENCODE[Math.max(0, Math.min(ENCODE.length - 1, i))] & 255;
    }
}
