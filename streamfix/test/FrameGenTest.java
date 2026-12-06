package com.chq.fix;

import java.util.Random;

/** Tests for frame generation's timing and device decisions (the GPU side needs a device). */
public class FrameGenTest {
    static int failures;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + " - " + detail);
        if (!ok) failures++;
    }

    static final long MS = 1_000_000L;

    /**
     * Plays {@code fps} video on a {@code hz} screen for 10 s, with frames handed over
     * {@code earlyMs} (minus up to 10 ms of jitter) before they're due, as the player does. Each
     * refresh draws for its display time (2 refreshes ahead), using only frames already handed
     * over. Returns {share of refreshes that had both neighbours, worst timing error in ms, whether
     * the in-between position only moved forward}.
     */
    static double[] simulate(double fps, double hz, long earlyMs, long seed) {
        Random rnd = new Random(seed);
        long interval = (long) (1e9 / fps);
        long period = (long) (1e9 / hz);
        int frames = (int) (10 * fps);
        long[] due = new long[frames];
        long[] arrive = new long[frames];
        for (int i = 0; i < frames; i++) {
            due[i] = 1_000 * MS + i * interval;
            arrive[i] = due[i] - earlyMs * MS + (long) (rnd.nextDouble() * 10 * MS);
        }
        long[] ring = new long[4];
        int[] idx = new int[2];
        int both = 0;
        int total = 0;
        double worst = 0;
        boolean forward = true;
        double lastPos = -1;
        for (long vsync = 1_200 * MS; vsync < due[frames - 1] - 200 * MS; vsync += period) {
            int n = 0;
            for (int i = 0; i < frames && arrive[i] <= vsync; i++) {
                if (n == ring.length) {
                    System.arraycopy(ring, 1, ring, 0, ring.length - 1);
                    n--;
                }
                ring[n++] = due[i];
            }
            long target = vsync + 2 * period;
            float t = FrameTiming.pick(ring, n, target, idx);
            total++;
            if (idx[1] >= 0) {
                both++;
                double shownAt = ring[idx[0]] + t * (ring[idx[1]] - ring[idx[0]]);
                worst = Math.max(worst, Math.abs(shownAt - target) / MS);
                double pos = (shownAt - due[0]) / interval;
                if (pos < lastPos - 1e-6) {
                    forward = false;
                }
                lastPos = pos;
            }
        }
        return new double[]{(double) both / total, worst, forward ? 1 : 0};
    }

    public static void main(String[] args) {
        // ---- picking frames
        long[] ts = {100, 200, 300};
        int[] idx = new int[2];
        float t = FrameTiming.pick(ts, 3, 250, idx);
        check("P1 between two frames", idx[0] == 1 && idx[1] == 2 && Math.abs(t - 0.5f) < 1e-6, idx[0] + "," + idx[1] + " t=" + t);
        t = FrameTiming.pick(ts, 3, 350, idx);
        check("P2 after the newest frame: hold it", idx[0] == 2 && idx[1] == -1 && t == 0f, idx[0] + "," + idx[1]);
        t = FrameTiming.pick(ts, 3, 50, idx);
        check("P3 before every frame: show the first", idx[0] == 0 && idx[1] == -1, idx[0] + "," + idx[1]);
        FrameTiming.pick(ts, 0, 50, idx);
        check("P4 no frames", idx[0] == -1 && idx[1] == -1, "");
        t = FrameTiming.pick(ts, 3, 200, idx);
        check("P5 exactly on a frame", idx[0] == 1 && t == 0f, "t=" + t);

        // ---- frame rate
        long[] f24 = {0, 41_708_333L, 83_416_666L, 125_125_000L};
        check("R1 24 fps measured", Math.abs(FrameTiming.typicalInterval(f24, 4) - 41_708_333L) < 2, "");
        long[] jitter = {0, 33 * MS, 66 * MS, 140 * MS, 173 * MS}; // one late frame
        check("R2 one late frame doesn't change the rate", FrameTiming.typicalInterval(jitter, 5) == 33 * MS,
                FrameTiming.typicalInterval(jitter, 5) / MS + " ms");
        check("R3 24/25/30 fps get in-between frames", FrameTiming.interpolates(41_708_333L)
                && FrameTiming.interpolates(40 * MS) && FrameTiming.interpolates(33_366_666L), "");
        check("R4 50/60 fps don't", !FrameTiming.interpolates(20 * MS) && !FrameTiming.interpolates(16_683_333L), "");

        // ---- which videos skip it
        check("F1 1080p SDR 24 fps goes through", FrameTiming.passThroughReason(1920, 1080, 23.976f, 3, false) == null, "");
        check("F2 HDR10 / HLG skip", "HDR video".equals(FrameTiming.passThroughReason(1920, 1080, 24f, 6, false))
                && "HDR video".equals(FrameTiming.passThroughReason(1280, 720, 24f, 7, false)), "");
        check("F3 4K skips", FrameTiming.passThroughReason(3840, 2160, 24f, -1, false) != null,
                FrameTiming.passThroughReason(3840, 2160, 24f, -1, false));
        check("F4 60 fps skips", FrameTiming.passThroughReason(1280, 720, 59.94f, -1, false) != null, "");
        check("F5 protected skips", FrameTiming.passThroughReason(1280, 720, 24f, -1, true) != null, "");
        check("F6 unknown size/rate goes through", FrameTiming.passThroughReason(-1, -1, -1f, -1, false) == null, "");
        check("F7 portrait 1080x1920 goes through", FrameTiming.passThroughReason(1080, 1920, 30f, -1, false) == null, "");

        // ---- GPU keeping up
        check("G1 a few misses are fine", !FrameTiming.tooSlow(10, 240), "");
        check("G2 one in five missed turns it off", FrameTiming.tooSlow(48, 240), "");
        check("G3 not judged on the first second", !FrameTiming.tooSlow(50, 60), "");

        // ---- device check -> greyed-out choices
        FrameTiming.Capability fast = FrameTiming.evaluate(60f, true, true, 1.0, 2.0, 4.0, 4.5);
        check("D1 fast GPU: both modes", fast.blend && fast.motion, "");
        FrameTiming.Capability mid = FrameTiming.evaluate(60f, true, true, 1.5, 3.0, 9.0, 7.0);
        check("D2 mid GPU: blending only", mid.blend && !mid.motion && mid.motionWhy.contains("too slow"), mid.motionWhy);
        FrameTiming.Capability slow = FrameTiming.evaluate(60f, true, true, 4.0, 11.0, 20.0, 15.0);
        check("D3 slow GPU: neither", !slow.blend && !slow.motion, slow.blendWhy);
        FrameTiming.Capability hz = FrameTiming.evaluate(30f, true, true, 1, 1, 1, 1);
        check("D4 30 Hz screen: neither", !hz.blend && !hz.motion && hz.blendWhy.contains("50/60 Hz"), hz.blendWhy);
        FrameTiming.Capability noHighp = FrameTiming.evaluate(60f, true, false, 1, 2, 4, 4);
        check("D5 no high precision: blending only", noHighp.blend && !noHighp.motion, noHighp.motionWhy);
        FrameTiming.Capability broken = FrameTiming.evaluate(60f, true, true, 1, 2, -1, -1);
        check("D6 motion shaders rejected: blending only", broken.blend && !broken.motion
                && broken.motionWhy.contains("driver"), broken.motionWhy);

        // ---- settings default and hooks without a device
        check("S1 off by default", FrameGen.mode() == FrameTiming.OFF, "");
        check("S2 normal early release when nothing runs", FrameGen.earlyUs() == 50_000, "");
        Object notSurface = new Object();
        check("S3 non-surface outputs untouched", FrameGen.output(null, notSurface) == notSurface, "");

        // ---- lookahead: does each refresh have the next real frame in hand?
        double[] r24 = simulate(23.976, 60, FrameTiming.FRAMEGEN_EARLY_US / 1000, 1);
        check("L1 24 fps on 60 Hz, 120 ms early: next frame always in hand",
                r24[0] > 0.999 && r24[2] == 1, String.format("%.1f%% of refreshes, timing error %.2f ms",
                        r24[0] * 100, r24[1]));
        double[] r30 = simulate(29.97, 60, FrameTiming.FRAMEGEN_EARLY_US / 1000, 2);
        double[] r25 = simulate(25, 50, FrameTiming.FRAMEGEN_EARLY_US / 1000, 3);
        check("L2 30 fps on 60 Hz and 25 fps on 50 Hz too", r30[0] > 0.999 && r25[0] > 0.999,
                String.format("%.1f%%, %.1f%%", r30[0] * 100, r25[0] * 100));
        double[] old = simulate(23.976, 60, FrameTiming.NORMAL_EARLY_US / 1000, 4);
        check("L3 with the old 50 ms limit it would often be missing", old[0] < 0.5,
                String.format("only %.1f%% of refreshes", old[0] * 100));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
