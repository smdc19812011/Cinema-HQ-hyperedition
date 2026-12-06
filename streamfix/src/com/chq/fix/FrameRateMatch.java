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
 * normal 50/60 Hz. Runs on the main thread, twice a second, only while a video surface is in use;
 * the video is the one {@link FpsOverlay} tracks.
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
            if (!FrameGen.matchFrameRate() || p == null || s == null || !s.isValid()) {
                restore();
                videoSurface = null;
                running = false;
                return;
            }
            long now = System.nanoTime() / 1_000_000;
            if (s != videoSurface) {
                videoSurface = s;
                since = now;
                decided = false;
            }
            String state = FpsOverlay.state;
            boolean working = FrameTiming.isWorking(state);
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
        Window w = a.getWindow();
        WindowManager.LayoutParams lp = w.getAttributes();
        if (changedWindow != w) {
            restore();
            changedWindow = w;
            savedModeId = lp.preferredDisplayModeId;
        }
        lp.preferredDisplayModeId = modes[pick].getModeId();
        w.setAttributes(lp);
        Log.i(TAG, "frame rate match: " + fps + " fps -> " + rates[pick] + " Hz (was " + current.getRefreshRate() + " Hz)");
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
