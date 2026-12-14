package com.truehue.camera;

import java.nio.ByteBuffer;

public final class PreviewMotionCheck {
    private static final int WIDTH = 32, HEIGHT = 24;

    private static ByteBuffer sample(int green) {
        ByteBuffer frame = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4);
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            frame.put((byte) 96).put((byte) green).put((byte) 150).put((byte) 255);
        }
        frame.rewind();
        return frame;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        PreviewMotion motion = new PreviewMotion(WIDTH, HEIGHT);
        check(!motion.changed(sample(120)), "First frame should set a reference");
        ByteBuffer noise = sample(120);
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            noise.put(4 * i + 1, (byte) (i % 2 == 0 ? 132 : 108));
        }
        noise.put(0, (byte) 250);
        check(!motion.changed(noise), "Sensor noise or one hot pixel triggered motion");
        check(noise.position() == 0, "Meter sample consumed before histogram and palette");
        check(!motion.changed(sample(123)) && !motion.changed(sample(126)), "Small drift");
        check(motion.changed(sample(129)), "Slow cumulative change missed");
        check(!motion.changed(sample(129)), "Stable frame repeated");

        ByteBuffer subject = sample(129);
        for (int y = 4; y < 10; y++) {
            for (int x = 6; x < 12; x++) subject.put(4 * (y * WIDTH + x) + 2, (byte) 80);
        }
        check(motion.changed(subject), "Moving subject in a small area missed");
        check(!motion.changed(subject), "Reference did not follow subject");
        motion.reset();
        check(!motion.changed(sample(220)), "Old lens leaked into new reference");
        System.out.println("Preview motion checks passed.");
    }
}
