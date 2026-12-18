package com.chq.fix;

import java.util.Arrays;

/** Frame generation decisions that don't touch the GPU, kept separate so they can be tested on a desktop JVM. */
final class FrameTiming {
    static final int OFF = 0;
    static final int BLEND = 1;
    static final int MOTION = 2;
    /** Frame blending with the display switched to 90 Hz; 50/60 fps video gets in-between frames too. */
    static final int BLEND90 = 3;
    /** The same with the display switched to 120 Hz. */
    static final int BLEND120 = 4;

    /** Media3's normal limit for releasing a frame ahead of its display time. */
    static final long NORMAL_EARLY_US = 50_000;
    /** While generating frames: the next real frame must be in hand before the in-between frames before it. */
    static final long FRAMEGEN_EARLY_US = 120_000;

    /** Sources between these frame intervals get in-between frames (about 14 to 49 fps). */
    static final long MIN_INTERVAL_NS = 20_400_000L;
    static final long MAX_INTERVAL_NS = 72_000_000L;
    /** At 90/120 Hz, sources up to 60 fps get in-between frames (about 62 fps and up don't). */
    static final long MIN_INTERVAL_90_NS = 16_000_000L;

    static final int MAX_WIDTH = 1920;
    static final int MAX_HEIGHT = 1088;

    /** The device's GPU may use this share of each second; the rest is left for decoding and the UI. */
    static final double GPU_BUDGET_MS_PER_S = 650;

    private FrameTiming() {
    }

    /**
     * Picks the two real frames around {@code target} (all times in the same nanosecond clock).
     * {@code ts[0..n)} must be ascending. Writes A and B's indexes into {@code idx} (B is -1 when the
     * next frame hasn't arrived) and returns how far {@code target} is from A towards B, 0 to 1.
     * A is -1 only when there are no frames.
     */
    static float pick(long[] ts, int n, long target, int[] idx) {
        idx[0] = -1;
        idx[1] = -1;
        if (n <= 0) {
            return 0f;
        }
        int a = -1;
        for (int i = 0; i < n; i++) {
            if (ts[i] <= target) {
                a = i;
            } else {
                break;
            }
        }
        if (a < 0) {
            idx[0] = 0; // everything is still in the future: keep showing the earliest frame
            return 0f;
        }
        idx[0] = a;
        if (a + 1 >= n) {
            return 0f;
        }
        idx[1] = a + 1;
        long span = ts[a + 1] - ts[a];
        if (span <= 0) {
            return 0f;
        }
        float t = (float) (target - ts[a]) / span;
        return t < 0f ? 0f : (t > 1f ? 1f : t);
    }

    /** Median gap between consecutive frames, or 0 with fewer than 3 frames. */
    static long typicalInterval(long[] ts, int n) {
        if (n < 3) {
            return 0;
        }
        long[] d = new long[n - 1];
        for (int i = 1; i < n; i++) {
            d[i - 1] = ts[i] - ts[i - 1];
        }
        Arrays.sort(d);
        return d[d.length / 2];
    }

    /** Whether a source with this frame interval gets in-between frames (already-smooth sources don't). */
    static boolean interpolates(long intervalNs) {
        return interpolates(intervalNs, BLEND);
    }

    /** The same for a frame generation mode: 90/120 fps blending also takes 50/60 fps sources. */
    static boolean interpolates(long intervalNs, int mode) {
        return intervalNs >= minInterval(mode) && intervalNs <= MAX_INTERVAL_NS;
    }

    /** Frame intervals shorter than this are already smooth for the mode. */
    static long minInterval(int mode) {
        return targetHz(mode) > 0 ? MIN_INTERVAL_90_NS : MIN_INTERVAL_NS;
    }

    /** The refresh rate a mode switches the display to (90 or 120), or 0 for modes that don't. */
    static int targetHz(int mode) {
        return mode == BLEND90 ? 90 : mode == BLEND120 ? 120 : 0;
    }

    /**
     * Why a video should go straight to the screen instead of through frame generation, or null.
     * Unknown values are -1 (size, transfer) or <= 0 (frame rate).
     */
    static String passThroughReason(int width, int height, float fps, int colorTransfer, boolean drm) {
        return passThroughReason(width, height, fps, colorTransfer, drm, BLEND);
    }

