package com.truehue.camera;

import java.util.List;

/** Host-side zoom checks. Uses the SDK jar for type definitions, no camera needed. */
public final class LensSelectionCheck {
    private static CameraInput.Lens lens(String id, int mm) {
        return new CameraInput.Lens(id, id, mm, id, null, null);
    }

    private static void expect(List<CameraInput.Lens> lenses, float zoom, String active, String expected) {
        CameraInput.Lens chosen = LensCatalog.forZoom(lenses, 23, zoom, active);
        if (!expected.equals(chosen.id)) {
            throw new AssertionError(zoom + "× from " + active + ": " + chosen.id + " != " + expected);
        }
    }

    public static void main(String[] args) {
        CameraInput.Lens wide = lens("wide", 18);
        CameraInput.Lens main = lens("main", 23);
        CameraInput.Lens tele = lens("tele", 60);
        List<CameraInput.Lens> lenses = List.of(wide, main, tele);
        float stop = 60f / 23;
        expect(lenses, 0.5f, "main", "wide");
        expect(lenses, Math.nextDown(1f), "main", "wide");
        expect(lenses, 1f, "wide", "main");
        expect(lenses, Math.nextDown(stop), "tele", "main");
        expect(lenses, stop, "main", "tele");
        expect(List.of(main, lens("second", 23)), 1.5f, "second", "second");
        expect(List.of(lens("unknown", 0)), 1f, null, "unknown");
        for (int i = 783; i <= 6200; i++) {
            float zoom = i / 1000f;
            String expected = zoom < 1f ? "wide" : zoom < stop ? "main" : "tele";
            for (CameraInput.Lens from : lenses) expect(lenses, zoom, from.id, expected);
        }
        System.out.println("PASS: zoom sweep, exact lens boundaries, ties and unknown focal length");
    }
}
