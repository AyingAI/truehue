package com.truehue.camera;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/**
 * The UI owns the last completed tile. GL can fill one spare without blocking
 * input. Moves replace a single target rather than queueing up GPU transfers.
 * No GL work or View callbacks run under this lock.
 */
final class LivePicker {
    private static final int PATCH = ScenePalette.PATCH;
    private static final int RADIUS = PATCH / 2;
    // 32 pixels of travel on each side of the glass without another readback.
    static final int SIDE = PATCH + 64;
    private static final long TRACK_NS = 30_000_000L;
    private static final long REST_NS = 60_000_000L;
    private static final long ACTIVE_NS = 180_000_000L;

    static final class Tile {
        // GL_RGBA bytes interpreted as RRGGBBAA on every CPU.
        final ByteBuffer bytes = ByteBuffer.allocateDirect(SIDE * SIDE * 4).order(ByteOrder.BIG_ENDIAN);
        private final IntBuffer words = bytes.asIntBuffer();
        private final int[] rgba = new int[SIDE * SIDE];
        int left, bottom, width, height;
        private int viewWidth, viewHeight, top;
        private long started;
        private int session;

        void prepare(int w, int h, ScenePalette.Point p, float dx, float dy, long now, int session) {
            viewWidth = w;
            viewHeight = h;
            width = Math.min(w, SIDE);
            height = Math.min(h, SIDE);
            // During a stroke, keep more of the spare pixels ahead of the
            // finger. The whole current patch must still fit on either axis.
            int aheadX = Math.max(-24, Math.min(24, Math.round(dx * (w - 1))));
            int aheadY = Math.max(-24, Math.min(24, Math.round(dy * (h - 1))));
            left = clamp(Math.round(p.x * (w - 1)) - width / 2 + aheadX, w - width);
            top = clamp(Math.round(p.y * (h - 1)) - height / 2 + aheadY, h - height);
            bottom = h - height - top;
            started = now;
            this.session = session;
            bytes.clear();
        }

        // A single bulk direct-buffer transfer on the GL thread.
        void readPixels() {
            words.rewind();
            words.get(rgba, 0, width * height);
        }

        // Clamp only at real image edges. Never stretch a missing neighbour
        // from an old tile into a fabricated colour at the new position.
        boolean extract(ScenePalette.Point p, int[] dest) {
            int x = Math.round(p.x * (viewWidth - 1)), y = Math.round(p.y * (viewHeight - 1));
            if (Math.max(0, x - RADIUS) < left || Math.min(viewWidth - 1, x + RADIUS) >= left + width
                    || Math.max(0, y - RADIUS) < top || Math.min(viewHeight - 1, y + RADIUS) >= top + height) {
                return false;
            }
            int i = 0;
            for (int j = y - RADIUS; j <= y + RADIUS; j++) {
                int row = (height - 1 - (clamp(j, viewHeight - 1) - top)) * width - left;
                for (int k = x - RADIUS; k <= x + RADIUS; k++) {
                    dest[i++] = 0xff000000 | (rgba[row + clamp(k, viewWidth - 1)] >>> 8);
                }
            }
            return true;
        }

        private static int clamp(int n, int max) {
            return Math.max(0, Math.min(n, max));
        }
    }

    final int[] patch = new int[PATCH * PATCH]; // UI only
    private Tile current = new Tile(), spare = new Tile();
    private ScenePalette.Point target;
    private boolean pending, valid, needsPoint;
    private long lastMove, lastChange;
    private float dx, dy;
    private int session, lastColor;

    synchronized boolean active() { return target != null; }

    /** True when the exact new patch is already available on the UI thread. */
    synchronized boolean move(ScenePalette.Point point, long now) {
        boolean stroke = point != null && target != null && now - lastMove < REST_NS;
        dx = stroke ? point.x - target.x : 0;
        dy = stroke ? point.y - target.y : 0;
        target = point;
        if (point == null) {
            session++;
            lastColor = 0;
            valid = needsPoint = false;
            return false;
        }
        lastMove = now;
        needsPoint = !valid || now - current.started >= REST_NS || !current.extract(point, patch);
        return !needsPoint;
    }

    /** GL thread. Moving outside the cached region always bypasses the idle clock. */
    synchronized Tile begin(int width, int height, long now, boolean newFrame) {
        if (target == null || pending || width <= 0 || height <= 0) return null;
        boolean tracking = now - Math.max(lastMove, lastChange) < ACTIVE_NS;
        long interval = tracking ? TRACK_NS : REST_NS;
        if (!needsPoint && valid && current.viewWidth == width && current.viewHeight == height
                && (!newFrame || now - current.started < interval)) return null;
        boolean recent = now - lastMove < REST_NS;
        spare.prepare(width, height, target, recent ? dx : 0, recent ? dy : 0, now, session);
        pending = true;
        return spare;
    }

    /** UI thread. Retarget to the latest finger position, including the last UP. */
    synchronized ScenePalette.Point finish(Tile ready, boolean usable) {
        if (!pending || ready != spare) throw new IllegalStateException("Unexpected pickup tile");
        pending = false;
        if (!usable || target == null || ready.session != session) return null;
        spare = current;
        current = ready;
        valid = true;
        needsPoint = !current.extract(target, patch);
        if (needsPoint) return null;
        // Moving the phone with a stationary finger should feel live, too.
        // Detect change to adjust cadence only. Never smooth the actual HEX.
        int color = ScenePalette.patchColor(patch);
        if (lastColor != 0 && ScenePalette.distance(lastColor, color) > 144) lastChange = current.started;
        lastColor = color;
        return target;
    }

    synchronized boolean reject(Tile tile) {
        boolean currentSession = target != null && tile.session == session;
        finish(tile, false);
        return currentSession;
    }

    synchronized boolean needsRead() { return target != null && needsPoint && !pending; }
}
