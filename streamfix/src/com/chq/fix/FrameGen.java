package com.chq.fix;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;
import android.view.Display;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function3;

/**
 * Frame generation: plays 24/25/30 fps video at the screen's 50/60 Hz by drawing in-between frames.
 *
 * Off unless chosen in Settings > Video > Frame generation, where each mode is greyed out when a
 * check of the screen and GPU says this device can't run it. When on, the surface the player
 * would decode into (d6.g0.T) is swapped for one owned by a {@link Pipeline}, which copies each
 * decoded frame to the GPU and draws to the real surface once per screen refresh. HDR, protected,
 * larger-than-1080p and already-50/60 fps video is handed straight back to the player, and so is
 * everything after the GPU starts missing refreshes.
 *
 * The player releases each frame up to 50 ms before it is due; while frame generation runs that
 * becomes 120 ms ({@link #earlyUs}), so the next real frame is always in hand and video stays in
 * sync with the sound.
 */
public final class FrameGen {
    static final String TAG = FrameGenGl.TAG;
    private static final String PREFS = "chq_framegen";

    private static final Map<Object, Pipeline> PIPES = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Set<Object> PASS_THROUGH = Collections.newSetFromMap(
            Collections.synchronizedMap(new IdentityHashMap<>()));
    private static volatile int activePipes;
    private static volatile Integer modeCache;

    private FrameGen() {
    }

    // ------------------------------------------------------------------ player hooks

    /** First line of d6.g0.T(Object): the decoder's output. Returns our surface in place of the real one. */
    public static Object output(Object player, Object out) {
        try {
            if (!(out instanceof Surface)) {
                return out;
            }
            int mode = mode();
            FpsOverlay.track(player, (Surface) out, mode);
            if (matchFrameRate() || FrameTiming.targetHz(mode) > 0) {
                FrameRateMatch.wake();
            }
            if (mode == FrameTiming.OFF || PASS_THROUGH.contains(out)) {
                return out;
            }
            Pipeline p = PIPES.get(out);
            if (p != null && p.input != null && !p.released) {
                return p.input;
            }
            p = Pipeline.start(player, (Surface) out, mode);
            if (p == null) {
                FpsOverlay.report(player, "couldn't start");
                return out;
            }
            PIPES.put(out, p);
            return p.input;
        } catch (Throwable t) {
            Log.w(TAG, "frame generation not started: " + t);
            return out;
        }
    }

    /** After d6.g0.T stored its output: pipelines the player no longer draws into are shut down. */
    public static void outputSet(Object player, Object current) {
        if (current == null) {
            FpsOverlay.untrack(player);
        }
        List<Pipeline> stale = new ArrayList<>();
        synchronized (PIPES) {
            for (Map.Entry<Object, Pipeline> e : new ArrayList<>(PIPES.entrySet())) {
                Pipeline p = e.getValue();
                if (p.player == player && p.input != current) {
                    stale.add(p);
                    PIPES.remove(e.getKey());
                }
            }
        }
        for (Pipeline p : stale) {
            p.release();
        }
    }

    /** Media3's early-release limit (v6.v): longer while a pipeline is generating frames. */
    public static long earlyUs() {
        return activePipes > 0 ? FrameTiming.FRAMEGEN_EARLY_US : FrameTiming.NORMAL_EARLY_US;
    }

    static Pipeline pipelineFor(Object surface) {
        Pipeline p = PIPES.get(surface);
        return p == null || p.released ? null : p;
    }

    // ------------------------------------------------------------------ setting

    private static volatile Boolean showFpsCache;

    static boolean showFps() {
        Boolean b = showFpsCache;
        if (b == null) {
            SharedPreferences p = prefs();
            b = p != null && p.getBoolean("show_fps", false);
            showFpsCache = b;
        }
        return b;
    }

    private static volatile Boolean playbackFocusCache;

    /** Playback focus ({@link PlaybackFocus}); on unless switched off. */
    static boolean playbackFocus() {
        Boolean b = playbackFocusCache;
        if (b == null) {
            SharedPreferences p = prefs();
            b = p == null || p.getBoolean("playback_focus", true);
            playbackFocusCache = b;
        }
        return b;
    }

