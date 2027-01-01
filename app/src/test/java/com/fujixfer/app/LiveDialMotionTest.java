package com.fujixfer.app;

/** Standalone checks for the live dial, independent of device density or a paired camera. */
public final class LiveDialMotionTest {
    private static void expect(float actual, float expected) {
        if (Math.abs(actual - expected) > 0.001f) throw new AssertionError(actual + " != " + expected);
    }

    public static void main(String[] args) {
        for (float pitch : new float[]{68f, 127.5f, 204f}) {
            for (int last : new int[]{0, 12, 27, 68}) {
                for (int i = 0; i <= last; i++) {
                    expect(LiveDialMotion.offset(i, i, pitch), 0f);
                    expect(LiveDialMotion.target(i, 0, pitch, last), i);
                }
            }
            float moving = LiveDialMotion.drag(34, -0.75f * pitch, pitch, 68);
            expect(LiveDialMotion.offset(34, moving, pitch), -0.75f * pitch);
            expect(LiveDialMotion.target(moving, 2 * pitch, pitch, 68), 35);
            expect(LiveDialMotion.target(34, -20 * pitch, pitch, 68), 36);
            expect(LiveDialMotion.target(34, 100 * pitch, pitch, 68), 26);
            expect(LiveDialMotion.target(67, -100 * pitch, pitch, 68), 68);
            expect(LiveDialMotion.drag(0, pitch, pitch, 12), 0);
            expect(LiveDialMotion.drag(12, -pitch, pitch, 12), 12);
        }
        System.out.println("Live dial centering, drag, inertia and bounds passed");
    }
}
