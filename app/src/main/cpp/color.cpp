// Full precision counterpart of BayerPipeline.encodeFinalParallel. Each job
// owns one strip. No Java array stays pinned during pixel processing.
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

namespace {
template<class T> inline T smaller(T a, T b) { return a < b ? a : b; }
template<class T> inline T larger(T a, T b) { return a > b ? a : b; }

inline float fromBits(uint32_t bits) {
    float x;
    memcpy(&x, &bits, sizeof(x));
    return x;
}
inline uint32_t bitsOf(float x) {
    uint32_t bits;
    memcpy(&bits, &x, sizeof(bits));
    return bits;
}

inline float logApprox(float x) {
    if (x <= 0.f) return -126.f;
    uint32_t bits = bitsOf(x);
    int exp = int((bits >> 23) & 0xff) - 127;
    float m = fromBits((bits & 0x007fffff) | 0x3f800000);
    float t = (m - 1.f) / (m + 1.f);
    float t2 = t * t;
    return exp + 2.88539008f * t * (1.f + t2 * (0.33333334f + t2 * 0.2f));
}
// Four adjacent pixels have only three distinct illumination samples per row.
// NDK Clang emits SIMD here without reducing precision or contracting operations.
using Quad = float __attribute__((ext_vector_type(4)));
using Int4 = int32_t __attribute__((ext_vector_type(4)));
inline Quad clamp4(Quad x, float lo, float hi) {
    return x >= lo ? (x <= hi ? x : hi) : lo;
}
inline Quad smooth4(Quad x) {
    Quad t = clamp4(x, 0.f, 1.f);
    return t * t * (3.f - 2.f * t);
}
inline Quad log4(Quad x) {
    Int4 bits;
    memcpy(&bits, &x, sizeof(bits));
    Quad exp = __builtin_convertvector(((bits >> 23) & 0xff) - 127, Quad);
    bits = (bits & 0x007fffff) | 0x3f800000;
    Quad m;
    memcpy(&m, &bits, sizeof(m));
    Quad t = (m - 1.f) / (m + 1.f);
    Quad t2 = t * t;
    return exp + 2.88539008f * t * (1.f + t2 * (0.33333334f + t2 * 0.2f));
}
inline Quad exp4(Quad x) {
    x = clamp4(x, -126.f, 126.f);
    Quad fl = __builtin_elementwise_floor(x);
    Quad f = x - fl;
    Quad p = 1.f + f * (0.69303212f + f * (0.24137976f + f * (0.05203236f + f * 0.01355575f)));
    Int4 bits = (__builtin_convertvector(fl, Int4) + 127) << 23;
    Quad scale;
    memcpy(&scale, &bits, sizeof(scale));
    return scale * p;
}
inline Quad load4(const float* p) { Quad q; memcpy(&q, p, sizeof(q)); return q; }
inline void store4(float* p, Quad q) { memcpy(p, &q, sizeof(q)); }

inline float fastCbrt(float x) {
    if (x <= 0.f) return 0.f;
    float y = fromBits(bitsOf(x) / 3 + 0x2a517d47);
    y = (2.f * y + x / (y * y)) * (1.f / 3.f);
    y = (2.f * y + x / (y * y)) * (1.f / 3.f);
    return y;
}
inline float smoothStep(float position) {
    float t = larger(0.f, smaller(1.f, position));
    return t * t * (3.f - 2.f * t);
}
inline float smooth(float lo, float hi, float x) { return smoothStep((x - lo) / (hi - lo)); }

// Use double for the addition to match Math.round(float) just below half steps.
inline int positiveRound(float x) {
    return static_cast<int>(static_cast<double>(x) + 0.5);
}

struct Transfer {
    const float* filmic;
    const uint8_t* gamma;
    const float* LMS_TO_LAB;
    const float* LAB_TO_LMS;

