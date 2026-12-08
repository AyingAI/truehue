package com.truehue.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Generates TrueHue archival swatch print cards ("色票印样") with real extracted scene palettes. */
final class TrueHuePrintCard {
    private TrueHuePrintCard() {}

    static Bitmap loadSoftwarePhoto(Context context, Uri uri, int maxEdge) throws IOException {
        ImageDecoder.Source source = ImageDecoder.createSource(context.getContentResolver(), uri);
        return ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int w = info.getSize().getWidth();
            int h = info.getSize().getHeight();
            float scale = Math.min(1f, (float) maxEdge / Math.max(1, Math.max(w, h)));
            decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
        });
    }

    /** Extracts distinct representative scene colors sorted from deep shadow to luminous highlight. */
    static int[] extractPalette(Bitmap softwarePhoto, int count) {
        int sampleW = 72;
        int sampleH = Math.max(16, Math.round(sampleW * (float) softwarePhoto.getHeight() / Math.max(1, softwarePhoto.getWidth())));
        Bitmap small = Bitmap.createScaledBitmap(softwarePhoto, sampleW, sampleH, true);
        int[] pixels = new int[sampleW * sampleH];
        small.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH);
        if (small != softwarePhoto) small.recycle();

        // Quantize into 16x16x16 bins to find dominant clusters quickly
        int[] binCounts = new int[4096];
        long[] sumR = new long[4096];
        long[] sumG = new long[4096];
        long[] sumB = new long[4096];
        for (int c : pixels) {
            int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
            int key = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
            binCounts[key]++;
            sumR[key] += r;
            sumG[key] += g;
            sumB[key] += b;
        }

        List<int[]> candidates = new ArrayList<>();
        for (int k = 0; k < 4096; k++) {
            if (binCounts[k] <= 0) continue;
            int n = binCounts[k];
            int r = (int) (sumR[k] / n);
            int g = (int) (sumG[k] / n);
            int b = (int) (sumB[k] / n);
            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            float chromaWeight = 1f + 0.85f * ((max - min) / 255f);
            candidates.add(new int[]{Math.round(n * chromaWeight), Color.rgb(r, g, b)});
        }
        candidates.sort((a, b) -> Integer.compare(b[0], a[0]));

        List<Integer> picked = new ArrayList<>();
        float minDistSq = 46f * 46f;
        for (int pass = 0; pass < 3 && picked.size() < count; pass++) {
            float threshold = minDistSq * (pass == 0 ? 1f : pass == 1 ? 0.45f : 0.12f);
            for (int[] cand : candidates) {
                if (picked.size() >= count) break;
                int color = cand[1];
                boolean distinct = true;
                for (int existing : picked) {
                    if (colorDistSq(color, existing) < threshold) {
                        distinct = false;
                        break;
                    }
                }
                if (distinct) picked.add(color);
            }
        }
        while (picked.size() < count) {
            picked.add(picked.isEmpty() ? 0xff403d39 : picked.get(picked.size() - 1));
        }

        int[] out = new int[count];
        for (int i = 0; i < count; i++) out[i] = picked.get(i);
        // Sort by perceptual luminance from deep shadow to highlight
        Integer[] boxed = new Integer[count];
        for (int i = 0; i < count; i++) boxed[i] = out[i];
        Arrays.sort(boxed, (a, b) -> Float.compare(luma(a), luma(b)));
        for (int i = 0; i < count; i++) out[i] = boxed[i];
        return out;
    }

    private static float luma(int c) {
        return 0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c);
    }

    private static float colorDistSq(int a, int b) {
        float dr = Color.red(a) - Color.red(b);
        float dg = Color.green(a) - Color.green(b);
        float db = Color.blue(a) - Color.blue(b);
        return 2.0f * dr * dr + 4.0f * dg * dg + 3.0f * db * db;
    }

    /** Renders a museum-grade TrueHue Color-Swatch Print Card ("色票印样"). */
    static Bitmap renderCard(Bitmap softwarePhoto, PhotoStore.PhotoMeta meta, long takenAt,
                             int[] palette, boolean darkPaper) {
        int cardW = 1440;
        int margin = 84;
        int photoW = cardW - 2 * margin;
        int photoH = Math.max(240, Math.round(photoW * (float) softwarePhoto.getHeight() / Math.max(1, softwarePhoto.getWidth())));
        int topPad = 88;
        int footerH = 264;
        int cardH = topPad + photoH + footerH;

        ColorSpace cs = softwarePhoto.getColorSpace();
        Bitmap card = (cs != null && ColorSpace.get(ColorSpace.Named.DISPLAY_P3).equals(cs))
                ? Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888, true, cs)
                : Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888);

        Canvas canvas = new Canvas(card);
        int paperBg = darkPaper ? 0xff141312 : 0xfff5f2eb;
        int ink = darkPaper ? 0xfff4f1ea : 0xff1b1a18;
        int muted = darkPaper ? 0xff9b968e : 0xff6d685f;
        int borderCol = darkPaper ? 0xff312e2a : 0xffdad3c5;
        int accentCol = 0xffe89b3c;

        canvas.drawColor(paperBg);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        // Subtle archival paper weave micro-speckle
        paint.setColor(darkPaper ? 0x06ffffff : 0x06000000);
        for (int y = 0; y < cardH; y += 6) {
            canvas.drawLine(0, y, cardW, y, paint);
        }

        // Photo frame (restore full alpha after translucent paper texture lines)
        paint.setAlpha(255);
        RectF photoRect = new RectF(margin, topPad, margin + photoW, topPad + photoH);
        canvas.drawBitmap(softwarePhoto, null, photoRect, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(borderCol);
        canvas.drawRect(photoRect, paint);

        // 5 real scene color swatches ("此刻的光 · 本色色票")
        int swatchesTop = topPad + photoH + 44;
        int swatchCount = palette != null ? palette.length : 0;
        int swatchGap = 18;
        int swatchW = 72;
        int swatchH = 38;
        RectF swatchRect = new RectF();
        for (int i = 0; i < swatchCount; i++) {
            float x = margin + i * (swatchW + swatchGap);
            swatchRect.set(x, swatchesTop, x + swatchW, swatchesTop + swatchH);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette[i]);
            canvas.drawRoundRect(swatchRect, 6f, 6f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setColor(darkPaper ? 0x33ffffff : 0x24000000);
            canvas.drawRoundRect(swatchRect, 6f, 6f, paint);
        }

        // Swatch caption on right aligned with swatches
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(muted);
        paint.setTextSize(22f);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        String dateStr = takenAt > 0
                ? new SimpleDateFormat("yyyy.MM.dd · HH:mm", Locale.ROOT).format(new Date(takenAt))
                : "TRUEHUE ARCHIVE";
        float dateW = paint.measureText(dateStr);
        canvas.drawText(dateStr, cardW - margin - dateW, swatchesTop + 27f, paint);

        // Editorial divider line
        int ruleY = swatchesTop + swatchH + 34;
        paint.setColor(borderCol);
        paint.setStrokeWidth(1.5f);
        canvas.drawLine(margin, ruleY, cardW - margin, ruleY, paint);

        // Left signature: 本色相机 · TrueHue + optical look badge
        int textY = ruleY + 58;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(ink);
        paint.setTextSize(34f);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        String brand = "本色 · TrueHue";
        canvas.drawText(brand, margin, textY, paint);

        String lookTag = meta != null ? meta.modeLabel + " · " + meta.look + (meta.ultraHdr ? " · 亮彩" : "") : "原彩";
        paint.setColor(accentCol);
        paint.setTextSize(23f);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        canvas.drawText(lookTag, margin, textY + 38f, paint);

        // Right EXIF summary in tabular numerals
        String exif = meta != null && !meta.summary.isEmpty() ? meta.summary : "Display P3 · TrueHue Optical";
        paint.setColor(muted);
        paint.setTextSize(25f);
        paint.setFontFeatureSettings("tnum");
        float exifW = paint.measureText(exif);
        canvas.drawText(exif, cardW - margin - exifW, textY + 8f, paint);

        return card;
    }

    static Uri saveToPictures(Context context, Bitmap card, long takenAt) throws IOException {
        String name = new SimpleDateFormat("'TH_Print_'yyyyMMdd_HHmmss_SSS'.jpg'", Locale.ROOT)
                .format(new Date(takenAt > 0 ? takenAt : System.currentTimeMillis()));
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/TrueHue/");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri uri = resolver.insert(collection, values);
        if (uri == null) throw new IOException("无法保存印样");
        boolean published = false;
        try {
            try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null || !card.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    throw new IOException("编码印样失败");
                }
            }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, values, null, null);
            published = true;
            return uri;
        } finally {
            if (!published) resolver.delete(uri, null, null);
        }
    }

    static Uri writeForShare(Context context, Bitmap card) throws IOException {
        File dir = new File(context.getCacheDir(), "prints");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建缓存目录");
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                // Keep share cache clean
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        String name = "TH_Print_" + System.currentTimeMillis() + ".jpg";
        File outFile = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            if (!card.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                throw new IOException("编码分享印样失败");
            }
        }
        return PrintShareProvider.uriForFile(context, name);
    }
}
