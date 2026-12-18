package com.chq.fix;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * "Show FPS" setting: a small box in the top-left corner while a video plays, with the frame rate
 * reaching the screen, the video's own frame rate, frame generation's status and dropped frames.
 * Rates come from the player's decoder counters and from frame generation's own output count.
 * Runs on the main thread, once a second, only while a video surface is in use.
 */
final class FpsOverlay {
    private static final String TAG = FrameGen.TAG;
    private static final long TICK_MS = 1000;

    /** The player and real output surface of the video playing now (set from the player thread). */
    static volatile Object player;
    static volatile Surface surface;
    /** Frame generation's mode and status for that video, e.g. "working" or "not used: HDR video". */
    static volatile int mode;
    static volatile String state;

    private static Handler main;
    private static boolean running;
    private static TextView view;
    private static Activity host;
    private static Object counters; // d6.c of the measured renderer
    private static long lastNs;
    private static long lastRendered;
    private static long lastPresents;
    private static long lastRefreshes;
    private static long lastMissed;
    private static boolean reflectionFailed;

    private FpsOverlay() {
    }

    /** The player started drawing into {@code out} (any frame generation mode). */
    static void track(Object p, Surface out, int m) {
        if (out != surface) {
            mode = m;
            state = m == FrameTiming.OFF ? null : "starting";
        }
        player = p;
        surface = out;
        wake();
    }

    /** The player stopped drawing into the surface it had. */
    static void untrack(Object p) {
        if (p == player) {
            player = null;
            surface = null;
        }
    }

    static void report(Object p, String s) {
        if (p == player) {
            state = s;
        }
    }

    /** Starts the once-a-second update if a video is playing and the setting is on. */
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
                    counters = null;
                    tick();
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "fps overlay not started: " + t);
        }
    }

    private static void tick() {
        try {
            Object p = player;
            Surface s = surface;
            if (!FrameGen.showFps() || p == null || s == null || !s.isValid()) {
                if (s != null && !s.isValid()) {
                    untrack(p);
                }
                hide();
                running = false;
                return;
            }
            Activity a = resumedActivity();
            if (a == null) {
                hide(); // between screens; look again next second
            } else {
                if (a != host || view == null || !view.isAttachedToWindow()) {
                    show(a);
                }
                update(p, s);
            }
        } catch (Throwable t) {
            Log.w(TAG, "fps overlay: " + t);
            hide();
            running = false;
            return;
        }
        main.postDelayed(FpsOverlay::tick, TICK_MS);
    }

    private static void update(Object p, Surface s) {
        long now = System.nanoTime();
        d6.c c = videoCounters(p);
        long rendered = c == null ? 0 : c.e;
        FrameGen.Pipeline pipe = FrameGen.pipelineFor(s);
        long presents = pipe == null ? 0 : pipe.presents;
        long refreshes = pipe == null ? 0 : pipe.refreshes;
        long missed = pipe == null ? 0 : pipe.missedRefreshes;
        int dropped = c == null ? 0 : c.g;
        boolean restart = c != counters || rendered < lastRendered || presents < lastPresents
                || refreshes < lastRefreshes;
        long dt = now - lastNs;
        int videoFps = restart ? 0 : FrameTiming.rate(rendered - lastRendered, dt);
        int shownFps = restart ? 0 : FrameTiming.rate(presents - lastPresents, dt);
        counters = c; // a new video or renderer starts counting again
        lastNs = now;
        lastRendered = rendered;
        int missedPct = restart ? -1 : FrameTiming.missedPercent(missed - lastMissed, refreshes - lastRefreshes);
        lastPresents = presents;
        lastRefreshes = refreshes;
        lastMissed = missed;
        view.setText(FrameTiming.overlayText(shownFps, videoFps, dropped, mode, state, FrameGen.currentRefreshRate(),
                missedPct));
    }

    private static void show(Activity a) {
        hide();
        float dp = a.getResources().getDisplayMetrics().density;
        TextView t = new TextView(a);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(13);
        t.setTypeface(Typeface.MONOSPACE);
        t.setBackgroundColor(0xA0000000);
        t.setPadding((int) (8 * dp), (int) (4 * dp), (int) (8 * dp), (int) (4 * dp));
        t.setFocusable(false); // never takes the remote's focus
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = (int) (24 * dp); // clear of TV overscan
        lp.topMargin = (int) (24 * dp);
        ((ViewGroup) a.getWindow().getDecorView()).addView(t, lp);
        view = t;
        host = a;
        counters = null;
    }

    private static void hide() {
        if (view != null) {
            ViewParent parent = view.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(view);
            }
            view = null;
        }
        host = null;
    }

    /** The video renderer's decoder counters (Media3 DecoderCounters: e = rendered, g = dropped). */
    static d6.c videoCounters(Object p) {
        try {
            for (Object r : ((d6.g0) p).g) {
                if (r instanceof m6.s && r instanceof v6.k) {
                    return ((m6.s) r).S0;
                }
            }
        } catch (Throwable t) {
            // renderers not readable
        }
        return null;
    }

    private static Field activities;
    private static Field recordPaused;
    private static Field recordActivity;

    /** The activity on screen, read from ActivityThread (the overlay starts after it was created). */
    static Activity resumedActivity() {
        if (reflectionFailed) {
            return null;
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (activities == null) {
                activities = at.getDeclaredField("mActivities");
                activities.setAccessible(true);
            }
            for (Object record : ((Map<?, ?>) activities.get(thread)).values()) {
                if (recordPaused == null) {
                    recordPaused = record.getClass().getDeclaredField("paused");
                    recordPaused.setAccessible(true);
                    recordActivity = record.getClass().getDeclaredField("activity");
                    recordActivity.setAccessible(true);
                }
                Activity a = (Activity) recordActivity.get(record);
                if (a != null && !recordPaused.getBoolean(record) && !a.isFinishing()) {
                    return a;
                }
            }
        } catch (Throwable t) {
            reflectionFailed = true;
            Log.w(TAG, "fps overlay can't find the screen: " + t);
        }
        return null;
    }
}
