package com.truehue.camera;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.Button;

/** One palette drives the paper leaves, ceramic release and movable sampling glass. */
final class LightControls {
    private static final PathInterpolator EASE = new PathInterpolator(.22f, .8f, .24f, 1f);
    private final int[] tones = {0xff393939, 0xff656565, 0xff909090, 0xffbbbbbb, 0xffebebeb};
    private final View shutter;
    final Fan fan;
    final Loupe loupe;
    private boolean received, picking;
    private float opening, isolation;
    private int picked, leaf = -1;
    private ValueAnimator unfolding, blending, selection, lifting;
    private float liftAmount = 1;
    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF circle = new RectF();
    // Local coordinates are in a 100-unit square, with (0,0) at the button centre.
    private final Shader ceramic = new RadialGradient(2, 15, 53,
            new int[]{0xfffdfcf9, 0xffeeedea, 0xffd2d1cf, 0xffaaa9aa},
            new float[]{0, .60f, .91f, 1}, Shader.TileMode.CLAMP);
    private final Shader bevel = new LinearGradient(0, -38, 0, 38,
            new int[]{0xffffffff, 0xffe9e7e4, 0xffaaa9a8, 0xff7f8081},
            new float[]{0, .42f, .88f, 1}, Shader.TileMode.CLAMP);

    LightControls(Context context, View shutter) {
        this.shutter = shutter;
        fan = new Fan(context);
        loupe = new Loupe(context);
    }

    private void repaint() {
        fan.invalidate();
        shutter.invalidate();
    }