    /** The same for a frame generation mode: 90/120 fps blending takes video up to 60 fps. */
    static String passThroughReason(int width, int height, float fps, int colorTransfer, boolean drm, int mode) {
        if (colorTransfer == 6 || colorTransfer == 7) {
            return "HDR video";
        }
        if (drm) {
            return "protected video";
        }
        if (width > 0 && height > 0 && (Math.max(width, height) > MAX_WIDTH || Math.min(width, height) > MAX_HEIGHT)) {
            return "larger than 1080p (" + width + "x" + height + ")";
        }
        if (fps >= (targetHz(mode) > 0 ? 61f : 49f)) {
            return "already " + Math.round(fps) + " fps";
        }
        return null;
    }

    /** Too many missed screen refreshes over the last {@code total} while playing: the GPU can't keep up. */
    static boolean tooSlow(int missed, int total) {
        return total >= 120 && missed * 100 > total * 15;
    }

    /** Result of checking what this device can run, for the settings choices. */
    static final class Capability {
        final boolean blend;
        final boolean motion;
        final String blendWhy;
        final String motionWhy;
        /** Motion interpolation should start in its light version (only that fits, or try-anyway). */
        final boolean motionLight;
        final boolean blend90;
        final String blend90Why;
        final boolean blend120;
        final String blend120Why;

        Capability(boolean blend, String blendWhy, boolean motion, String motionWhy, boolean motionLight) {
            this(blend, blendWhy, motion, motionWhy, motionLight, false, "not checked");
        }

        Capability(boolean blend, String blendWhy, boolean motion, String motionWhy, boolean motionLight,
                   boolean blend90, String blend90Why) {
            this(blend, blendWhy, motion, motionWhy, motionLight, blend90, blend90Why, false, "not checked");
        }

        Capability(boolean blend, String blendWhy, boolean motion, String motionWhy, boolean motionLight,
                   boolean blend90, String blend90Why, boolean blend120, String blend120Why) {
            this.blend = blend;
            this.blendWhy = blendWhy;
            this.motion = motion;
            this.motionWhy = motionWhy;
            this.motionLight = motionLight;
            this.blend90 = blend90;
            this.blend90Why = blend90Why;
            this.blend120 = blend120;
            this.blend120Why = blend120Why;
        }

        /** Whether the device check recommends a 90/120 fps blending mode, and why not. */
        boolean recommends(int mode) {
            return mode == BLEND120 ? blend120 : blend90;
        }

        String whyNot(int mode) {
            return mode == BLEND120 ? blend120Why : blend90Why;
        }
    }

    /**
     * Decides which modes the device can run. Times are GPU milliseconds measured at 1080p:
     * {@code copyMs} to take in one decoded frame, {@code blendMs} / {@code interpMs} to draw one
     * output frame, {@code motionMs} to estimate motion for one pair of frames; the {@code light}
     * pair is the same for light motion interpolation. A negative time means that step failed
     * (shader didn't compile, for example). Motion interpolation is available if either version
     * fits; it starts light when only the light one does.
     */
    static Capability evaluate(float maxDisplayHz, boolean gles2, boolean highp, double copyMs, double blendMs,
                               double motionMs, double interpMs, double lightMotionMs, double lightInterpMs) {
        return evaluate(maxDisplayHz, false, gles2, highp, copyMs, blendMs, motionMs, interpMs, lightMotionMs,
                lightInterpMs);
    }

    /**
     * The same, plus 90 fps blending: {@code has90} says whether the screen offers a 90 Hz mode at
     * its current resolution; it must also fit 90 blended frames a second (for a 30 fps video).
     */
    static Capability evaluate(float maxDisplayHz, boolean has90, boolean gles2, boolean highp, double copyMs,
                               double blendMs, double motionMs, double interpMs, double lightMotionMs,
                               double lightInterpMs) {
        return evaluate(maxDisplayHz, has90, false, gles2, highp, copyMs, blendMs, motionMs, interpMs, lightMotionMs,
                lightInterpMs);
    }

