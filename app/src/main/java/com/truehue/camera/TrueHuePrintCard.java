package com.truehue.camera;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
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
import java.util.Date;
import java.util.Locale;

/** Generates TrueHue archival swatch print cards ("色卡") with real extracted scene palettes. */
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

    static final class Samples {
        final int[] colors;
        final int selected;
        // Both getPixel and getPixels return packed sRGB. The labels,
        // rendered chips and clipboard must all use these same eight-bit values.
        Samples(int[] colors, int picked) {
            this.colors = colors;
            if (picked == 0) {
                selected = -1;
            } else {
                selected = ScenePalette.nearest(colors, picked);
                colors[selected] = picked;
            }
        }
    }

    static Samples extractPalette(Bitmap photo, ScenePalette.Point point) {
        int w = photo.getWidth(), h = photo.getHeight();
        Bitmap small = Bitmap.createScaledBitmap(photo, 72, Math.max(1, Math.round(72f * h / w)), true);
        int[] pixels = new int[small.getWidth() * small.getHeight()];
        small.getPixels(pixels, 0, small.getWidth(), 0, 0, small.getWidth(), small.getHeight());
        if (small != photo) small.recycle();
        return new Samples(ScenePalette.extract(pixels), point == null ? 0 : samplePatch(photo, point));
    }

    private static int samplePatch(Bitmap photo, ScenePalette.Point point) {
        int w = photo.getWidth(), h = photo.getHeight();
        int x = Math.round(point.x * (w - 1)), y = Math.round(point.y * (h - 1));
        // Convert each pixel before averaging, as the live sRGB readout does.
        // Averaging P3 first can give a different HEX near gamut boundaries.
        int[] pixels = new int[25];
        int n = 0;
        for (int j = y - 2; j <= y + 2; j++) {
            for (int i = x - 2; i <= x + 2; i++) {
                pixels[n++] = photo.getPixel(Math.max(0, Math.min(w - 1, i)), Math.max(0, Math.min(h - 1, j)));
            }
        }
        return ScenePalette.average(pixels);
    }

    static Bitmap renderCard(Bitmap softwarePhoto, PhotoStore.PhotoMeta meta, long takenAt,
                             Samples samples, boolean darkPaper) {
        int cardW = 1440;
        int margin = 84;
        int photoW = cardW - 2 * margin;
        int photoH = Math.max(240, Math.round(photoW * (float) softwarePhoto.getHeight() / Math.max(1, softwarePhoto.getWidth())));
        int topPad = 88;
        int footerH = 506;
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

        // The hand-picked tab extends below the row, so it can also be found by shape.
        int swatchesTop = topPad + photoH + 38;
        int swatchGap = 18;
        int swatchW = (photoW - 4 * swatchGap) / 5;
        int swatchH = 160;
        RectF swatchRect = new RectF();
        for (int i = 0; i < samples.colors.length; i++) {
            float x = margin + i * (swatchW + swatchGap);
            boolean marked = i == samples.selected;
            swatchRect.set(x, swatchesTop, x + swatchW, swatchesTop + swatchH + (marked ? 45 : 0));
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(samples.colors[i]);
            canvas.drawRect(swatchRect, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f);
            paint.setColor(darkPaper ? 0x33ffffff : 0x24000000);
            canvas.drawRect(swatchRect, paint);
            if (marked) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(ink);
                canvas.drawCircle(swatchRect.centerX(), swatchRect.bottom + 23, 6, paint);
            }
        }

        // Leave the photo in its original gamut. Label the sRGB colour chips on
        // the paper, never across the photograph or over the sample itself.
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(ink);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(38f);
        for (int i = 0; i < samples.colors.length; i++) {
            float x = margin + i * (swatchW + swatchGap) + swatchW / 2f;
            canvas.drawText(ScenePalette.hex(samples.colors[i]), x, swatchesTop + swatchH + 123, paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
        String dateStr = takenAt > 0
                ? new SimpleDateFormat("yyyy.MM.dd  ·  HH:mm", Locale.ROOT).format(new Date(takenAt))
                : "TRUEHUE";
        int ruleY = swatchesTop + swatchH + 155;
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

        String lookTag = meta == null ? "" : meta.modeLabel
                + (meta.look.isEmpty() || meta.modeLabel.equals(meta.look) ? "" : " · " + meta.look)
                + (meta.ultraHdr ? " · 亮彩" : "");
        paint.setColor(muted);
        paint.setTextSize(23f);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        canvas.drawText("HEX · sRGB" + (lookTag.isEmpty() ? "" : "   /   " + lookTag), margin, textY + 38f, paint);

        // Right EXIF summary in tabular numerals
        String exif = meta != null && !meta.summary.isEmpty() ? meta.summary : "";
        paint.setColor(muted);
        paint.setTextSize(25f);
        paint.setFontFeatureSettings("tnum");
        canvas.drawText(dateStr, cardW - margin - paint.measureText(dateStr), textY, paint);
        float exifW = paint.measureText(exif);
        canvas.drawText(exif, cardW - margin - exifW, textY + 38f, paint);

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
        if (uri == null) throw new IOException("无法保存色卡");
        boolean published = false;
        try {
            try (OutputStream out = resolver.openOutputStream(uri, "w")) {
                if (out == null || !card.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    throw new IOException("编码色卡失败");
                }
            }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) < 1) throw new IOException("色卡未发布");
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
            // A second share must not remove the first recipient's attachment
            // while that app is still loading it.
            long expired = System.currentTimeMillis() - 60 * 60 * 1000L;
            for (File f : old) {
                if (f.getName().startsWith("TH_Print_") && f.lastModified() < expired) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        File outFile = File.createTempFile("TH_Print_", ".jpg", dir);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            if (!card.compress(Bitmap.CompressFormat.JPEG, 95, fos)) {
                throw new IOException("编码分享色卡失败");
            }
        }
        return PrintShareProvider.uriForFile(context, outFile.getName());
    }
}
