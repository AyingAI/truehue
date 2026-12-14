package com.truehue.camera;

import java.util.Random;
import static com.truehue.camera.ScenePalette.PATCH;

/** Deterministic transfers and input events. No simulated timing is a device latency measurement. */
public final class LivePickerCheck {
    private static final int W = 1080, H = 1440;
    private static final long MS = 1_000_000L;

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static ScenePalette.Point point(int x, int y) {
        return new ScenePalette.Point((float)x / (W - 1), (float)y / (H - 1));
    }

    private static int rgb(int x, int y, int frame) {
        return ((17 * x + frame) & 255) << 16 | ((y + frame) & 255) << 8 | ((x ^ y ^ frame) & 255);
    }

    private static void fill(LivePicker.Tile tile, int height, int frame) {
        check(tile != null, "transfer not requested");
        for (int j = 0; j < tile.height; j++) {
            int y = height - 1 - tile.bottom - j;
            for (int i = 0; i < tile.width; i++) {
                int p = rgb(tile.left + i, y, frame);
                tile.bytes.put((byte)(p >> 16)).put((byte)(p >> 8)).put((byte)p).put((byte)255);
            }
        }
        tile.readPixels();
    }

    private static void verify(LivePicker picker, int w, int h, int x, int y, int frame) {
        for (int i = 0; i < PATCH * PATCH; i++) {
            int u = Math.min(w - 1, Math.max(0, x + i % PATCH - PATCH / 2));
            int v = Math.min(h - 1, Math.max(0, y + i / PATCH - PATCH / 2));
            if (picker.patch[i] != (0xff000000 | rgb(u, v, frame))) {
                throw new AssertionError("wrong position, edge, frame or channel at " + i);
            }
        }
    }

    private static void edges() {
        Random random = new Random(2397);
        LivePicker picker = new LivePicker();
        for (int i = 0; i < 512; i++) {
            int w = switch (i % 4) { case 0 -> 65; case 1 -> 1079; case 2 -> 1; default -> 1440; };
            int h = i % 7 == 0 ? 97 : 1920;
            int x = i % 9 < 3 ? i % 3 : i % 9 < 6 ? w - 1 : random.nextInt(w);
            x = Math.min(w - 1, x);
            int y = i % 5 == 0 ? 0 : i % 5 == 1 ? h - 1 : random.nextInt(h);
            ScenePalette.Point p = new ScenePalette.Point(x / (float)Math.max(1, w - 1), y / (float)(h - 1));
            long now = 100L * i * MS;
            check(!picker.move(p, now), "reused expired tile");
            LivePicker.Tile t = picker.begin(w, h, now, true);
            fill(t, h, i);
            check(picker.finish(t, true) == p, "lost point");
            verify(picker, w, h, x, y, i);
        }
    }

    private static void scheduling() {
        LivePicker picker = new LivePicker();
        check(!picker.active() && picker.begin(W, H, 0, true) == null, "background pickup");
        picker.move(point(500, 500), 0);
        LivePicker.Tile a = picker.begin(W, H, 0, false);
        fill(a, H, 1);
        check(picker.begin(W, H, MS, true) == null, "more than one transfer");
        ScenePalette.Point close = point(528, 510);
        picker.move(close, 2 * MS);
        check(picker.finish(a, true) == close, "missed newer in-tile target");
        verify(picker, W, H, 528, 510, 1);
        check(picker.move(point(468, 532), 3 * MS), "did not reuse valid tile");
        verify(picker, W, H, 468, 532, 1);
        check(picker.begin(W, H, 4 * MS, true) == null, "repeated transfer");
        check(!picker.move(point(533, 500), 5 * MS), "clamped outside tile");
        LivePicker.Tile b = picker.begin(W, H, 5 * MS, false);
        fill(b, H, 2);
        ScenePalette.Point last = null;
        for (int i = 0; i < 100; i++) {
            last = point(740 + i, 1200 - i);
            picker.move(last, 6 * MS);
            check(!picker.needsRead(), "backlog during rapid drag");
        }
        check(picker.finish(b, true) == null && picker.needsRead(), "outdated frame published");
        LivePicker.Tile c = picker.begin(W, H, 7 * MS, false);
        fill(c, H, 3);
        check(picker.finish(c, true) == last, "missed last UP during transfer");
        verify(picker, W, H, 839, 1101, 3);
        check(picker.begin(W, H, 38 * MS, false) == null, "duplicated camera frame");
        LivePicker.Tile d = picker.begin(W, H, 38 * MS, true);
        fill(d, H, 4);
        check(picker.finish(d, true) == last, "no moving update");
        LivePicker.Tile e = picker.begin(W, H, 200 * MS, true);
        fill(e, H, 5);
        picker.finish(e, true);
        check(picker.begin(W, H, 233 * MS, true) == null, "idle should reduce work");
        LivePicker.Tile f = picker.begin(W, H, 261 * MS, true);
        fill(f, H, 6);
        picker.move(null, 262 * MS);
        check(!picker.move(last, 263 * MS), "reused previous session");
        check(picker.finish(f, true) == null && picker.needsRead(), "reopened stale sample");
        LivePicker.Tile g = picker.begin(W, H, 264 * MS, false);
        check(picker.finish(g, false) == null && picker.needsRead(), "accepted stale GL generation");
        picker.move(null, 265 * MS);
        check(!picker.needsRead() && !picker.active(), "work after exit");
    }

