package com.chq.fix;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.Window;
import android.view.WindowManager;

/**
 * "Match frame rate" setting (auto frame rate): while a video plays, asks the TV for the display
 * mode whose refresh rate fits the video (23.976 fps on 23.976 Hz, 25 on 50 Hz, 30 on 60 Hz), at the
 * current resolution, through the playing screen's window. The previous preference is put back
 * when the video ends. Skipped while frame generation is working, which wants the display at its
 * normal 50/60 Hz. Also switches the display to 90 or 120 Hz while "Frame blending at 90 / 120 fps"
 * is working (whether or not the setting is on). Runs on the main thread, twice a second, only while a video
 * surface is in use; the video is the one {@link FpsOverlay} tracks.
 */
final class FrameRateMatch {
    private static final String TAG = FrameGen.TAG;
    private static final long TICK_MS = 500;
    /** How long to wait for frame generation to say whether it's working, and for a frame rate. */
    private static final long WAIT_FOR_FRAMEGEN_MS = 4000;
    private static final long WAIT_FOR_RATE_MS = 10000;

    private static Handler main;
    private static boolean running;

    private static Surface videoSurface; // video the decision below is for
    private static long since;
    private static boolean decided;
    private static boolean skippedForFrameGen;
    private static float decidedFps;
    /** The 90/120 Hz mode was asked for (or found missing) for 90/120 fps blending. */
    private static boolean atHigh;

    private static Window changedWindow;
    private static int savedModeId;

    private FrameRateMatch() {
    }

