// Exact tile search. Small row bands avoid pinning large managed arrays during alignment.
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>

namespace {
constexpr int TILE = 32;
constexpr int RADIUS = 5;
constexpr int REFINE = 2;
inline int lo(int a, int b) { return a < b ? a : b; }
inline int hi(int a, int b) { return a > b ? a : b; }

// Both grids use the same candidate order as BurstRawMerger. A green value at
// quarter resolution is an exact multiple of 1/8 DN. Accumulate in those units
// so the compiler can vectorize without reordering floating-point operations.
// Largest sums are 32*32*65535*8 (coarse) and 64*64*65535 (fine).
template<bool fine, typename T>
void search(const T* ref, const T* alt, int firstAlt, int width, int height,
            int x0, int x1, int y0, int y1, int gx, int gy, int green,
            int& outX, int& outY) {
    constexpr int radius = fine ? REFINE : RADIUS;
    constexpr int step = fine ? 2 : 1;
    constexpr int units = fine ? 1 : 8;
    double best = 1e100;
    outX = gx;
    outY = gy;
    for (int qy = -radius; qy <= radius; ++qy) {
        int dy = gy + qy * step;
        int ys = hi(y0, -dy), ye = lo(y1, height - dy);
        if (ye <= ys) continue;
        for (int qx = -radius; qx <= radius; ++qx) {
            int dx = gx + qx * step;
            int xs = hi(x0, -dx) + green, xe = lo(x1, width - dx);
            if (xe <= xs) continue;
            int count = ((ye - ys + step - 1) / step) * ((xe - xs + step - 1) / step);
            if (count < 16) continue;
            int sad = 0;
            double limit = best * (count * units);
            for (int y = ys; y < ye; y += step) {
                const T* r = ref + (y - y0) * width;
                const T* a = alt + (y + dy - firstAlt) * width;
                for (int x = xs; x < xe; x += step) {
                    if constexpr (fine) sad += abs(int(r[x]) - int(a[x + dx]));
                    else sad += int(fabsf(r[x] - a[x + dx]) * units);
                }
                if (sad > limit) break;
            }
            // The remaining terms are nonnegative. A pruned candidate cannot win.
            double cost = double(sad) / (count * units)
                    + (fine ? 0.1 : 0.08) * (abs(qx) + abs(qy));
            if (cost < best) {
                best = cost;
                outX = dx;
                outY = dy;
            }
        }
    }
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_truehue_camera_RawKernels_align(JNIEnv* env, jclass, jfloatArray ref4, jfloatArray alt4,
        jshortArray ref, jshortArray alt, jint width, jint height, jint green, jint row,
        jint gx, jint gy, jintArray outX, jintArray outY) {
    if (!ref4 || !alt4 || !ref || !alt || !outX || !outY || width < 16 || height < 16 ||
        width > 32768 || height > 32768 || ((width | height) & 3) || green < 0 || green > 1 ||
        gx < -40 || gx > 40 || gy < -40 || gy > 40) return JNI_FALSE;
    const int w = width / 4, h = height / 4;
    const int cols = (w + TILE - 1) / TILE, rows = (h + TILE - 1) / TILE;
    if (row < 0 || row >= rows || env->GetArrayLength(outX) < rows * cols ||
        env->GetArrayLength(outY) < rows * cols || env->GetArrayLength(ref) != width * height ||
        env->GetArrayLength(alt) != width * height || env->GetArrayLength(ref4) != w * h ||
        env->GetArrayLength(alt4) != w * h) return JNI_FALSE;

    const int y0 = row * TILE, y1 = lo(y0 + TILE, h);
    int a0 = hi(0, y0 + gy - RADIUS), a1 = lo(h, y1 + gy + RADIUS);
    if (a1 <= a0) return JNI_FALSE;
    int start = hi(0, a0 * 4 - 2 * REFINE), end = lo(height, a1 * 4 + 2 * REFINE);
    int n4 = (y1 - y0) * w, m4 = (a1 - a0) * w;
    int n = (y1 - y0) * 4 * width, m = (end - start) * width;
    size_t bytes = (n4 + m4) * sizeof(float) + (n + m) * sizeof(jshort);
    auto* coarse = static_cast<float*>(malloc(bytes));
    if (!coarse) return JNI_FALSE;
    auto* sensor = reinterpret_cast<jshort*>(coarse + n4 + m4);
    env->GetFloatArrayRegion(ref4, y0 * w, n4, coarse);
    env->GetFloatArrayRegion(alt4, a0 * w, m4, coarse + n4);
    env->GetShortArrayRegion(ref, y0 * 4 * width, n, sensor);
    env->GetShortArrayRegion(alt, start * width, m, sensor + n);
    if (env->ExceptionCheck()) { free(coarse); return JNI_FALSE; }

    jint xs[256], ys[256];
    const auto* full = reinterpret_cast<const uint16_t*>(sensor);
    for (int tx = 0; tx < cols; tx++) {
        int x0 = tx * TILE, x1 = lo(x0 + TILE, w), dx, dy;
        search<false>(coarse, coarse + n4, a0, w, h, x0, x1, y0, y1, gx, gy, 0, dx, dy);
        search<true>(full, full + n, start, width, height, x0 * 4, x1 * 4, y0 * 4,
                     y1 * 4, dx * 4, dy * 4, green, xs[tx], ys[tx]);
    }
    free(coarse);
    env->SetIntArrayRegion(outX, row * cols, cols, xs);
    env->SetIntArrayRegion(outY, row * cols, cols, ys);
    return !env->ExceptionCheck();
}

// Only use the high nibbles of the first three words if ALL samples fit.
// The fourth original sample is split across those nibbles, with no rounding.
namespace {
template<bool pack>
jboolean convert(JNIEnv* env, jshortArray raw, jshortArray packed) {
    if (!raw || !packed) return JNI_FALSE;
    int size = env->GetArrayLength(raw);
    if (size <= 0 || size % 4 || env->GetArrayLength(packed) != size / 4 * 3) return JNI_FALSE;
    constexpr int CHUNK = 8192;
    jshort plain[CHUNK], compact[CHUNK / 4 * 3];
    for (int pos = 0; pos < size; ) {
        int n = lo(CHUNK, size - pos);
        int offset = (pos / 4) * 3, words = (n / 4) * 3;
        if constexpr (pack) {
            env->GetShortArrayRegion(raw, pos, n, plain);
            uint32_t mask = 0;
            for (int i = 0, j = 0; i < n; i += 4, j += 3) {
                uint32_t a = uint16_t(plain[i]), b = uint16_t(plain[i+1]);
                uint32_t c = uint16_t(plain[i+2]), d = uint16_t(plain[i+3]);
                mask |= a | b | c | d;
                compact[j] = jshort(a | (d << 12));
                compact[j+1] = jshort(b | ((d << 8) & 0xf000));
                compact[j+2] = jshort(c | ((d << 4) & 0xf000));
            }
            if (mask > 4095) return JNI_FALSE;
            env->SetShortArrayRegion(packed, offset, words, compact);
        } else {
            env->GetShortArrayRegion(packed, offset, words, compact);
            for (int i = 0, j = 0; i < n; i += 4, j += 3) {
                uint32_t a = uint16_t(compact[j]), b = uint16_t(compact[j+1]), c = uint16_t(compact[j+2]);
                plain[i] = jshort(a & 4095);
                plain[i+1] = jshort(b & 4095);
                plain[i+2] = jshort(c & 4095);
                plain[i+3] = jshort((a >> 12) | ((b >> 8) & 0xf0) | ((c >> 4) & 0xf00));
            }
            env->SetShortArrayRegion(raw, pos, n, plain);
        }
        if (env->ExceptionCheck()) return JNI_FALSE;
        pos += n;
    }
    return JNI_TRUE;
}
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_truehue_camera_RawKernels_pack(JNIEnv* e, jclass, jshortArray raw, jshortArray packed) {
    return convert<true>(e, raw, packed);
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_truehue_camera_RawKernels_unpack(JNIEnv* e, jclass, jshortArray packed, jshortArray raw) {
    return convert<false>(e, raw, packed);
}