    private static void drag() {
        LivePicker picker = new LivePicker();
        int hits = 0, reads = 0;
        for (int i = 0; i < 600; i++) {
            long now = i * 1_000_000_000L / 120;
            int x = 300 + Math.abs(i % 240 - 120) * 3;
            int y = 560 + i % 13;
            ScenePalette.Point p = point(x, y);
            if (picker.move(p, now)) hits++;
            LivePicker.Tile tile = picker.begin(W, H, now, i % 4 == 0);
            if (tile != null) {
                fill(tile, H, ++reads);
                check(picker.finish(tile, true) == p, "out of order");
            }
            verify(picker, W, H, x, y, reads);
        }
        check(hits > 540 && reads <= 151, "excessive readback");
        System.out.println("Synthetic fine drag, 120 input/s, 30 camera frames/s, immediate transfers: "
                + hits + "/600 cache hits, " + reads + " transfers");
    }

    private static void delayedTransfers() {
        // A 120 Hz gesture travelling 24 px per event. Each transfer takes
        // two additional input events. At reversal the latest position wins.
        LivePicker picker = new LivePicker();
        LivePicker.Tile inFlight = null;
        int delivered = 0, reads = 0, due = 0, lastDraw = 0, gap = 0, x = 0;
        ScenePalette.Point p = null, shown = null;
        for (int i = 0; i < 252; i++) {
            long now = i * 1_000_000_000L / 120;
            if (i < 240) {
                x = 60 + Math.abs(i % 80 - 40) * 24;
                p = point(x, 640);
                if (picker.move(p, now)) shown = p;
            }
            if (inFlight != null && i == due) {
                fill(inFlight, H, reads);
                ScenePalette.Point result = picker.finish(inFlight, true);
                inFlight = null;
                if (result != null) {
                    check(result == p, "published an intermediate position");
                    verify(picker, W, H, x, 640, reads);
                    shown = result;
                }
            }
            LivePicker.Tile t = picker.begin(W, H, now, i % 4 == 0);
            if (t != null) {
                check(inFlight == null, "two pending transfers");
                reads++;
                inFlight = t;
                due = i + 2;
            }
            if (shown == p && i < 240) {
                delivered++;
                gap = Math.max(gap, i - lastDraw);
                lastDraw = i;
            }
        }
        check(shown == p, "release lost");
        System.out.println("Synthetic fast drag, two-event transfer lag: " + delivered
                + "/240 positions ready within their input tick, longest gap " + gap + " ticks");
        check(gap <= 9 && lastDraw >= 230, "starved while moving");
    }

    private static void colorChange() {
        LivePicker picker = new LivePicker();
        ScenePalette.Point p = point(667, 440);
        picker.move(p, 0);
        for (int i = 0; i < 3; i++) {
            long now = (i == 0 ? 0 : i == 1 ? 300 : 333) * MS;
            LivePicker.Tile t = picker.begin(W, H, now, true);
            fill(t, H, i * 74);
            check(picker.finish(t, true) == p, "lost update with stationary finger");
            int[] spot = new int[25];
            for (int y = 0; y < 5; y++) for (int x = 0; x < 5; x++) {
                spot[y * 5 + x] = rgb(665 + x, 438 + y, i * 74);
            }
            check(ScenePalette.patchColor(picker.patch) == ScenePalette.average(spot), "HEX blended across frames");
        }
        LivePicker.Tile rejected = picker.begin(W, H, 367 * MS, true);
        check(picker.reject(rejected), "read failure missed");
        picker.move(null, 368 * MS);
        check(!picker.needsRead(), "blocked after failed read");
    }

    public static void main(String[] args) {
        edges();
        scheduling();
        drag();
        delayedTransfers();
        colorChange();
        System.out.println("PASS: exact tile pixels, edges, last touch, burst coalescing, session and idle handling");
    }
}