    static void wake() {
        try {
            if (main == null) {
                Looper looper = Looper.getMainLooper();
                if (looper == null) {
                    return; // no app running (desktop tests)
                }
                main = new Handler(looper);
            }
            main.post(() -> {
                if (!running) {
                    running = true;
                    tick();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "frame rate match not started: " + t);
        }
    }

    private static void tick() {
        try {
            Object p = FpsOverlay.player;
            Surface s = FpsOverlay.surface;
            boolean match = FrameGen.matchFrameRate();
            int highHz = FrameTiming.targetHz(FpsOverlay.mode);
            if ((!match && highHz == 0) || p == null || s == null || !s.isValid()) {
                restore();
                atHigh = false;
                videoSurface = null;
                running = false;
                return;
            }
            long now = System.nanoTime() / 1_000_000;
            if (s != videoSurface) {
                videoSurface = s;
                since = now;
                decided = false;
                atHigh = false;
            }
            String state = FpsOverlay.state;
            boolean working = FrameTiming.isWorking(state);
            if (highHz > 0 && working) {
                if (!atHigh) {
                    atHigh = askRate(highHz);
                }
                main.postDelayed(FrameRateMatch::tick, TICK_MS);
                return;
            }
            if (atHigh) {
                atHigh = false; // 90/120 fps blending stopped (e.g. the GPU fell behind): back to normal
                restore();
                decided = false;
            }
            if (!match) {
                restore();
                main.postDelayed(FrameRateMatch::tick, TICK_MS);
                return;
            }
            if (decided && skippedForFrameGen && !working) {
                decided = false; // frame generation stopped: match the video after all
            }
            r5.q f = FrameGen.videoFormat(p);
            float fps = f == null ? -1f : f.z;
            if (decided && fps > 1f && Math.abs(fps - decidedFps) > 0.01f) {
                decided = false; // next video in the same player
            }
            if (!decided) {
                decide(now, state, working, fps);
            }
        } catch (Throwable t) {
            Log.w(TAG, "frame rate match: " + t);
            decided = true;
        }
        main.postDelayed(FrameRateMatch::tick, TICK_MS);
    }

    private static void decide(long now, String state, boolean working, float fps) {
        if (FpsOverlay.mode != FrameTiming.OFF && (state == null || "starting".equals(state))
                && now - since < WAIT_FOR_FRAMEGEN_MS) {
            return;
        }
        if (working) {
            decided = true;
            skippedForFrameGen = true;
            restore();
            return;
        }
        if (!(fps > 1f)) {
            if (now - since > WAIT_FOR_RATE_MS) {
                decided = true;
                decidedFps = -1f;
                Log.i(TAG, "frame rate match: the video's frame rate isn't known; display left alone");
            }
            return;
        }
        Activity a = FpsOverlay.resumedActivity();
        Display d = a == null ? null : a.getWindow().getDecorView().getDisplay();
        if (d == null) {
            return; // between screens; try again on the next tick
        }
        decided = true;
        skippedForFrameGen = false;
        decidedFps = fps;
        Display.Mode current = d.getMode();
        Display.Mode[] modes = d.getSupportedModes();
        float[] rates = new float[modes.length];
        int[] widths = new int[modes.length];
        int[] heights = new int[modes.length];
        int currentIndex = -1;
        for (int i = 0; i < modes.length; i++) {
            rates[i] = modes[i].getRefreshRate();
            widths[i] = modes[i].getPhysicalWidth();
            heights[i] = modes[i].getPhysicalHeight();
            if (modes[i].getModeId() == current.getModeId()) {
                currentIndex = i;
            }
        }
        int pick = FrameTiming.pickDisplayMode(fps, rates, widths, heights, currentIndex);
        if (pick < 0) {
            Log.i(TAG, "frame rate match: no display mode fits " + fps + " fps; staying at " + current.getRefreshRate()
                    + " Hz");
            return;
        }
        if (pick == currentIndex) {
            Log.i(TAG, "frame rate match: " + fps + " fps already fits " + current.getRefreshRate() + " Hz");
            return;
        }
        prefer(a.getWindow(), modes[pick].getModeId());
        Log.i(TAG, "frame rate match: " + fps + " fps -> " + rates[pick] + " Hz (was " + current.getRefreshRate() + " Hz)");
    }

    /**
     * 90/120 fps blending is working: asks for the {@code hz} mode at the current resolution. Returns false
     * to try again on the next tick (between screens), true once done or once there is no such mode.
     */
    private static boolean askRate(int hz) {
        Activity a = FpsOverlay.resumedActivity();
        Display d = a == null ? null : a.getWindow().getDecorView().getDisplay();
        if (d == null) {
            return false;
        }
        Display.Mode current = d.getMode();
        Display.Mode[] modes = d.getSupportedModes();
        float[] rates = new float[modes.length];
        int[] widths = new int[modes.length];
        int[] heights = new int[modes.length];
        int currentIndex = -1;
        for (int i = 0; i < modes.length; i++) {
            rates[i] = modes[i].getRefreshRate();
            widths[i] = modes[i].getPhysicalWidth();
            heights[i] = modes[i].getPhysicalHeight();
            if (modes[i].getModeId() == current.getModeId()) {
                currentIndex = i;
            }
        }
        int pick = FrameTiming.pickRateMode(hz, rates, widths, heights, currentIndex);
        if (pick < 0) {
            restore(); // drop a frame-rate-match mode from before frame generation started
            Log.i(TAG, hz + " fps blending: no " + hz + " Hz display mode; blending at " + current.getRefreshRate() + " Hz");
        } else if (pick == currentIndex && changedWindow == null) {
            Log.i(TAG, hz + " fps blending: display already at " + rates[pick] + " Hz");
        } else {
            prefer(a.getWindow(), modes[pick].getModeId());
            Log.i(TAG, hz + " fps blending: display " + current.getRefreshRate() + " Hz -> " + rates[pick] + " Hz");
        }
        return true;
    }

    /** Asks for a display mode through the window, remembering the window's preference from before. */
    private static void prefer(Window w, int modeId) {
        WindowManager.LayoutParams lp = w.getAttributes();
        if (changedWindow != w) {
            restore();
            lp = w.getAttributes();
            changedWindow = w;
            savedModeId = lp.preferredDisplayModeId;
        }
        lp.preferredDisplayModeId = modeId;
        w.setAttributes(lp);
    }

    /** Puts back the window's display mode preference from before the video. */
    private static void restore() {
        Window w = changedWindow;
        if (w == null) {
            return;
        }
        changedWindow = null;
        try {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.preferredDisplayModeId = savedModeId;
            w.setAttributes(lp);
            Log.i(TAG, "frame rate match: display mode restored");
        } catch (Throwable t) {
            // the screen has closed; its preference went with it
        }
    }
}