    /** The same, plus 120 fps blending: a 120 Hz mode, and 120 blended frames a second must fit. */
    static Capability evaluate(float maxDisplayHz, boolean has90, boolean has120, boolean gles2, boolean highp,
                               double copyMs, double blendMs, double motionMs, double interpMs, double lightMotionMs,
                               double lightInterpMs) {
        boolean lightRuns = copyMs >= 0 && lightMotionMs >= 0 && lightInterpMs >= 0;
        String common = null;
        if (maxDisplayHz < 49f) {
            common = "the screen can't run at 50/60 Hz";
        } else if (!gles2) {
            common = "no OpenGL ES 2 support";
        }
        if (common != null) {
            return new Capability(false, common, false, common, lightRuns, false, common, false, common);
        }
        String blendWhy = null;
        if (copyMs < 0 || blendMs < 0) {
            blendWhy = "the graphics driver rejected it";
        } else {
            double perSecond = 30 * copyMs + 60 * blendMs;
            if (perSecond > GPU_BUDGET_MS_PER_S) {
                blendWhy = busy(perSecond);
            }
        }
        String blend90Why = highRateWhy(90, has90, copyMs, blendMs);
        String blend120Why = highRateWhy(120, has120, copyMs, blendMs);
        double full = copyMs >= 0 && motionMs >= 0 && interpMs >= 0
                ? 30 * (copyMs + motionMs) + 60 * interpMs : -1;
        double light = lightRuns ? 30 * (copyMs + lightMotionMs) + 60 * lightInterpMs : -1;
        String motionWhy;
        boolean useLight;
        if (!highp) {
            motionWhy = "the GPU lacks high-precision shaders";
            useLight = lightRuns;
        } else if (full >= 0 && full <= GPU_BUDGET_MS_PER_S) {
            motionWhy = null;
            useLight = false;
        } else if (light >= 0 && light <= GPU_BUDGET_MS_PER_S) {
            motionWhy = null;
            useLight = true;
        } else if (full < 0 && light < 0) {
            motionWhy = "the graphics driver rejected it";
            useLight = false;
        } else {
            useLight = light >= 0;
            motionWhy = busy(useLight ? light : full);
        }
        return new Capability(blendWhy == null, blendWhy, motionWhy == null, motionWhy, useLight,
                blend90Why == null, blend90Why, blend120Why == null, blend120Why);
    }

    /** Why blending at {@code hz} fps isn't recommended (for a 30 fps video), or null. */
    private static String highRateWhy(int hz, boolean hasMode, double copyMs, double blendMs) {
        if (copyMs < 0 || blendMs < 0) {
            return "the graphics driver rejected it";
        }
        if (!hasMode) {
            return "the screen has no " + hz + " Hz mode at this resolution";
        }
        double perSecond = 30 * copyMs + hz * blendMs;
        return perSecond > GPU_BUDGET_MS_PER_S ? busy(perSecond) : null;
    }

    private static String busy(double msPerSecond) {
        return "the GPU is too slow (" + Math.round(msPerSecond / 10) + "% busy at 1080p)";
    }

    /** Frames per second, rounded, from a frame count over a time span; 0 for no time. */
    static int rate(long frames, long ns) {
        return ns <= 0 || frames <= 0 ? 0 : (int) Math.round(frames * 1e9 / ns);
    }

    /**
     * The on-screen FPS text. {@code shownFps} is what reaches the screen (in-between frames
     * included), {@code videoFps} what the decoder delivers, {@code state} frame generation's status
     * for this video (null while nothing is known yet), {@code displayHz} the screen's refresh rate
     * (left out when 0).
     */
    static String overlayText(int shownFps, int videoFps, int dropped, int mode, String state, float displayHz) {
        return overlayText(shownFps, videoFps, dropped, mode, state, displayHz, -1);
    }

    /** The same, with the share of screen refreshes frame generation missed (shown while working; -1: unknown). */
    static String overlayText(int shownFps, int videoFps, int dropped, int mode, String state, float displayHz,
                              int missedPercent) {
        boolean working = mode != OFF && isWorking(state);
        StringBuilder b = new StringBuilder();
        b.append(working ? shownFps : videoFps).append(" fps");
        if (working) {
            b.append(" (video ").append(videoFps).append(" fps)");
        }
        b.append("\nFrame generation: ");
        if (mode == OFF) {
            b.append("off");
        } else {
            b.append(mode == MOTION ? "motion interpolation"
                    : targetHz(mode) > 0 ? "frame blending (" + targetHz(mode) + " fps)" : "frame blending")
                    .append(" \u00b7 ").append(state == null ? "starting" : state);
        }
        if (displayHz > 1f) {
            b.append("\nDisplay: ").append(hz(displayHz)).append(" Hz");
        }
        if (working && missedPercent >= 0) {
            b.append("\nMissed refreshes: ").append(missedPercent).append('%');
        }
        if (dropped > 0) {
            b.append("\nDropped frames: ").append(dropped);
        }
        return b.toString();
    }