    private static ValueAnimator animate(float from, float to, long millis,
                                         java.util.function.Consumer<Float> step) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            step.accept(to);
            return null;
        }
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setInterpolator(EASE);
        a.setDuration(millis);
        a.addUpdateListener(t -> step.accept((float) t.getAnimatedValue()));
        a.start();
        return a;
    }

    void update(int[] palette) {
        if (!received) {
            received = true;
            System.arraycopy(palette, 0, tones, 0, tones.length);
            unfolding = animate(0, 1, 490, t -> {
                opening = t;
                repaint();
            });
            return;
        }
        if (picking || !shutter.isEnabled()) return;
        boolean different = false;
        for (int i = 0; i < tones.length; i++) {
            if (ScenePalette.distance(tones[i], palette[i]) > 625) different = true;
        }
        if (!different) return;
        if (blending != null) blending.cancel();
        int[] previous = tones.clone();
        blending = animate(0, 1, 300, t -> {
            for (int i = 0; i < tones.length; i++) tones[i] = blend(previous[i], palette[i], t);
            repaint();
        });
    }

    void setPicking(boolean active) {
        if (picking == active) return;
        picking = active;
        if (active && blending != null) blending.cancel();
        loupe.show(active);
        fan.setSelected(active);
        fan.setContentDescription(active ? "收起拾色，返回普通取景" : "拾色，轻点画面选取颜色");
        if (active) {
            if (selection != null) selection.cancel();
            isolation = 0;
            leaf = -1;
        } else {
            transition(0);
        }
        repaint();
    }

    private void transition(float target) {
        if (selection != null) selection.cancel();
        selection = animate(isolation, target, 195, t -> {
            isolation = t;
            repaint();
        });
    }

    int sample(ScenePalette.Point point, int[] pixels) {
        if (!picking || !loupe.fill(point, pixels)) return 0;
        boolean first = leaf == -1;
        if (!first && picked == loupe.color) return picked;
        picked = loupe.color;
        int next = ScenePalette.nearest(tones, picked);
        if (first || ScenePalette.distance(tones[next], picked) + 800 < ScenePalette.distance(tones[leaf], picked)) {
            if (lifting != null) lifting.cancel();
            leaf = next;
            if (first) liftAmount = 1;
            else lifting = animate(0, 1, 130, t -> {
                liftAmount = t;
                fan.invalidate();
            });
        }
        if (first) transition(1);
        repaint();
        return picked;
    }

    void drawShutter(Canvas canvas, float size, float tiltX, float tiltY, float depth) {
        canvas.save();
        canvas.translate(shutter.getWidth() / 2f, shutter.getHeight() / 2f);
        canvas.scale(size / 100f, size / 100f);
        face.setStyle(Paint.Style.STROKE);
        face.setStrokeWidth(6.3f);
        face.setColor(0x47ffffff);
        canvas.drawCircle(0, 0, 44, face);
        circle.set(-44, -44, 44, 44);
        face.setStrokeWidth(5.1f);
        float gap = 3f * (1 - isolation);
        for (int i = 0; i < tones.length; i++) {
            face.setColor(blend(tones[i], picked, isolation));
            canvas.drawArc(circle, 117 + i * 72 + gap / 2, 72 - gap, false, face);
        }
        if (isolation >= .999f) canvas.drawCircle(0, 0, 44, face);
        // Keep a deep separation between the sample and the neutral porcelain.
        face.setStyle(Paint.Style.FILL);
        face.setColor(0xff050506);
        canvas.drawCircle(0, 0, 40, face);
        canvas.translate(0, depth * 1.5f - .6f);
        float s = 1 - depth * .046f;
        canvas.scale(s, s);
        face.setShader(bevel);
        canvas.drawCircle(0, 0, 37.8f, face);
        canvas.save();
        canvas.rotate(tiltX * 7f - tiltY * 4f);
        face.setShader(ceramic);
        canvas.drawCircle(0, 0, 35.6f, face);
        face.setShader(null);
        // A faint reflection inside the glazed lip. The flat outer samples stay exact.
        circle.set(-34, -34, 34, 34);
        face.setStyle(Paint.Style.STROKE);
        face.setStrokeWidth(2.4f);
        for (int i = 0; i < tones.length; i++) {
            face.setColor(blend(tones[i], picked, isolation));
            face.setAlpha(32);
            canvas.drawArc(circle, 117 + i * 72, 72, false, face);
        }
        face.setColor(0xcfffffff);
        face.setStrokeWidth(.85f);
        canvas.drawArc(circle, 30, 106, false, face);
        canvas.restore();
        // A small enamel inlay echoes the fan pivot. Only this inset and the
        // rim take on colour, leaving the finger rest achromatic.
        face.setStyle(Paint.Style.FILL);
        face.setShader(bevel);
        canvas.drawCircle(0, 0, 4.6f, face);
        face.setShader(null);
        face.setColor(0x48000000);
        canvas.drawCircle(0, 0, 3.65f, face);
        face.setColor(blend(tones[2], picked, isolation));
        canvas.drawCircle(0, 0, 2.98f, face);
        if (depth > 0) {
            face.setStyle(Paint.Style.FILL);
            face.setColor(Color.argb(Math.round(30 * depth), 30, 30, 30));
            canvas.drawCircle(0, 0, 37.8f, face);
        }
        canvas.restore();
    }

    private static int blend(int a, int b, float t) {
        return Color.rgb(Math.round(Color.red(a) * (1 - t) + Color.red(b) * t),
                Math.round(Color.green(a) * (1 - t) + Color.green(b) * t),
                Math.round(Color.blue(a) * (1 - t) + Color.blue(b) * t));
    }

    final class Fan extends View {
        private final Paint paper = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Shader pin = new LinearGradient(-2, -3, 2, 3,
                new int[]{0xff82827f, 0xffffffff, 0xff9a9893, 0xffedebe3}, null, Shader.TileMode.CLAMP);

        Fan(Context context) {
            super(context);
            setContentDescription("拾色，轻点画面选取颜色");
            setFocusable(true);
            setClickable(true);
        }

        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

        @Override protected void onDraw(Canvas canvas) {
            float scale = Math.min(getWidth() / 76f, getHeight() / 62f) * (isPressed() ? .94f : 1);
            canvas.save();
            canvas.translate(getWidth() * .5f, getHeight() * .765f);
            canvas.scale(scale, scale);
            for (int i = 0; i < tones.length; i++) {
                if (i != leaf || isolation == 0) drawLeaf(canvas, i, 0);
            }
            if (leaf >= 0 && isolation > 0) drawLeaf(canvas, leaf, isolation);
            paper.setStyle(Paint.Style.FILL);
            paper.setColor(0x66000000);
            canvas.drawCircle(0, .55f, 3.9f, paper);
            paper.setColor(Color.WHITE);
            paper.setShader(pin);
            canvas.drawCircle(0, 0, 3.35f, paper);
            paper.setShader(null);
            paper.setColor(0xff696966);
            canvas.drawCircle(0, 0, 1.05f, paper);
            canvas.restore();
        }

        private void drawLeaf(Canvas canvas, int i, float lift) {
            canvas.save();
            float t = Math.max(0, Math.min(1, (opening - i * .062f) / .75f));
            canvas.rotate((i - 2) * (4 + (20 + 4 * isolation) * t));
            float top = -35 - lift * liftAmount * 7;
            paper.setStyle(Paint.Style.FILL);
            paper.setColor(0x39000000);
            canvas.drawRoundRect(-8, top + .5f, 8, 8.5f, 7.5f, 7.5f, paper);
            paper.setColor(blend(tones[i], picked, lift));
            canvas.drawRoundRect(-7.2f, top, 7.2f, 7, 7.1f, 7.1f, paper);
            paper.setStyle(Paint.Style.STROKE);
            paper.setStrokeWidth(.6f);
            paper.setColor(0x5affffff);
            canvas.drawRoundRect(-7.2f, top, 7.2f, 7, 7.1f, 7.1f, paper);
            canvas.restore();
        }

        @Override protected void onDetachedFromWindow() {
            if (unfolding != null) unfolding.cancel();
            if (blending != null) blending.cancel();
            if (selection != null) selection.cancel();
            if (lifting != null) lifting.cancel();
            opening = received ? 1 : 0;
            isolation = 0;
            super.onDetachedFromWindow();
        }
    }

    static final class Loupe extends View {
        private static final int SIDE = ScenePalette.PATCH;
        private final Bitmap image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path glass = new Path();
        private final RectF bounds = new RectF();
        private final float density;
        private boolean filled;
        private int side;
        private int color;
        private ScenePalette.Point point = new ScenePalette.Point(.5f, .5f);
        private ScenePalette.Point sampled;
        private boolean expiring;
        private final Runnable expire = () -> {
            expiring = false;
            if (sampled != point) {
                filled = false;
                invalidate();
            }
        };

        Loupe(Context context) {
            super(context);
            density = getResources().getDisplayMetrics().density;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setVisibility(GONE);
        }

        void show(boolean active) {
            if (expiring) removeCallbacks(expire);
            expiring = false;
            filled = false;
            sampled = null;
            side = 0;
            animate().cancel();
            setAlpha(1);
            setVisibility(active ? VISIBLE : GONE);
            if (active && ValueAnimator.areAnimatorsEnabled()) {
                setAlpha(0);
                animate().alpha(1).setDuration(145).setInterpolator(EASE).start();
            }
        }

        void move(ScenePalette.Point target) {
            point = target;
            invalidate();
        }

        void waitForPoint() {
            if (filled && !expiring) expiring = postDelayed(expire, 90);
        }

        boolean fill(ScenePalette.Point target, int[] pixels) {
            if (point != target) return false;
            if (expiring) removeCallbacks(expire);
            expiring = false;
            sampled = target;
            color = ScenePalette.patchColor(pixels);
            image.setPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE);
            filled = true;
            invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            // The reticle always follows the finger. Across a cache miss leave
            // the glass at its last accurate location for at most 90 ms, so a
            // single late frame doesn't flash the entire glass off and on.
            ScenePalette.Point anchor = filled ? sampled : point;
            float x = anchor.x * getWidth(), y = anchor.y * getHeight();
            float radius = Math.min(42 * density, Math.min(getWidth(), getHeight()) * .18f);
            if (radius <= 0) return;
            // As the finger reaches the top edge, slide round it instead of
            // jumping from above to below (or clipping the inspection point).
            float orbit = radius * 2.06f;
            float gy = Math.max(radius + 2, y - orbit);
            if (y - orbit >= radius + 2 || side == 0) side = x < getWidth() * .5f ? 1 : -1;
            float offset = (float) Math.sqrt(Math.max(0, orbit * orbit - (y - gy) * (y - gy)));
            float gx = Math.max(radius + 3, Math.min(getWidth() - radius - 3, x + side * offset));
            if (Math.hypot(gx - x, gy - y) < radius * 1.38f) {
                side *= -1;
                gx = Math.max(radius + 3, Math.min(getWidth() - radius - 3, x + side * offset));
            }
            if (filled) {
                bounds.set(gx - radius, gy - radius, gx + radius, gy + radius);
                glass.rewind();
                glass.addCircle(gx, gy, radius, Path.Direction.CW);
                c.save();
                c.clipPath(glass);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.WHITE);
                c.drawBitmap(image, null, bounds, paint);
                c.restore();
                crosshair(c, gx, gy, radius, Color.WHITE);
                crosshair(c, gx, gy, radius * .10f, Color.WHITE);
            }
            x = point.x * getWidth();
            y = point.y * getHeight();
            crosshair(c, x, y, 12 * density, Color.WHITE);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(filled && sampled == point ? color : Color.WHITE);
            c.drawCircle(x, y, 2.5f * density, paint);
            crosshair(c, x, y, 2.5f * density, Color.WHITE);
        }

        private void crosshair(Canvas c, float x, float y, float radius, int ink) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x76000000);
            paint.setStrokeWidth(2.3f * density);
            c.drawCircle(x, y, radius, paint);
            paint.setStrokeWidth(1.15f * density);
            paint.setColor(ink);
            c.drawCircle(x, y, radius, paint);
        }
    }
}