    float opticalFilmic(float x) const {
        if (!(x > 0.f)) return 0.f;
        if (x >= 8.f) return 1.f - 0.002f / (1.f + 0.25f * (x - 8.f));
        float idx = x * 2048.f;
        int i = (int)idx;
        return filmic[i] + (idx - i) * (filmic[i + 1] - filmic[i]);
    }
    unsigned code(float x) const {
        if (!(x > 0.f)) return gamma[0];
        return gamma[x >= 1.f ? 65536 : positiveRound(x * 65536.f)];
    }
    void rgbToOklab(float r, float g, float b, const float* toLms, float* out) const {
        float l = fastCbrt(toLms[0] * r + toLms[1] * g + toLms[2] * b);
        float m = fastCbrt(toLms[3] * r + toLms[4] * g + toLms[5] * b);
        float s = fastCbrt(toLms[6] * r + toLms[7] * g + toLms[8] * b);
        out[0] = LMS_TO_LAB[0] * l + LMS_TO_LAB[1] * m + LMS_TO_LAB[2] * s;
        out[1] = LMS_TO_LAB[3] * l + LMS_TO_LAB[4] * m + LMS_TO_LAB[5] * s;
        out[2] = LMS_TO_LAB[6] * l + LMS_TO_LAB[7] * m + LMS_TO_LAB[8] * s;
    }

    void oklabToRgb(float L, float a, float b, const float* fromLms, float* out) const {
        float l_ = LAB_TO_LMS[0] * L + LAB_TO_LMS[1] * a + LAB_TO_LMS[2] * b;
        float m_ = LAB_TO_LMS[3] * L + LAB_TO_LMS[4] * a + LAB_TO_LMS[5] * b;
        float s_ = LAB_TO_LMS[6] * L + LAB_TO_LMS[7] * a + LAB_TO_LMS[8] * b;
        float l = l_ * l_ * l_;
        float m = m_ * m_ * m_;
        float s = s_ * s_ * s_;
        out[0] = fromLms[0] * l + fromLms[1] * m + fromLms[2] * s;
        out[1] = fromLms[3] * l + fromLms[4] * m + fromLms[5] * s;
        out[2] = fromLms[6] * l + fromLms[7] * m + fromLms[8] * s;
    }


