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

    /** A Surface object without running its constructor, which needs Android's native code. */
    static android.view.Surface blankSurface() {
        try {
            java.lang.reflect.Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object unsafe = f.get(null);
            return (android.view.Surface) unsafe.getClass().getMethod("allocateInstance", Class.class)
                    .invoke(unsafe, android.view.Surface.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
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
        FrameTiming.Capability fast = FrameTiming.evaluate(60f, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("D1 fast GPU: both modes, full motion", fast.blend && fast.motion && !fast.motionLight, "");
        FrameTiming.Capability mid = FrameTiming.evaluate(60f, true, true, 1.5, 3.0, 9.0, 7.0, 4.0, 4.0);
        check("D2 mid GPU: motion in its light version", mid.blend && mid.motion && mid.motionLight, mid.motionWhy);
        FrameTiming.Capability lower = FrameTiming.evaluate(60f, true, true, 1.5, 3.0, 9.0, 7.0, 6.0, 8.0);
        check("D3 lower GPU: blending only, try-anyway uses light", lower.blend && !lower.motion && lower.motionLight
                && lower.motionWhy.contains("too slow"), lower.motionWhy);
        FrameTiming.Capability slow = FrameTiming.evaluate(60f, true, true, 4.0, 11.0, 20.0, 15.0, 12.0, 11.0);
        check("D4 slow GPU: neither", !slow.blend && !slow.motion, slow.blendWhy);
        FrameTiming.Capability hz = FrameTiming.evaluate(30f, true, true, 1, 1, 1, 1, 1, 1);
        check("D5 30 Hz screen: neither", !hz.blend && !hz.motion && hz.blendWhy.contains("50/60 Hz"), hz.blendWhy);
        FrameTiming.Capability noHighp = FrameTiming.evaluate(60f, true, false, 1, 2, 4, 4, 2, 2);
        check("D6 no high precision: blending only, try-anyway uses light", noHighp.blend && !noHighp.motion
                && noHighp.motionLight, noHighp.motionWhy);
        FrameTiming.Capability broken = FrameTiming.evaluate(60f, true, true, 1, 2, -1, -1, -1, -1);
        check("D7 motion shaders rejected: blending only", broken.blend && !broken.motion
                && broken.motionWhy.contains("driver"), broken.motionWhy);
        FrameTiming.Capability onlyLight = FrameTiming.evaluate(60f, true, true, 1, 2, -1, -1, 2, 2);
        check("D8 driver takes only the light shaders: light motion", onlyLight.motion && onlyLight.motionLight, "");
        check("D9 working (light) counts as working", FrameTiming.isWorking("working (light)")
                && FrameTiming.overlayText(60, 24, 0, FrameTiming.MOTION, "working (light)", 0f).startsWith("60 fps (video 24"),
                "");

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


        // ---- FPS overlay
        check("O1 frame rate from counts", FrameTiming.rate(24, 1_000_000_000L) == 24
                && FrameTiming.rate(61, 1_016_700_000L) == 60 && FrameTiming.rate(0, 1_000_000_000L) == 0
                && FrameTiming.rate(10, 0) == 0, "");
        String working = FrameTiming.overlayText(60, 24, 0, FrameTiming.MOTION, "working", 0f);
        check("O2 working: screen and video rates", working.equals(
                "60 fps (video 24 fps)\nFrame generation: motion interpolation \u00b7 working"), working);
        String off = FrameTiming.overlayText(0, 24, 0, FrameTiming.OFF, null, 0f);
        check("O3 setting off", off.equals("24 fps\nFrame generation: off"), off);
        String hdr = FrameTiming.overlayText(0, 24, 0, FrameTiming.BLEND, "not used: HDR video", 0f);
        check("O4 skipped video shows why, and the video's own rate",
                hdr.equals("24 fps\nFrame generation: frame blending \u00b7 not used: HDR video"), hdr);
        String stopped = FrameTiming.overlayText(0, 30, 7, FrameTiming.MOTION, "stopped: the GPU couldn't keep up", 0f);
        check("O5 dropped frames listed only when there are some", stopped.endsWith("\nDropped frames: 7")
                && !working.contains("Dropped"), stopped);
        check("O6 status before anything is known", FrameTiming.overlayText(0, 0, 0, FrameTiming.BLEND, null, 0f)
                .endsWith("frame blending \u00b7 starting"), "");
        Object player = new Object();
        android.view.Surface surface = blankSurface();
        FpsOverlay.track(player, surface, FrameTiming.MOTION);
        boolean starting = "starting".equals(FpsOverlay.state);
        FpsOverlay.report(player, "working");
        FpsOverlay.report(new Object(), "not used: HDR video"); // another player
        boolean kept = "working".equals(FpsOverlay.state);
        FpsOverlay.report(player, "not used: HDR video");
        FpsOverlay.track(player, surface, FrameTiming.MOTION); // surface handed back after skipping
        boolean reason = "not used: HDR video".equals(FpsOverlay.state);
        FpsOverlay.untrack(new Object());
        boolean stillShown = FpsOverlay.player == player;
        FpsOverlay.untrack(player);
        check("O7 overlay status follows this video only", starting && kept && reason && stillShown
                && FpsOverlay.player == null && FpsOverlay.surface == null,
                starting + " " + kept + " " + reason + " " + stillShown);
        check("O8 Show FPS off by default", !FrameGen.showFps(), "");
        String display = FrameTiming.overlayText(0, 24, 0, FrameTiming.OFF, null, 23.976f);
        check("O9 display refresh rate shown", display.equals("24 fps\nFrame generation: off\nDisplay: 23.976 Hz")
                && FrameTiming.hz(60f).equals("60") && FrameTiming.hz(59.94f).equals("59.94"), display);

        // ---- match frame rate (display mode for the video)
        float[] tv = {60f, 50f, 24f, 23.976f, 59.94f, 30f, 25f, 60f};
        int[] w = {3840, 3840, 3840, 3840, 3840, 3840, 3840, 1920};
        int[] h = {2160, 2160, 2160, 2160, 2160, 2160, 2160, 1080};
        check("M1 23.976 fps film -> 23.976 Hz", FrameTiming.pickDisplayMode(23.976f, tv, w, h, 0) == 3, "");
        check("M2 24 fps -> 24 Hz", FrameTiming.pickDisplayMode(24f, tv, w, h, 0) == 2, "");
        check("M3 25 fps -> 50 Hz, not 25", FrameTiming.pickDisplayMode(25f, tv, w, h, 0) == 1,
                "" + FrameTiming.pickDisplayMode(25f, tv, w, h, 0));
        check("M4 29.97 fps -> 59.94 Hz", FrameTiming.pickDisplayMode(29.97f, tv, w, h, 0) == 4, "");
        check("M5 30 / 60 fps already fit 60 Hz: no switch", FrameTiming.pickDisplayMode(30f, tv, w, h, 0) == 0
                && FrameTiming.pickDisplayMode(60f, tv, w, h, 0) == 0, "");
        float[] basic = {60f, 50f, 24f};
        int[] bw = {1920, 1920, 1920};
        int[] bh = {1080, 1080, 1080};
        check("M6 23.976 fps without a 23.976 Hz mode -> 24 Hz", FrameTiming.pickDisplayMode(23.976f, basic, bw, bh, 0) == 2, "");
        check("M7 nothing fits 23.976 fps on a 50/60 Hz-only TV: left alone",
                FrameTiming.pickDisplayMode(23.976f, new float[]{60f, 50f}, new int[]{1920, 1920}, new int[]{1080, 1080}, 0) == -1, "");
        check("M8 resolution never changes", FrameTiming.pickDisplayMode(24f, tv, w, h, 7) == -1
                && FrameTiming.pickDisplayMode(25f, tv, w, h, 7) == -1, "1080p mode list has only 60 Hz");
        check("M9 unknown frame rate: left alone", FrameTiming.pickDisplayMode(-1f, tv, w, h, 0) == -1
                && FrameTiming.pickDisplayMode(0f, tv, w, h, 0) == -1, "");
        check("M10 off by default", !FrameGen.matchFrameRate(), "");

        // ---- 90 fps frame blending
        int b90 = FrameTiming.BLEND90;
        check("N1 at 90 Hz, 24/30/50/60 fps get in-between frames", FrameTiming.interpolates(41_708_333L, b90)
                && FrameTiming.interpolates(33_366_666L, b90) && FrameTiming.interpolates(20 * MS, b90)
                && FrameTiming.interpolates(16_683_333L, b90) && FrameTiming.interpolates(16_666_667L, b90), "");
        check("N2 at 90 Hz, 90/120 fps don't", !FrameTiming.interpolates(11_111_111L, b90)
                && !FrameTiming.interpolates(8_333_333L, b90), "");
        check("N3 other modes unchanged", !FrameTiming.interpolates(16_683_333L, FrameTiming.BLEND)
                && !FrameTiming.interpolates(20 * MS, FrameTiming.MOTION), "");
        check("N4 60 fps video goes through 90 fps blending, 90 fps and HDR/4K don't",
                FrameTiming.passThroughReason(1920, 1080, 59.94f, -1, false, b90) == null
                        && FrameTiming.passThroughReason(1920, 1080, 60f, -1, false, b90) == null
                        && FrameTiming.passThroughReason(1920, 1080, 90f, -1, false, b90) != null
                        && "HDR video".equals(FrameTiming.passThroughReason(1920, 1080, 24f, 6, false, b90))
                        && FrameTiming.passThroughReason(3840, 2160, 24f, -1, false, b90) != null, "");
        float[] modes90 = {60f, 90f, 120f, 90f, 89.91f};
        int[] w90 = {1920, 1920, 1920, 3840, 3840};
        int[] h90 = {1080, 1080, 1080, 2160, 2160};
        check("N5 picks the 90 Hz mode at the current resolution", FrameTiming.pick90Mode(modes90, w90, h90, 0) == 1, "");
        check("N6 4K: the 4K 90 Hz mode, exact 90 over 89.91", FrameTiming.pick90Mode(modes90, w90, h90, 4) == 3,
                "" + FrameTiming.pick90Mode(modes90, w90, h90, 4));
        check("N7 no 90 Hz mode (60/120 only), or unknown current mode: -1",
                FrameTiming.pick90Mode(new float[]{60f, 120f}, new int[]{1920, 1920}, new int[]{1080, 1080}, 0) == -1
                        && FrameTiming.pick90Mode(modes90, w90, h90, -1) == -1, "");
        FrameTiming.Capability c90 = FrameTiming.evaluate(90f, true, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("N8 fast GPU with a 90 Hz mode: 90 fps blending offered", c90.blend90 && c90.blend90Why == null
                && c90.blend && c90.motion, c90.blend90Why);
        FrameTiming.Capability no90 = FrameTiming.evaluate(60f, false, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("N9 no 90 Hz mode: advised against, says why", !no90.blend90 && no90.blend90Why.contains("90 Hz")
                && no90.blend, no90.blend90Why);
        // blending: 30*1.5 + 60*7 = 465 ms/s fits; at 90 fps: 30*1.5 + 90*7 = 675 ms/s does not
        FrameTiming.Capability tight = FrameTiming.evaluate(90f, true, true, true, 1.5, 7.0, 9, 9, 9, 9);
        check("N10 GPU fits 60 but not 90 blended frames a second", tight.blend && !tight.blend90
                && tight.blend90Why.contains("too slow"), tight.blend90Why);
        FrameTiming.Capability legacy = FrameTiming.evaluate(60f, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("N11 old evaluate: no 90 Hz assumed", !legacy.blend90 && legacy.blend, legacy.blend90Why);
        String ov90 = FrameTiming.overlayText(90, 24, 0, b90, "working", 90f);
        check("N12 overlay names 90 fps blending and shows 90 Hz", ov90.startsWith("90 fps (video 24 fps)")
                && ov90.contains("frame blending (90 fps)") && ov90.contains("Display: 90 Hz"), ov90);
        check("N13 settings label", "Frame blending at 90 fps".equals(FrameGen.label(b90)), FrameGen.label(b90));

        // ---- 120 fps frame blending
        int b120 = FrameTiming.BLEND120;
        check("T1 at 120 Hz, 24/30/50/60 fps get in-between frames, 120 fps doesn't",
                FrameTiming.interpolates(41_708_333L, b120) && FrameTiming.interpolates(33_366_666L, b120)
                        && FrameTiming.interpolates(20 * MS, b120) && FrameTiming.interpolates(16_683_333L, b120)
                        && !FrameTiming.interpolates(8_333_333L, b120), "");
        check("T2 60 fps video goes through 120 fps blending; 120 fps, HDR and 4K don't",
                FrameTiming.passThroughReason(1920, 1080, 60f, -1, false, b120) == null
                        && FrameTiming.passThroughReason(1920, 1080, 120f, -1, false, b120) != null
                        && "HDR video".equals(FrameTiming.passThroughReason(1920, 1080, 24f, 7, false, b120))
                        && FrameTiming.passThroughReason(3840, 2160, 24f, -1, false, b120) != null, "");
        check("T3 target refresh rates", FrameTiming.targetHz(b120) == 120 && FrameTiming.targetHz(FrameTiming.BLEND90) == 90
                && FrameTiming.targetHz(FrameTiming.BLEND) == 0 && FrameTiming.targetHz(FrameTiming.MOTION) == 0
                && FrameTiming.targetHz(FrameTiming.OFF) == 0, "");
        float[] tv120 = {60f, 120f, 119.88f, 60f, 120f, 100f};
        int[] w120 = {1920, 1920, 1920, 3840, 3840, 1920};
        int[] h120 = {1080, 1080, 1080, 2160, 2160, 1080};
        check("T4 picks 120 Hz at the current resolution, exact 120 over 119.88",
                FrameTiming.pickRateMode(120, tv120, w120, h120, 0) == 1, "" + FrameTiming.pickRateMode(120, tv120, w120, h120, 0));
        check("T5 4K: the 4K 120 Hz mode", FrameTiming.pickRateMode(120, tv120, w120, h120, 3) == 4, "");
        check("T6 119.88 Hz counts when it's the only one",
                FrameTiming.pickRateMode(120, new float[]{60f, 119.88f}, new int[]{1920, 1920}, new int[]{1080, 1080}, 0) == 1, "");
        check("T7 a 60/100 Hz TV has no 120 Hz mode, and a 120 Hz TV no 90 Hz one",
                FrameTiming.pickRateMode(120, new float[]{60f, 100f}, new int[]{1920, 1920}, new int[]{1080, 1080}, 0) == -1
                        && FrameTiming.pickRateMode(90, tv120, w120, h120, 0) == -1, "");
        FrameTiming.Capability c120 = FrameTiming.evaluate(120f, false, true, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("T8 fast GPU on a 60/120 Hz TV: 120 offered, 90 not", c120.blend120 && c120.blend120Why == null
                && !c120.blend90 && c120.blend90Why.contains("90 Hz"), c120.blend120Why);
        // at 120 fps: 30*1.5 + 120*5 = 645 ms/s fits; 30*1.5 + 120*5.5 = 705 does not (90 fps: 540, fits)
        FrameTiming.Capability fits = FrameTiming.evaluate(120f, true, true, true, true, 1.5, 5.0, 9, 9, 9, 9);
        FrameTiming.Capability slow120 = FrameTiming.evaluate(120f, true, true, true, true, 1.5, 5.5, 9, 9, 9, 9);
        check("T9 GPU budget at 120 blended frames a second", fits.blend120 && !slow120.blend120
                && slow120.blend90 && slow120.blend120Why.contains("too slow"), slow120.blend120Why);
        FrameTiming.Capability no120 = FrameTiming.evaluate(60f, true, false, true, true, 1.0, 2.0, 4.0, 4.5, 2.0, 2.5);
        check("T10 no 120 Hz mode: advised against, says why", !no120.blend120 && no120.blend120Why.contains("120 Hz")
                && no120.blend90, no120.blend120Why);
        String ov120 = FrameTiming.overlayText(120, 24, 0, b120, "working", 120f);
        check("T11 overlay names 120 fps blending", ov120.startsWith("120 fps (video 24 fps)")
                && ov120.contains("frame blending (120 fps)") && ov120.contains("Display: 120 Hz"), ov120);
        check("T12 settings label", "Frame blending at 120 fps".equals(FrameGen.label(b120)), FrameGen.label(b120));
        check("T13 capability lookups by mode", c120.recommends(b120) && !c120.recommends(FrameTiming.BLEND90)
                && c120.whyNot(FrameTiming.BLEND90).contains("90 Hz"), "");

        // ---- playback focus
        check("P1 on by default", FrameGen.playbackFocus(), "");
        check("P2 far buffer: one connection only while generating frames with focus on",
                PlaybackFocus.farConnections(3, true, true) == 1 && PlaybackFocus.farConnections(3, true, false) == 3
                        && PlaybackFocus.farConnections(3, false, true) == 3 && PlaybackFocus.farConnections(2, false, false) == 2,
                "");
        check("P3 frame generation thread at display priority with focus on",
                PlaybackFocus.pipelinePriority(true) == -8 && PlaybackFocus.pipelinePriority(false) == 0, "");
        check("P4 no video playing: source checks run", !PlaybackFocus.holdChecks(), "");
        check("P5 missed refreshes as a percentage", FrameTiming.missedPercent(3, 60) == 5
                && FrameTiming.missedPercent(0, 90) == 0 && FrameTiming.missedPercent(5, 0) == -1
                && FrameTiming.missedPercent(200, 60) == 100, "");
        String ovMiss = FrameTiming.overlayText(60, 24, 0, FrameTiming.BLEND, "working", 60f, 5);
        String ovMissOff = FrameTiming.overlayText(0, 24, 0, FrameTiming.BLEND, "not used: HDR video", 60f, 5);
        check("P6 FPS box shows missed refreshes only while working", ovMiss.contains("\nMissed refreshes: 5%")
                && !ovMissOff.contains("Missed")
                && !FrameTiming.overlayText(60, 24, 0, FrameTiming.BLEND, "working", 60f, -1).contains("Missed"), ovMiss);

        // ---- interface fixed to the built-in Netflix-style layout
        check("L1 every saved skin choice becomes C-flix", "cflix".equals(Look.skinId(null))
                && "cflix".equals(Look.skinId("classic")) && "cflix".equals(Look.skinId("arctic_zephyr"))
                && "cflix".equals(Look.skinId("my-custom-skin")), "");
        check("L2 installed skins are never loaded or listed", Look.installedSkin(null, "cflix") == null
                && Look.installedSkins(null).isEmpty(), "");

        // ---- Netflix-style touches
        long grey = 0xFF2F2F2FL << 32, white = 0xFFFFFFFFL << 32;
        check("L3 other buttons keep their colours", Look.buttonFill(grey, "Download") == grey
                && Look.buttonInk(white, "Download") == white && Look.buttonFill(grey, null) == grey, "");
        Look.PRIMARY.add("Watch");
        check("L4 the Watch button is white with black text", Look.buttonFill(grey, "Watch") == 0xFFFFFFFF00000000L
                && Look.buttonInk(white, "Watch") == 0xFF00000000000000L, "");
        nc.j m = Look.cflixMetrics(new nc.j(40f, 40f, 130f, 195f, 346f, 220f, 124f, 280f, 220f, 92f, 138f));
        check("L5 C-flix landscape cards 156x88, other sizes unchanged", m.f == 156f && m.g == 88f && m.a == 40f
                && m.c == 130f && m.e == 346f && m.h == 280f && m.i == 220f && m.k == 138f, "");

        // ---- update check points at this fork
        check("U1 version.json and APK come from the fork's repository",
                Update.versionUrl().equals("https://raw.githubusercontent.com/smdc19812011/cinema-hq-hyperedition/main/streamfix/version.json")
                        && Update.apkUrl().endsWith("/streamfix/CinemaHQ-v9.1-streamfix.apk")
                        && !Update.versionUrl().contains("cinemahq.app"), Update.versionUrl());
        String vj = "";
        try {
            vj = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                    System.getProperty("versionJson", "../version.json"))), "UTF-8");
        } catch (Exception e) {
            vj = e.toString();
        }
        java.util.regex.Matcher vm = java.util.regex.Pattern.compile("\"Version\"\\s*:\\s*(\\d+)").matcher(vj);
        check("U2 version.json's Version equals this build's (no false update prompt)",
                vm.find() && Integer.parseInt(vm.group(1)) == Update.installed() && vj.contains("\"Changelog\""), vj);
        check("U3 newer than the original v9.1 (901)", Update.installed() > 901, "" + Update.installed());

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
