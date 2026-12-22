package com.truehue.camera;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.IntConsumer;

/** The readout replaces the zoom controls only while picking. No per-frame layout changes. */
final class ColorCodeBar extends View {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final float sp;
    private int displayed, drawnColor;
    private ScenePalette.Point pendingPoint, drawnPoint;
    private String code, drawnCode;
    private boolean holding;
    private Runnable firstReading;
    private final Runnable clearStale = () -> {
        if (!isEnabled()) reset();
    };
    private final Runnable release = () -> holding = false;

    ColorCodeBar(CameraScreen ui) {
        super(ui.getContext());
        dp = getResources().getDisplayMetrics().density;
        sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1, getResources().getDisplayMetrics());
        setMinimumHeight(ui.dp(76));
        setFocusable(true);
        setOnClickListener(v -> {
            if (isEnabled() && code != null) copy(v, code);
        });
        reset();
    }

    void reset() {
        removeCallbacks(release);
        removeCallbacks(clearStale);
        holding = false;
        pendingPoint = drawnPoint = null;
        drawnCode = code = null;
        setEnabled(false);
        setContentDescription("等待取景颜色");
        invalidate();
    }

    void onFirstReading(Runnable action) {
        firstReading = action;
    }

    // Do not copy the last material while the new point is in flight.
    // Brief misses should not flash dashes between two valid readings.
    void waitForPoint() {
        if (!isEnabled() || holding) return;
        drawnCode = null;
        setEnabled(false);
        setContentDescription("等待取景颜色");
        postDelayed(clearStale, 90);
    }

    int drawnColorFor(ScenePalette.Point point) {
        return point != null && drawnPoint == point && isEnabled() && drawnCode != null ? drawnColor : 0;
    }

    void display(ScenePalette.Point point, int color) {
        if (holding || (isEnabled() && point == pendingPoint && code != null && color == displayed)) return;
        if (drawnPoint != point) drawnCode = null;
        pendingPoint = point;
        if (!isEnabled()) removeCallbacks(clearStale);
        displayed = color;
        code = ScenePalette.hex(color);
        setEnabled(true);
        setContentDescription("复制 sRGB 色号 " + code);
        invalidate();
    }

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (!isEnabled() || drawnCode == null) return false;
            removeCallbacks(release);
            // A camera callback can arrive between the previous draw and DOWN.
            // Commit the last code that actually reached the canvas.
            displayed = drawnColor;
            code = drawnCode;
            setContentDescription("复制 sRGB 色号 " + code);
            holding = true;
        }
        boolean handled = super.onTouchEvent(event);
        // performClick can be posted by View after UP. Keep the value visible on DOWN
        // until that click completes, even if a newer frame has already arrived.
        if (event.getActionMasked() == MotionEvent.ACTION_UP) post(release);
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) holding = false;
        return handled;
    }

    @Override protected void onDraw(Canvas c) {
        if (isEnabled()) {
            drawnPoint = pendingPoint;
            drawnColor = displayed;
            drawnCode = code;
            if (firstReading != null && drawnCode != null && isShown()) {
                post(firstReading);
                firstReading = null;
            }
        }
        float scale = Math.min(1.45f, Math.min(sp / dp, getWidth() / (dp * 215)));
        float unit = dp * scale;
        float cx = getWidth() / 2f, cy = getHeight() / 2f - unit * 9;
        ink.setStyle(Paint.Style.FILL);
        ink.setTypeface(Typeface.MONOSPACE);
        ink.setTextSize(20 * unit);
        ink.setTextAlign(Paint.Align.CENTER);
        ink.setColor(isPressed() ? 0xffadadae : CameraScreen.INK);
        c.drawText(code == null ? "······" : code, cx, cy - (ink.ascent() + ink.descent()) / 2, ink);
        if (code != null) {
            float x = cx - 73 * unit, y = cy - 10 * unit;
            ink.setColor(displayed);
            c.drawRoundRect(x, y, x + 20 * unit, y + 20 * unit, 5 * unit, 5 * unit, ink);
            ink.setStyle(Paint.Style.STROKE);
            ink.setStrokeWidth(Math.max(1, dp * .8f));
            ink.setColor(0x55ffffff);
            c.drawRoundRect(x, y, x + 20 * unit, y + 20 * unit, 5 * unit, 5 * unit, ink);
            c.save();
            c.translate(cx + 56 * unit, cy - 8 * unit);
            c.scale(unit, unit);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setStrokeWidth(1.25f);
            ink.setColor(0xffcecfd0);
            c.drawRoundRect(5, 5, 15, 16, 2, 2, ink);
            c.drawLine(1, 11, 1, 1, ink);
            c.drawLine(1, 1, 10, 1, ink);
            c.restore();
        }
        ink.setStyle(Paint.Style.FILL);
        ink.setTypeface(Typeface.DEFAULT);
        ink.setColor(0xffb8b8ba);
        ink.setTextSize(11 * unit);
        c.drawText("sRGB  ·  滑动取色，点色号复制", cx, cy + 24 * unit, ink);
    }

    static void copy(View from, String text) {
        Context context = from.getContext();
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        try {
            if (clipboard == null) throw new IllegalStateException("Clipboard unavailable");
            clipboard.setPrimaryClip(ClipData.newPlainText("sRGB HEX", text));
        } catch (SecurityException | IllegalStateException unavailable) {
            Toast.makeText(context, "无法复制色号", Toast.LENGTH_SHORT).show();
            return;
        }
        from.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        // Newer Android releases supply their own copy preview.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, text.contains("\n") ? "已复制全部色号" : "已复制 " + text, Toast.LENGTH_SHORT).show();
        }
    }

    static void bindPair(CameraScreen ui, LinearLayout row, int preview, int photo) {
        row.removeAllViews();
        if (preview == 0 || preview == photo) return;
        row.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        row.setBackground(ui.rounded(0xff202124, 12, 0));
        for (int i = 0; i < 2; i++) {
            int color = i == 0 ? preview : photo;
            String label = i == 0 ? "取景" : "成片";
            String code = ScenePalette.hex(color);
            TextView button = ui.label(label + "  " + code, 12, CameraScreen.INK);
            button.setGravity(Gravity.CENTER);
            button.setMinHeight(ui.dp(48));
            button.setTypeface(Typeface.MONOSPACE);
            button.setTextDirection(TEXT_DIRECTION_LTR);
            button.setFocusable(true);
            button.setBackground(ui.ripple(12));
            GradientDrawable chip = ui.rounded(color, 5, 0x45ffffff);
            chip.setBounds(0, 0, ui.dp(22), ui.dp(22));
            button.setCompoundDrawables(chip, null, null, null);
            button.setCompoundDrawablePadding(ui.dp(7));
            button.setPadding(ui.dp(8), ui.dp(4), ui.dp(4), ui.dp(4));
            button.setContentDescription("复制" + label + "时的拾色值 " + code);
            button.setOnClickListener(v -> copy(v, code));
            int available = Math.min(ui.getWidth(), ui.dp(560)) - ui.dp(48);
            if ((button.getPaint().measureText(button.getText().toString()) + ui.dp(44)) * 2 > available) {
                button.setText(label + "\n" + code);
            }
            row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    /** One-tap targets remain usable even when the print itself is scaled to fit. */
    static void bindSwatches(CameraScreen ui, LinearLayout strip, TrueHuePrintCard.Samples palette,
                             IntConsumer selectReference) {
        strip.removeAllViews();
        int available = strip.getWidth() > 0 ? strip.getWidth() : Math.min(ui.getWidth(), ui.dp(560)) - ui.dp(36);
        Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
        measure.setTypeface(Typeface.MONOSPACE);
        measure.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11,
                ui.getResources().getDisplayMetrics()));
        boolean stack = available < (measure.measureText("#FFFFFF") + ui.dp(6)) * palette.colors.length;
        strip.setOrientation(stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        for (int i = 0; i < palette.colors.length; i++) {
            int color = palette.colors[i];
            boolean picked = i == palette.selected;
            String code = ScenePalette.hex(color);
            TextView tile = ui.label(code, stack ? 14 : 11, CameraScreen.INK);
            tile.setTypeface(Typeface.MONOSPACE);
            tile.setTextDirection(TEXT_DIRECTION_LTR);
            tile.setMaxLines(1);
            tile.setGravity(Gravity.CENTER);
            tile.setMinHeight(ui.dp(stack ? 48 : 60));
            GradientDrawable chip = ui.rounded(color, 4, 0x40ffffff);
            chip.setBounds(0, 0, ui.dp(38), ui.dp(picked ? 29 : 23));
            if (stack) tile.setCompoundDrawables(chip, null, null, null);
            else tile.setCompoundDrawables(null, chip, null, null);
            tile.setCompoundDrawablePadding(ui.dp(stack ? 16 : 5));
            tile.setBackground(ui.ripple(7));
            tile.setFocusable(true);
            if (selectReference == null) {
                tile.setContentDescription((picked ? "拾取的颜色，" : "") + "复制色号 " + code);
                tile.setOnClickListener(v -> copy(v, code));
            } else {
                tile.setContentDescription("以此色连拍 " + code);
                tile.setOnClickListener(v -> selectReference.accept(color));
            }
            strip.addView(tile, stack ? new LinearLayout.LayoutParams(-1, -2)
                    : new LinearLayout.LayoutParams(0, -2, 1));
        }
    }
}