    void encode(float* yPlane, float* crPlane, float* cbPlane,
                const float* baseGrid, int gridStart, int width, int height,
                int top, int count, int rotation, const float* params,
                jint* pixels, jbyte* gainPixels) const {
        float exposure = params[0], blackVeil = params[1];
        float lumR = params[2], lumG = params[3], lumB = params[4];
        float shadowBoost = params[5], noisy = params[6], dimBoost = params[7];
        float clarityGain = params[8], invLogMaxRatio = params[9];
        float shadows = params[10], highlights = params[11];
        const float *toLms = params + 12, *fromLms = params + 21;
        constexpr float maxGainRatio = 3.2f;
        const int baseW = width / 4, baseH = height / 4;
        float labL[3], labC[3], rgbOut[3];
        for (int dy = 0; dy < count; dy++) {
            int y = top + dy;
            int index, step;
            switch (rotation) {
                case 90:  index = count - 1 - dy; step = count; break;
                case 180: index = (count - dy) * width - 1; step = -1; break;
                case 270: index = (width - 1) * count + dy; step = -count; break;
                default:  index = dy * width; step = 1; break;
            }
            int rowOff = dy * width;
            float fy = larger(0.f, smaller(baseH - 1.f, y * 0.25f - 0.375f));
            int iy0 = (int) fy, iy1 = smaller(baseH - 1, iy0 + 1);
            float ty = fy - iy0;
            int bRow0 = (iy0 - gridStart) * baseW, bRow1 = (iy1 - gridStart) * baseW;
            // Work on our private strip copy. fx = x/4 - 3/8, clamped at the image edges.
            const float *a = baseGrid + bRow0, *b = baseGrid + bRow1;
            for (int q = 0; q < baseW; ++q) {
                int idx = rowOff + 4 * q;
                Quad lum = load4(yPlane + idx) * exposure;
                if (blackVeil > 1e-5f) {
                    float veil = blackVeil * exposure;
                    Quad v = lum - veil * smooth4(lum / (3.f * veil));
                    lum = v > 0.f ? v : 0.f;
                }
                int prev = larger(0, q - 1), next = smaller(baseW - 1, q + 1);
                Quad tx{.625f, .875f, .125f, .375f};
                if (q == 0) tx[0] = tx[1] = 0.f;
                if (q + 1 == baseW) tx[2] = tx[3] = 0.f;
                Quad g00{a[prev], a[prev], a[q], a[q]}, g01{a[q], a[q], a[next], a[next]};
                Quad g10{b[prev], b[prev], b[q], b[q]}, g11{b[q], b[q], b[next], b[next]};
                Quad logLum = log4(lum + 0.003f);
                Quad ux = 1.f - tx;
                float uy = 1.f - ty;
                Quad d00 = g00 - logLum, d01 = g01 - logLum;
                Quad d10 = g10 - logLum, d11 = g11 - logLum;
                Quad w00 = (ux * uy) / (1.f + 2.5f * d00 * d00);
                Quad w01 = (tx * uy) / (1.f + 2.5f * d01 * d01);
                Quad w10 = (ux * ty) / (1.f + 2.5f * d10 * d10);
                Quad w11 = (tx * ty) / (1.f + 2.5f * d11 * d11);
                Quad base = (w00 * g00 + w01 * g01 + w10 * g10 + w11 * g11)
                        / (w00 + w01 + w10 + w11);
                Quad detail = logLum - base;
                Quad newBase = base > -.15f ? base - .30f * (base + .15f) : base;
                if (shadowBoost > 0.f) {
                    Quad rise = smooth4((base + 6.f) / 1.5f);
                    Quad fall = 1.f - smooth4((base + 3.6f) / 1.8f);
                    newBase += ((base > -6.f) & (base < -1.8f)) ? shadowBoost * rise * fall : 0.f;
                }
                Quad noiseGate = smooth4((lum - 0.014f) / 0.042f) * (1.f - 0.55f * noisy);
                Quad hiGate = 1.f - smooth4((lum - 0.72f) / 0.38f);
                Quad detailBrake = 1.f - smooth4((__builtin_elementwise_abs(detail) - 0.12f) / 0.22f);
                Quad newLog = newBase + detail * (1.f + clarityGain * noiseGate * hiGate * detailBrake);
                Quad target = exp4(newLog) - 0.003f;
                // The positive ratio floor also covers negative targets. Mask
                // dark lanes before division, preserving their original chroma.
                Quad safe = lum > 1e-5f ? lum : 1.f;
                Quad ratio = lum > 1e-5f ? clamp4(target / safe, .45f, 2.35f) : 1.f;
                store4(yPlane + idx, lum * ratio);
                store4(crPlane + idx, load4(crPlane + idx) * exposure * ratio);
                store4(cbPlane + idx, load4(cbPlane + idx) * exposure * ratio);
            }
            for (int x = 0; x < width; x++, index += step) {
                int idx = rowOff + x;
                float lum = yPlane[idx], cr = crPlane[idx], cb = cbPlane[idx];

                // Reconstruct linear RGB with gamut protection.
                float r = lum + cr;
                float b = lum + cb;
                float g = (lum - lumR * r - lumB * b) / lumG;
                float mn = smaller(r, smaller(g, b));
                if (mn < 0.f) {
                    if (lum <= 0.f) {
                        r = g = b = 0.f;
                    } else {
                        float sat = lum / (lum - mn);
                        r = lum + (r - lum) * sat;
                        g = lum + (g - lum) * sat;
                        b = lum + (b - lum) * sat;
                    }
                }

                float peakHdr = larger(r, larger(g, b));
                if (larger(fabsf(r - g), fabsf(g - b)) < 1e-5f) {
                    float mapped = larger(0.f, smaller(1.f, opticalFilmic(lum)));
                    r = g = b = mapped;
                } else if (peakHdr <= .28f && dimBoost == 0.f) {
                    // Below the shoulder with no chroma recovery, the OKLab
                    // round trip is the identity. Scale linear RGB directly.
                    float gain = lum > 1e-6f ? opticalFilmic(lum) / lum : 0.f;
                    r *= gain;
                    g *= gain;
                    b *= gain;
                } else {
                    float lumMapped = opticalFilmic(lum);
                    float tmScale = lum > 1e-6f ? lumMapped / lum : 0.f;
                    rgbToOklab(r * tmScale, g * tmScale, b * tmScale, toLms, labL);

                    float lTarget = larger(0.f, smaller(0.9999f, labL[0]));
                    float aL = labL[1], bL_ok = labL[2];
                    float cL = (float) sqrtf(aL * aL + bL_ok * bL_ok);

                    // Tightened human skin-tone protection in OkLab (mid-light warm hues, low-to-moderate chroma).
                    float skin = 0.f;
                    if (aL > 0.f && bL_ok > 0.f && cL > 0.022f && lTarget > 0.38f) {
                        float tanH = bL_ok / (aL + 1e-6f);
                        skin = smoothStep((tanH - 0.50f) / 0.25f)
                                * (1.f - smoothStep((tanH - 1.55f) / 0.55f))
                                * smoothStep((lTarget - 0.38f) / 0.14f)
                                * (1.f - smoothStep((lTarget - 0.84f) / 0.10f))
                                * smoothStep((cL - 0.022f) / 0.020f)
                                * (1.f - smoothStep((cL - 0.095f) / 0.045f));
                    }

                    float hiBlend = smoothStep((peakHdr - 0.28f) / 0.22f);
                    float cTarget = cL;
                    if (hiBlend > 0.f) {
                        rgbToOklab(opticalFilmic(r), opticalFilmic(g), opticalFilmic(b), toLms, labC);
                        float peakExcess = smoothStep((peakHdr - 0.40f) / 0.45f);
                        if (labC[0] < lTarget && peakExcess > 0.f) {
                            lTarget += (labC[0] - lTarget) * (0.95f * peakExcess);
                        }
                        float cC = (float) sqrtf(labC[1] * labC[1] + labC[2] * labC[2]);
                        float beta = smaller(0.97f, 0.72f + 0.25f * peakExcess) * hiBlend * (1.f - 0.20f * skin);
                        cTarget = cL + beta * (cC - cL);
                    }

                    // A small, hue-independent recovery in low light only.
                    // Preserve the calibrated hue, especially across lens changes.
                    if (dimBoost > 0.f && cL > .012f) {
                        float lGate = smoothStep((lTarget - .12f) / .14f)
                                * (1.f - smoothStep((lTarget - .68f) / .20f));
                        float cGate = smoothStep((cL - .012f) / .028f)
                                * (1.f - smoothStep((cL - .17f) / .12f));
                        float peakBrake = 1.f - smoothStep((peakHdr - .68f) / .35f);
                        cTarget *= 1.f + .05f * dimBoost * lGate * cGate * peakBrake * (1.f - .50f * skin);
                    }

                    // The per-channel curve informs only lightness and
                    // chroma. Keep the calibrated hue even in highlights.
                    float scaleC = cL > 1e-6f ? cTarget / cL : 0.f;
                    float aT = aL * scaleC;
                    float bT = bL_ok * scaleC;

                    oklabToRgb(lTarget, aT, bT, fromLms, rgbOut);
                    if (rgbOut[0] < 0.f || rgbOut[1] < 0.f || rgbOut[2] < 0.f
                            || rgbOut[0] > 1.f || rgbOut[1] > 1.f || rgbOut[2] > 1.f) {
                        float maxOut = larger(rgbOut[0], larger(rgbOut[1], rgbOut[2]));
                        float cW = smoothStep((cTarget - 0.05f) / 0.10f);
                        float lAnchor = (maxOut > 1.f && lTarget > 0.60f)
                                ? (lTarget - 0.58f * (lTarget - 0.60f) * cW)
                                : lTarget;
                        float lo = 0.f, hi = 1.f;
                        for (int it = 0; it < 5; it++) {
                            float mid = 0.5f * (lo + hi);
                            float lTry = lAnchor + (lTarget - lAnchor) * mid;
                            oklabToRgb(lTry, aT * mid, bT * mid, fromLms, rgbOut);
                            if (rgbOut[0] >= 0.f && rgbOut[1] >= 0.f && rgbOut[2] >= 0.f
                                    && rgbOut[0] <= 1.f && rgbOut[1] <= 1.f && rgbOut[2] <= 1.f) {
                                lo = mid;
                            } else {
                                hi = mid;
                            }
                        }
                        oklabToRgb(lAnchor + (lTarget - lAnchor) * lo, aT * lo, bT * lo, fromLms, rgbOut);
                    }
                    r = larger(0.f, smaller(1.f, rgbOut[0]));
                    g = larger(0.f, smaller(1.f, rgbOut[1]));
                    b = larger(0.f, smaller(1.f, rgbOut[2]));

                    // Leave headroom for texture in saturated highlights.
                    // A shared linear gain cannot rotate the OKLab hue.
                    // The shoulder joins at unit slope and leaves whites alone.
                    float peak = larger(r, larger(g, b));
                    if (peak > .84f) {
                        float span = peak - smaller(r, smaller(g, b));
                        float weight = smoothStep((span - .15f) / .45f);
                        float excess = peak - .84f;
                        float rolled = .84f + excess / (1.f + 3.5f * excess);
                        float gain = 1.f - weight * (peak - rolled) / peak;
                        r *= gain;
                        g *= gain;
                        b *= gain;
                    }
                }

                if (gainPixels && (x & 3) == 1 && (y & 3) == 1) {
                    float peakSdr = larger(0.01f, larger(r, larger(g, b)));
                    float hdrRamp = smoothStep((peakSdr - 0.32f) / 0.28f);
                    float ratio = peakHdr > peakSdr
                            ? 1.f + hdrRamp * smaller(maxGainRatio - 1.f, peakHdr / peakSdr - 1.f)
                            : 1.f;
                    int code = larger(0, smaller(255, positiveRound(255.f * logApprox(ratio) * invLogMaxRatio)));
                    gainPixels[(dy / 4) * baseW + x / 4] = static_cast<jbyte>(code);
                }
                if (shadows != 0.f || highlights != 0.f) {
                    float luminance = lumR * r + lumG * g + lumB * b;
                    float low = smooth(.001f, .025f, luminance) * (1.f - smooth(.035f, .22f, luminance));
                    float high = smooth(.22f, .55f, luminance);
                    float peak = larger(r, larger(g, b));
                    float gain = 1.f + (shadows * low + highlights * high) * (1.f - smooth(.46f, 1.f, peak));
                    r *= gain;
                    g *= gain;
                    b *= gain;
                }
                pixels[index] = static_cast<jint>(0xff000000u | code(r) << 16 | code(g) << 8 | code(b));
            }
        }
    }
};
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_truehue_camera_RawKernels_encode(JNIEnv* env, jclass, jfloatArray y, jfloatArray cr,
        jfloatArray cb, jfloatArray grid, jint width, jint top, jint rows, jint rotation,
        jfloatArray constants, jfloatArray lut, jbyteArray transfer, jintArray output, jbyteArray gain) {
    if (!y || !cr || !cb || !grid || !constants || !lut || !transfer || !output ||
        width < 4 || width > 32768 || rows <= 0 || rows > 32 || top < 0 ||
        ((width | top | rows) & 3) != 0) return JNI_FALSE;
    const int length = env->GetArrayLength(y);
    const int height = length / width, n = rows * width;
    if (height > 32768 || height % 4 || top > height - rows || length % width ||
        env->GetArrayLength(cr) != length || env->GetArrayLength(cb) != length ||
        env->GetArrayLength(grid) != length / 16 || env->GetArrayLength(output) < n ||
        (gain && env->GetArrayLength(gain) < n / 16) || env->GetArrayLength(constants) != 48 ||
        env->GetArrayLength(lut) != 16385 || env->GetArrayLength(transfer) != 65537) return JNI_FALSE;

    // The joint bilateral lookup needs one extra illumination row on either edge.
    int start = larger(0, top / 4 - 1);
    int stop = smaller(height / 4, (top + rows) / 4 + 1);
    int gridCount = (stop - start) * (width / 4);
    size_t bytes = (3 * n + gridCount + 16385) * sizeof(float) + n * sizeof(jint) + 65537 + n / 16;
    auto* buf = static_cast<float*>(malloc(bytes));
    if (!buf) return JNI_FALSE;
    auto* base = buf + 3 * n;
    auto* filmic = base + gridCount;
    auto* pixels = reinterpret_cast<jint*>(filmic + 16385);
    auto* gamma = reinterpret_cast<jbyte*>(pixels + n);
    auto* hdr = gain ? gamma + 65537 : nullptr;
    float params[48];
    env->GetFloatArrayRegion(constants, 0, 48, params);
    env->GetFloatArrayRegion(lut, 0, 16385, filmic);
    env->GetByteArrayRegion(transfer, 0, 65537, gamma);
    env->GetFloatArrayRegion(y, top * width, n, buf);
    env->GetFloatArrayRegion(cr, top * width, n, buf + n);
    env->GetFloatArrayRegion(cb, top * width, n, buf + 2 * n);
    env->GetFloatArrayRegion(grid, start * (width / 4), gridCount, base);
    if (!env->ExceptionCheck()) {
        Transfer curve{filmic, reinterpret_cast<uint8_t*>(gamma), params + 30, params + 39};
        curve.encode(buf, buf + n, buf + 2 * n, base, start, width, height, top, rows,
                     rotation, params, pixels, hdr);
        env->SetIntArrayRegion(output, 0, n, pixels);
        if (gain) env->SetByteArrayRegion(gain, 0, n / 16, hdr);
    }
    free(buf);
    return !env->ExceptionCheck();
}