    static void setPlaybackFocus(boolean on) {
        playbackFocusCache = on;
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putBoolean("playback_focus", on).apply();
        }
        bumpComposeVersion();
    }

    /** Frame generation is making in-between frames for at least one video. */
    static boolean generating() {
        return activePipes > 0;
    }

    private static volatile Boolean matchFrameRateCache;

    static boolean matchFrameRate() {
        Boolean b = matchFrameRateCache;
        if (b == null) {
            SharedPreferences p = prefs();
            b = p != null && p.getBoolean("match_frame_rate", false);
            matchFrameRateCache = b;
        }
        return b;
    }

    static void setMatchFrameRate(boolean on) {
        matchFrameRateCache = on;
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putBoolean("match_frame_rate", on).apply();
        }
        bumpComposeVersion();
        FrameRateMatch.wake();
    }

    static void setShowFps(boolean on) {
        showFpsCache = on;
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putBoolean("show_fps", on).apply();
        }
        bumpComposeVersion();
        FpsOverlay.wake();
    }

    static int mode() {
        Integer m = modeCache;
        if (m == null) {
            SharedPreferences p = prefs();
            m = p == null ? FrameTiming.OFF : p.getInt("mode", FrameTiming.OFF);
            modeCache = m;
        }
        return m;
    }

    static void setMode(int mode) {
        modeCache = mode;
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putInt("mode", mode).apply();
        }
        bumpComposeVersion();
    }

    static SharedPreferences prefs() {
        Context app = app();
        return app == null ? null : app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static Context app() {
        try {
            return (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    static String label(int mode) {
        switch (mode) {
            case FrameTiming.BLEND: return "Frame blending";
            case FrameTiming.MOTION: return "Motion interpolation (experimental)";
            case FrameTiming.BLEND90: return "Frame blending at 90 fps";
            case FrameTiming.BLEND120: return "Frame blending at 120 fps";
            default: return "Off (use the TV's own motion smoothing)";
        }
    }

    // ------------------------------------------------------------------ settings screen

    private static Object composeVersion; // b1.g1
    private static j1.o sectionContent;

    /**
     * Called right after the Player section (ic.s0.s) with that call's arguments: adds a "Video"
     * section with the Frame generation row.
     */
    public static void settingsSection(String title, boolean flag, j1.o content, b1.u composer, int changed,
                                       int defaults) {
        try {
            if (sectionContent == null) {
                sectionContent = new j1.o(true, 0x46470001, new Section());
            }
            ic.s0.s("Video", flag, sectionContent, composer, changed, defaults);
        } catch (Throwable t) {
            Log.w(TAG, "settings row not added: " + t);
        }
    }

    static final class Section implements Function3<Object, Object, Object, Object> {
        @Override
        public Object invoke(Object scope, Object composerObj, Object changed) {
            b1.u composer = (b1.u) composerObj;
            readComposeVersion();
            final Context ctx = (Context) composer.j((b1.a2) p2.q0.b);
            Function0 click = () -> {
                openChooser(ctx);
                return Unit.INSTANCE;
            };
            ic.s0.p("Frame generation", label(mode()), v0.f.e(), null, click, composer, 0, 0x8);
            Function0 matchClick = () -> {
                setMatchFrameRate(!matchFrameRate());
                return Unit.INSTANCE;
            };
            ic.s0.p("Match frame rate", matchFrameRate()
                    ? "On: switches the TV to suit each video, e.g. 24 Hz for films. The screen may go dark for a moment"
                    : "Off", v0.f.e(), null, matchClick, composer, 0, 0x8);
            Function0 fpsClick = () -> {
                setShowFps(!showFps());
                return Unit.INSTANCE;
            };
            Function0 focusClick = () -> {
                setPlaybackFocus(!playbackFocus());
                return Unit.INSTANCE;
            };
            ic.s0.p("Playback focus", playbackFocus()
                    ? "On: while a video plays, source checks wait and frame generation gets priority"
                    : "Off", v0.f.e(), null, focusClick, composer, 0, 0x8);
            ic.s0.p("Show FPS", showFps() ? "On: frame rate and frame generation status, top left while a video plays"
                    : "Off", v0.f.e(), null, fpsClick, composer, 0, 0x8);
            return Unit.INSTANCE;
        }
    }

    private static void readComposeVersion() {
        try {
            if (composeVersion == null) {
                composeVersion = b1.k.m(0);
            }
            ((b1.l3) composeVersion).getValue();
        } catch (Throwable notCompose) {
            // no Compose runtime (tests)
        }
    }

    private static void bumpComposeVersion() {
        try {
            if (composeVersion != null) {
                ((b1.g1) composeVersion).setValue(((Integer) ((b1.l3) composeVersion).getValue()) + 1);
            }
        } catch (Throwable notCompose) {
            // no Compose runtime (tests)
        }
    }

    /** Checks the device (once per app version and device), then shows the three choices. */
    static void openChooser(final Context ctx) {
        FrameTiming.Capability cached = cachedCapability();
        if (cached != null) {
            showChooser(ctx, cached);
            return;
        }
        Toast.makeText(ctx, "Checking what this device supports…", Toast.LENGTH_SHORT).show();
        final Handler main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            final FrameTiming.Capability c = checkDevice(ctx);
            main.post(() -> showChooser(ctx, c));
        }, "chq-framegen-check");
        t.start();
    }

    /**
     * The three choices. Ones the device check advises against stay selectable but look dimmed and
     * ask for confirmation first ("Try anyway"): the check can be too cautious, and frame generation
     * already falls back to normal playback if it can't start or the GPU falls behind.
     */
    private static void showChooser(final Context ctx, FrameTiming.Capability c) {
        final int[] modes = {FrameTiming.OFF, FrameTiming.BLEND, FrameTiming.MOTION, FrameTiming.BLEND90,
                FrameTiming.BLEND120};
        final boolean[] recommended = {true, c.blend, c.motion, c.blend90, c.blend120};
        final String[] why = {null, c.blendWhy, c.motionWhy, c.blend90Why, c.blend120Why};
        final String[] text = {
                label(FrameTiming.OFF) + "\nNo processing. Turn on Motion Plus / TruMotion / Motionflow / MEMC on the TV.",
                label(FrameTiming.BLEND) + "\n" + (c.blend ? "Mixes neighbouring frames. Smoother, with some ghosting."
                        : "Not recommended: " + c.blendWhy + ". Select to try anyway."),
                label(FrameTiming.MOTION) + "\n" + (c.motion ? (c.motionLight
                        ? "Follows movement between frames, in a lighter version that suits this TV."
                        : "Follows movement between frames. Smoothest; may smear fast motion.")
                        : "Not recommended: " + c.motionWhy + ". Select to try anyway."),
                highRateText(FrameTiming.BLEND90, c), highRateText(FrameTiming.BLEND120, c)};
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(ctx, android.R.layout.simple_list_item_single_choice,
                text) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                v.setAlpha(recommended[position] ? 1f : 0.6f);
                if (v instanceof TextView) {
                    ((TextView) v).setSingleLine(false);
                }
                return v;
            }
        };
        new AlertDialog.Builder(ctx)
                .setTitle("Frame generation")
                .setSingleChoiceItems(adapter, indexOf(modes, mode()), (dialog, which) -> {
                    dialog.dismiss();
                    if (recommended[which]) {
                        choose(ctx, modes[which]);
                    } else {
                        confirmTryAnyway(ctx, modes[which], why[which]);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String highRateText(int mode, FrameTiming.Capability c) {
        return label(mode) + "\n" + (c.recommends(mode)
                ? "Switches the TV to " + FrameTiming.targetHz(mode) + " Hz and blends frames, 50/60 fps video included."
                : "Not recommended: " + c.whyNot(mode) + ". Select to try anyway.");
    }

    private static int indexOf(int[] modes, int mode) {
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == mode) {
                return i;
            }
        }
        return 0;
    }

    private static void confirmTryAnyway(final Context ctx, final int mode, String why) {
        new AlertDialog.Builder(ctx)
                .setTitle("Try " + label(mode) + "?")
                .setMessage("The device check says " + (why == null ? "this device may not run it" : why)
                        + ".\n\nVideo may stutter, or frame generation may not start. If the TV can't keep up "
                        + "during a video, it turns itself off and the video plays normally.")
                .setPositiveButton("Try anyway", (dialog, which) -> choose(ctx, mode))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void choose(Context ctx, int mode) {
        setMode(mode);
        if (mode != FrameTiming.OFF) {
            Toast.makeText(ctx, FrameTiming.targetHz(mode) > 0
                    ? "Applies to the next video you play. 4K and HDR video plays unchanged."
                    : "Applies to the next video you play. 4K, HDR and 50/60 fps video plays unchanged.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private static String deviceKey() {
        return Build.FINGERPRINT + "/" + Build.VERSION.SDK_INT + "/v4"; // v4: 120 Hz check
    }

    private static FrameTiming.Capability cachedCapability() {
        SharedPreferences p = prefs();
        if (p == null || !deviceKey().equals(p.getString("checked", null))) {
            return null;
        }
        return new FrameTiming.Capability(p.getBoolean("blend", false), p.getString("blendWhy", null),
                p.getBoolean("motion", false), p.getString("motionWhy", null), p.getBoolean("motionLight", false),
                p.getBoolean("blend90", false), p.getString("blend90Why", null),
                p.getBoolean("blend120", false), p.getString("blend120Why", null));
    }

    static FrameTiming.Capability checkDevice(Context ctx) {
        float hz = maxRefreshRate(ctx);
        boolean[] highp = {false};
        double[] ms = FrameGenGl.benchmark(highp);
        boolean gles2 = ms[0] >= 0 || ms[1] >= 0;
        boolean has90 = hasRate(ctx, 90);
        boolean has120 = hasRate(ctx, 120);
        FrameTiming.Capability c = FrameTiming.evaluate(hz, has90, has120, gles2, highp[0], ms[0], ms[1], ms[2], ms[3],
                ms[4], ms[5]);
        Log.i(TAG, "device check: " + hz + " Hz, highp=" + highp[0] + ", copy " + ms[0] + " ms, blend " + ms[1]
                + " ms, motion " + ms[2] + " ms, interpolate " + ms[3] + " ms, light motion " + ms[4]
                + " ms, light interpolate " + ms[5] + " ms -> blend " + c.blend + ", motion " + c.motion
                + (c.motionLight ? " (light)" : "") + ", 90 Hz mode " + has90 + " -> 90 fps blending " + c.blend90
                + ", 120 Hz mode " + has120 + " -> 120 fps blending " + c.blend120);
        SharedPreferences p = prefs();
        if (p != null) {
            p.edit().putString("checked", deviceKey()).putBoolean("blend", c.blend).putString("blendWhy", c.blendWhy)
                    .putBoolean("motion", c.motion).putString("motionWhy", c.motionWhy)
                    .putBoolean("motionLight", c.motionLight).putBoolean("blend90", c.blend90)
                    .putString("blend90Why", c.blend90Why).putBoolean("blend120", c.blend120)
                    .putString("blend120Why", c.blend120Why).apply();
        }
        return c;
    }

    /** Highest refresh rate the screen offers at all (not only right now). */
    static float maxRefreshRate(Context ctx) {
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
            float best = d.getRefreshRate();
            if (Build.VERSION.SDK_INT >= 23) {
                for (Display.Mode m : d.getSupportedModes()) {
                    best = Math.max(best, m.getRefreshRate());
                }
            }
            return best;
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** Whether the screen offers a {@code hz} (90 or 120) Hz mode at its current resolution. */
    static boolean hasRate(Context ctx, int hz) {
        try {
            if (Build.VERSION.SDK_INT < 23) {
                return false;
            }
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            Display d = dm.getDisplay(Display.DEFAULT_DISPLAY);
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
            return FrameTiming.pickRateMode(hz, rates, widths, heights, currentIndex) >= 0;
        } catch (Throwable t) {
            return false;
        }
    }

    static float currentRefreshRate() {
        try {
            Context app = app();
            DisplayManager dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
            float hz = dm.getDisplay(Display.DEFAULT_DISPLAY).getRefreshRate();
            return hz > 1f ? hz : 60f;
        } catch (Throwable t) {
            return 60f;
        }
    }

    // ------------------------------------------------------------------ pipeline

    /** One per real output surface: owns the decoder's surface, a GL thread and the frames in flight. */
    static final class Pipeline implements SurfaceTexture.OnFrameAvailableListener, Choreographer.FrameCallback {
        private static final int RING = 4;

        final Object player;
        final Surface real;
        final int mode;
        volatile Surface input;
        volatile boolean released;
        /** Frames drawn to the screen so far (read by the FPS overlay). */
        volatile long presents;
        /** Screen refreshes while generating frames, and how many of them got no new frame. */
        volatile long refreshes;
        volatile long missedRefreshes;
        /** Motion interpolation runs in its light version (GL thread only). */
        private boolean light;

        private final HandlerThread thread;
        private final Handler handler;
        private FrameGenGl gl;
        private SurfaceTexture texture;
        private int oesTex;
        private final float[] texMatrix = new float[16];
        private final FrameGenGl.Frame[] ring = new FrameGenGl.Frame[RING];
        private int count;
        private long seq;
        private int tmpA;
        private int tmpB;
        private int vecW;
        private int vecH;

        private final long[] ts = new long[RING];
        private final int[] idx = new int[2];
        private boolean callbackPosted;
        private long lastFrameArrival;
        private long lastVsync;
        private long periodNs;
        private int vsyncs;
        private int missed;
        private boolean formatChecked;
        private boolean counted;
        private boolean interpolating = true;

        private Pipeline(Object player, Surface real, int mode) {
            this.player = player;
            this.real = real;
            this.mode = mode;
            thread = new HandlerThread("chq-framegen", PlaybackFocus.pipelinePriority());
            thread.start();
            handler = new Handler(thread.getLooper());
        }

        static Pipeline start(Object player, Surface real, int mode) {
            final Pipeline p = new Pipeline(player, real, mode);
            final CountDownLatch ready = new CountDownLatch(1);
            p.handler.post(() -> {
                try {
                    p.setUp();
                } catch (Throwable t) {
                    Log.w(TAG, "pipeline set-up failed: " + t);
                    p.tearDown();
                } finally {
                    ready.countDown();
                }
            });
            try {
                if (!ready.await(1500, TimeUnit.MILLISECONDS)) {
                    Log.w(TAG, "pipeline set-up timed out");
                    p.release();
                    return null;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.release();
                return null;
            }
            if (p.input == null) {
                p.thread.quitSafely();
                return null;
            }
            Log.i(TAG, "started: " + label(mode));
            return p;
        }

        private void setUp() {
            gl = new FrameGenGl();
            if (!gl.init() || !gl.compile(mode == FrameTiming.MOTION) || !gl.attachWindow(real)) {
                throw new IllegalStateException("GL set-up failed");
            }
            if (mode == FrameTiming.MOTION) {
                FrameTiming.Capability c = cachedCapability();
                light = !gl.motionFull || (gl.motionLight && c != null && c.motionLight);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    int target = FrameTiming.targetHz(mode);
                    real.setFrameRate(target > 0 ? target : currentRefreshRate(),
                            Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Throwable ignored) {
                    // only a hint
                }
            }
            gl.makeCurrentOffscreen();
            oesTex = FrameGenGl.oesTexture();
            texture = new SurfaceTexture(oesTex);
            texture.setOnFrameAvailableListener(this, handler);
            periodNs = (long) (1e9 / currentRefreshRate());
            input = new Surface(texture);
            handler.postDelayed(this::watchSurface, 2000);
        }

        @Override
        public void onFrameAvailable(SurfaceTexture st) {
            if (released || gl == null) {
                return;
            }
            try {
                gl.makeCurrentOffscreen();
                texture.updateTexImage();
                long t = texture.getTimestamp();
                texture.getTransformMatrix(texMatrix);
                long now = System.nanoTime();
                lastFrameArrival = now;
                if (Math.abs(t - now) > 2_000_000_000L) {
                    t = now; // not a release time on the system clock (e.g. a frame shown while paused)
                }
                if (!formatChecked && !checkFormat()) {
                    return;
                }
                takeFrame(t);
                if (!callbackPosted) {
                    callbackPosted = true;
                    Choreographer.getInstance().postFrameCallback(this);
                }
            } catch (Throwable e) {
                Log.w(TAG, "frame dropped: " + e);
            }
        }

        /** Hands HDR / protected / >1080p / already-smooth video straight back to the player. */
        private boolean checkFormat() {
            r5.q f = videoFormat(player);
            if (f == null) {
                return true; // not known yet; check again on the next frame
            }
            formatChecked = true;
            int transfer = f.E == null ? -1 : f.E.c;
            String why = FrameTiming.passThroughReason(f.v, f.w, f.z, transfer, f.s != null, mode);
            if (why != null) {
                passThrough(why, false);
                return false;
            }
            return true;
        }

        private void takeFrame(long t) {
            r5.q f = videoFormat(player);
            int w = f != null && f.v > 0 ? f.v : 1920;
            int h = f != null && f.w > 0 ? f.w : 1080;
            w = Math.min(w, FrameTiming.MAX_WIDTH);
            h = Math.min(h, FrameTiming.MAX_HEIGHT);
            boolean motion = mode == FrameTiming.MOTION;
            // drop frames that are older than this one (a seek) and make room
            while (count > 0 && ring[count - 1].ts >= t) {
                count--;
            }
            if (count == RING) {
                System.arraycopy(ring, 1, ring, 0, RING - 1);
                count--;
            }
            FrameGenGl.Frame slot = spare();
            if (slot.rgba == 0 || slot.w != w || slot.h != h) {
                slot.free();
                slot.allocate(w, h, motion);
            }
            gl.takeFrame(oesTex, texMatrix, slot, motion);
            slot.ts = t;
            slot.seq = ++seq;
            slot.hasVec = false;
            if (motion && count > 0) {
                FrameGenGl.Frame prev = ring[count - 1];
                if (prev.w == w && prev.h == h && prev.seq == slot.seq - 1
                        && t - prev.ts <= FrameTiming.MAX_INTERVAL_NS) {
                    ensureScratch(w, h);
                    gl.estimateMotion(prev, slot, tmpA, tmpB, light);
                }
            }
            ring[count++] = slot;
            for (int i = 0; i < count; i++) {
                ts[i] = ring[i].ts;
            }
            long interval = FrameTiming.typicalInterval(ts, count);
            if (count == RING && interval > 0 && interval < FrameTiming.minInterval(mode)) {
                passThrough("already " + Math.round(1e9 / interval) + " fps", false);
                return;
            }
            boolean was = interpolating;
            interpolating = interval == 0 || FrameTiming.interpolates(interval, mode);
            if (was != interpolating || seq == 1) {
                Log.i(TAG, interpolating ? "generating frames" : "no in-between frames (" + interval / 1000 + " us/frame)");
                FpsOverlay.report(player, interpolating ? working() : "not needed at this frame rate");
            }
            setCounted(interpolating);
        }

        private final List<FrameGenGl.Frame> pool = new ArrayList<>();

        private FrameGenGl.Frame spare() {
            outer:
            for (FrameGenGl.Frame f : pool) {
                for (int i = 0; i < count; i++) {
                    if (ring[i] == f) {
                        continue outer;
                    }
                }
                return f;
            }
            FrameGenGl.Frame f = new FrameGenGl.Frame();
            pool.add(f);
            return f;
        }

        private void ensureScratch(int w, int h) {
            int vw = FrameGenGl.div(w, 16);
            int vh = FrameGenGl.div(h, 16);
            if (tmpA == 0 || vw != vecW || vh != vecH) {
                FrameGenGl.deleteTextures(tmpA, tmpB);
                tmpA = FrameGenGl.texture(vw, vh, false, null);
                tmpB = FrameGenGl.texture(vw, vh, false, null);
                vecW = vw;
                vecH = vh;
            }
        }

        @Override
        public void doFrame(long frameTimeNanos) {
            callbackPosted = false;
            if (released || gl == null || count == 0) {
                return;
            }
            try {
                if (lastVsync != 0 && interpolating) {
                    long gap = frameTimeNanos - lastVsync;
                    int skipped = (int) Math.max(0, Math.round((double) gap / periodNs) - 1);
                    if (skipped < 30) { // longer gaps are pauses or the app in the background
                        vsyncs += 1 + skipped;
                        missed += skipped;
                        refreshes += 1 + skipped;
                        missedRefreshes += skipped;
                    }
                    if (FrameTiming.tooSlow(missed, vsyncs)) {
                        if (mode == FrameTiming.MOTION && !light && gl.motionLight) {
                            light = true; // try the light version before giving up
                            vsyncs = 0;
                            missed = 0;
                            Log.i(TAG, "GPU falling behind: switching to light motion interpolation");
                            FpsOverlay.report(player, working());
                        } else {
                            passThrough("the GPU couldn't keep up", true);
                            return;
                        }
                    }
                    if (vsyncs >= 240) {
                        vsyncs /= 2;
                        missed /= 2;
                    }
                }
                lastVsync = frameTimeNanos;
                long target = frameTimeNanos + 2 * periodNs;
                float t = FrameTiming.pick(ts, count, target, idx);
                FrameGenGl.Frame a = ring[idx[0]];
                FrameGenGl.Frame b = idx[1] >= 0 ? ring[idx[1]] : null;
                if (b != null && (b.seq != a.seq + 1 || b.ts - a.ts > FrameTiming.MAX_INTERVAL_NS)) {
                    b = null; // a dropped frame or a seek in between: don't interpolate across the gap
                }
                if (!gl.makeCurrentWindow()) {
                    return;
                }
                int w = gl.windowSize(0);
                int h = gl.windowSize(1);
                gl.output(0, w, h, a, b, t, interpolating ? mode : FrameTiming.OFF);
                if (!gl.present(target)) {
                    Log.w(TAG, "window gone");
                    return;
                }
                presents++;
                // keep going while frames still arrive; when paused, stop after the last one is shown
                boolean waiting = b != null || System.nanoTime() - lastFrameArrival < 500_000_000L;
                if (waiting) {
                    callbackPosted = true;
                    Choreographer.getInstance().postFrameCallback(this);
                }
            } catch (Throwable e) {
                Log.w(TAG, "draw failed: " + e);
            }
        }

        private String working() {
            return light ? "working (light)" : "working";
        }

        /** Stops drawing and gives the real surface back to the player. */
        private void passThrough(final String why, boolean tellUser) {
            Log.i(TAG, "playing without frame generation: " + why);
            FpsOverlay.report(player, (tellUser ? "stopped: " : "not used: ") + why);
            setCounted(false);
            gl.detachWindow(); // the decoder can only connect once the window is free
            PASS_THROUGH.add(real);
            final Object pl = player;
            final Surface out = real;
            Looper looper = playerLooper(pl);
            new Handler(looper).post(() -> {
                try {
                    ((d6.g0) pl).T(out);
                } catch (Throwable t) {
                    Log.w(TAG, "could not hand the surface back: " + t);
                }
            });
            if (tellUser) {
                final Context app = app();
                if (app != null) {
                    new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app,
                            "Frame generation turned off for this video: " + why, Toast.LENGTH_LONG).show());
                }
            }
        }

        /** Every 2 s: once the real surface is gone (player closed without detaching), shut down. */
        private void watchSurface() {
            if (released) {
                return;
            }
            periodNs = (long) (1e9 / currentRefreshRate());
            if (!real.isValid()) {
                synchronized (PIPES) {
                    PIPES.remove(real);
                }
                release();
                return;
            }
            handler.postDelayed(this::watchSurface, 2000);
        }

        private void setCounted(boolean on) {
            synchronized (FrameGen.class) {
                if (on && !counted) {
                    activePipes++;
                    counted = true;
                } else if (!on && counted) {
                    activePipes--;
                    counted = false;
                }
            }
        }

        /** Frees everything; waits briefly so the window is released before the surface goes away. */
        void release() {
            if (released) {
                return;
            }
            released = true;
            setCounted(false);
            final CountDownLatch done = new CountDownLatch(1);
            boolean posted = handler.post(() -> {
                tearDown();
                done.countDown();
            });
            if (posted && Looper.myLooper() != thread.getLooper()) {
                try {
                    done.await(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            thread.quitSafely();
        }

        private void tearDown() {
            try {
                Choreographer.getInstance().removeFrameCallback(this);
            } catch (Throwable ignored) {
                // no choreographer on this thread
            }
            if (gl != null) {
                try {
                    gl.makeCurrentOffscreen();
                    for (FrameGenGl.Frame f : pool) {
                        f.free();
                    }
                    FrameGenGl.deleteTextures(tmpA, tmpB, oesTex);
                } catch (Throwable ignored) {
                    // context already lost
                }
                gl.release();
                gl = null;
            }
            if (texture != null) {
                texture.release();
                texture = null;
            }
            if (input != null) {
                input.release();
            }
        }
    }

    /** The video renderer's current format (Media3 MediaCodecRenderer: input, codec input, output format). */
    static r5.q videoFormat(Object player) {
        try {
            for (Object r : ((d6.g0) player).g) {
                if (r instanceof m6.s && r instanceof v6.k) {
                    m6.s s = (m6.s) r;
                    return s.Z != null ? s.Z : (s.j0 != null ? s.j0 : s.a0);
                }
            }
        } catch (Throwable t) {
            // renderers not readable
        }
        return null;
    }

    static Looper playerLooper(Object player) {
        try {
            Looper l = ((d6.g0) player).t;
            if (l != null) {
                return l;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return Looper.getMainLooper();
    }
}