    /** Percent of {@code total} refreshes that were missed, or -1 for none counted. */
    static int missedPercent(long missed, long total) {
        return total <= 0 || missed < 0 ? -1 : (int) Math.min(100, Math.round(missed * 100.0 / total));
    }

    /** Frame generation status "working" or "working (light)". */
    static boolean isWorking(String state) {
        return state != null && state.startsWith("working");
    }

    /** 60, 50, 23.976, 59.94: whole numbers without decimals, others to 3 places without trailing zeros. */
    static String hz(float rate) {
        long whole = Math.round(rate);
        if (Math.abs(rate - whole) < 0.0005f) {
            return Long.toString(whole);
        }
        String t = String.format(java.util.Locale.ROOT, "%.3f", rate);
        while (t.endsWith("0")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    /** 90 fps blending's display mode: {@link #pickRateMode} for 90 Hz. */
    static int pick90Mode(float[] rates, int[] widths, int[] heights, int current) {
        return pickRateMode(90, rates, widths, heights, current);
    }

    /**
     * 90/120 fps blending: the display mode with a refresh rate of {@code hz} (within 0.5 Hz, or
     * 0.5% for 120: 119.88 counts) at the current mode's resolution, the one closest to {@code hz}
     * (the current mode on a tie). -1 when there is none.
     */
    static int pickRateMode(int hz, float[] rates, int[] widths, int[] heights, int current) {
        if (current < 0 || current >= rates.length) {
            return -1;
        }
        float tolerance = Math.max(0.5f, hz * 0.005f);
        int best = -1;
        for (int i = 0; i < rates.length; i++) {
            if (widths[i] != widths[current] || heights[i] != heights[current]
                    || Math.abs(rates[i] - hz) > tolerance) {
                continue;
            }
            float d = Math.abs(rates[i] - hz);
            if (best < 0 || d < Math.abs(rates[best] - hz) - 0.001f
                    || (Math.abs(d - Math.abs(rates[best] - hz)) <= 0.001f && i == current)) {
                best = i;
            }
        }
        return best;
    }

    /**
     * Auto frame rate: which display mode suits a video of {@code fps} frames per second. Only modes
     * with the current mode's resolution are considered. A mode fits when its refresh rate is a
     * whole multiple of the frame rate, within 0.05% ("exact") or failing that within 0.2% (24 Hz
     * for 23.976 fps: one repeated frame every 42 s). Among equally good fits the rate closest to
     * 60 Hz wins (48 over 24, 50 over 100), then the current mode. Returns the mode's index, or -1
     * to leave the display alone (frame rate unknown or nothing fits).
     */
    static int pickDisplayMode(float fps, float[] rates, int[] widths, int[] heights, int current) {
        if (!(fps > 1f) || current < 0 || current >= rates.length) {
            return -1;
        }
        int best = -1;
        int bestTier = 3;
        double bestDistance = 0;
        for (int i = 0; i < rates.length; i++) {
            if (widths[i] != widths[current] || heights[i] != heights[current]) {
                continue;
            }
            double k = Math.rint(rates[i] / fps);
            if (k < 1) {
                continue;
            }
            double err = Math.abs(rates[i] - k * fps) / (k * fps);
            int tier = err < 0.0005 ? 0 : (err < 0.002 ? 1 : 3);
            if (tier == 3) {
                continue;
            }
            double distance = Math.abs(rates[i] - 60.0);
            boolean better = tier < bestTier
                    || (tier == bestTier && (distance < bestDistance - 0.01
                    || (Math.abs(distance - bestDistance) <= 0.01 && i == current)));
            if (better) {
                best = i;
                bestTier = tier;
                bestDistance = distance;
            }
        }
        return best;
    }
}
