package com.truehue.camera;

import java.util.Arrays;
import java.util.Random;

/** JVM regressions for the picker. No device or camera access required. */
public final class ScenePaletteCheck {
    private static void check(boolean condition, String title) {
        if (!condition) throw new AssertionError(title);
    }

    private static void at(ScenePalette.Point p, float x, float y) {
        check(Math.abs(p.x - x) < .00002f && Math.abs(p.y - y) < .00002f, "wrong sampled coordinate");
    }

    public static void main(String[] args) {
        check("#000000".equals(ScenePalette.hex(0xff000000)), "black");
        check("#FFFFFF".equals(ScenePalette.hex(0xffffffff)), "white");
        check("#000A4B".equals(ScenePalette.hex(0x12000a4b)), "RGB order, zero padding, no alpha");
        check("#A10BC9\n#123456\n#000000\n#FFFFFF\n#0033FF".equals(
                ScenePalette.hexLines(new int[]{0xffa10bc9, 0xff123456, 0xff000000, 0xffffffff, 0xff0033ff})),
                "clipboard order or separators");
        ScenePalette.Point point = new ScenePalette.Point(.18f, .69f);
        at(point.rotated(90), .31f, .18f);
        at(point.rotated(180), .82f, .31f);
        at(point.rotated(270), .69f, .82f);
        at(point.rotated(360), .18f, .69f);
        at(new ScenePalette.Point(-1f, 2f), 0, 1);
        check(ScenePalette.Point.unpack(-1) == null, "unpicked photo");
        for (float x : new float[]{0, .345f, 1}) {
            for (float y : new float[]{0, .977f, 1}) {
                ScenePalette.Point sample = new ScenePalette.Point(x, y);
                at(ScenePalette.Point.unpack(sample.pack()), x, y);
                check(ScenePalette.Point.previewColor(sample.pack()) == 0, "legacy record");
                check(ScenePalette.Point.previewColor(-1) == 0, "absent record");
                for (int color : new int[]{0, 0xff000000, 0xff000001, 0xff471cbb, 0xffffffff}) {
                    long record = sample.pack(color);
                    at(ScenePalette.Point.unpack(record), x, y);
                    check(ScenePalette.Point.previewColor(record) == color, "shutter colour lost");
                }
            }
        }
        int[] swatches = {0xff092330, 0xff366b72, 0xff96ad78, 0xffed751d, 0xffefe7d8};
        int[] image = new int[768];
        Arrays.fill(image, 0xffa0a0a0);
        check(ScenePalette.match(image, 0, 3) == 0, "no reference");
        int target = 0xffed751d;
        check(ScenePalette.match(image, target, 3) == 0, "neutral scene falsely matched");
        image[2] = target;
        check(ScenePalette.match(image, target, 3) == 0, "a single hot pixel triggered the badge");
        image[2] = image[18] = 0xffe8731b;
        image[24] = 0xffed751e;
        int[] unchanged = image.clone();
        check(ScenePalette.match(image, target, 3) == image[24], "invented match or picked wrong pixel");
        check(Arrays.equals(unchanged, image), "reference changed real scene pixels");
        check(ScenePalette.match(image, 0xff0067ff, 3) == 0, "colour leaked between two series");
        Arrays.fill(image, 0xff000000);
        check(ScenePalette.match(image, 0xff000000, 3) == 0xff000000, "black reference disappeared");
        Arrays.fill(image, 0xffa0a0a0);
        int[] solid = ScenePalette.extract(image);
        for (int p : solid) check(p == image[0], "neutral scene was tinted");
        for (int i = 0; i < image.length; i++) image[i] = swatches[i % 5];
        int[] result = ScenePalette.extract(image);
        for (int p : swatches) check(result[ScenePalette.nearest(result, p)] == p, "missing colour");
        check(ScenePalette.average(new int[]{0xff001020, 0xff102030}) == 0xff081828, "patch average");
        Random random = new Random(42);
        for (int frame = 0; frame < 128; frame++) {
            for (int i = 0; i < image.length; i++) image[i] = 0xff000000 | random.nextInt(1 << 24);
            result = ScenePalette.extract(image);
            check(Arrays.equals(result, ScenePalette.extract(image)), "unstable palette");
            Arrays.sort(image);
            for (int p : result) check(Arrays.binarySearch(image, p) >= 0, "invented colour");
        }
        System.out.println("PASS: colour fidelity, reference matching, picking, angle mapping, persistence and stability");
    }
}
