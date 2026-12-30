package com.chq.fix;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.CoroutineSingletons;
import android.os.Handler;
import android.os.Looper;

import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

import com.app.mlounge.data.remote.api.TmdbApi;
import com.app.mlounge.data.remote.model.TmdbMovie;
import com.app.mlounge.data.remote.model.TmdbPagedResponse;

/**
 * Netflix-style rows on the Movies page: Trending Now, Most Popular and New Releases above the
 * page's own (filterable) Movies row. The rows reuse the page's own row and card composables, so
 * cards look, focus and open exactly like the ones already there.
 *
 * With no skin layout installed (always, since v6.8) the page is a plain column of banner, filters,
 * caption and row. The whole column scrolls (page), so the banner moves off the top as you go
 * down; and once the rows have loaded the column's own "Movies" caption is left out (caption),
 * because the rows draw it above the Movies row instead.
 */
public final class Rows {
    private Rows() {}

    static final String TAG = "CHQRows";
    static final String[] TITLES = {"Trending Now", "Most Popular", "New Releases"};
    /** Pages fetched per row (20 titles each). */
    static final int PAGES = 2;
    /** Days back that still count as a new release. */
    static final int NEW_DAYS = 60;
    /** Space under the last row (dp). */
    static final float BOTTOM = 24f;
    static final long RETRY_MS = 60_000L;
    /** The glide to the top: at most this many frames. */
    static final int GLIDE_STEPS = 24;
    static final long FRAME_MS = 16L;

    static final int GROUP_CAPTION = 0x4d515229;
    static final int GROUP_PLAIN = 0x4d515230;
    static final int GROUP_ROWS = 0x4d515231;
    static final int GROUP_ROW = 0x4d515240;

    /** A value the page redraws on: Compose snapshot state on the device (made on first use). */
    interface Cell {
        Object get();

        void set(Object v);
    }

    static Cell cell() {
        b1.g1 state = b1.k.m(null);
        return new Cell() {
            @Override
            public Object get() {
                return state.getValue();
            }

            @Override
            public void set(Object v) {
                state.setValue(v);
            }
        };
    }

    /** The three lists once loaded (List of List of TmdbMovie); null until then. */
    static volatile Cell data;

    static synchronized Cell data() {
        if (data == null) data = cell();
        return data;
    }

    static volatile boolean loading;
    static volatile long failedAt;

    static final Function0 NO_MORE = () -> kotlin.Unit.INSTANCE;

    // ---------------------------------------------------------------- the page (bc/a.e)

    /** The Movies page's column: its modifier plus vertical scrolling. */
    public static p1.r page(p1.r modifier, b1.u c) {
        u.u1 state = u.n.l(c);
        scroll = state;
        return u.n.m(modifier, state, true);
    }

    /** The Movies page's scroll state while it (or the last one shown) exists. */
    static volatile u.u1 scroll;
    static boolean playFocused;

    /**
     * Called as the banner's Play button draws. Focusing it with the remote only scrolls far enough to
     * show the button, leaving the banner's title cut off, so glide the rest of the way to the top.
     */
    static void bannerPlay(boolean focused) {
        boolean gained = focused && !playFocused;
        playFocused = focused;
        u.u1 state = scroll;
        if (gained && state != null) glide(new Handler(Looper.getMainLooper()), state, GLIDE_STEPS);
    }

    static void glide(Handler h, u.u1 state, int steps) {
        h.postDelayed(() -> {
            int left = state.a.g();
            if (!playFocused || left <= 0) return;
            state.e(-(float) step(left, steps));
            if (steps > 1) glide(h, state, steps - 1);
        }, FRAME_MS);
    }

    /** Pixels to move this frame: a quarter of what's left (easing out), all of it on the last one. */
    static int step(int left, int steps) {
        return steps <= 1 ? left : Math.min(left, Math.max(4, left / 4));
    }

    /** The page's own "Movies" caption: drawn only until the rows (which draw it) have loaded. */
    public static void caption(j1.o caption, b1.u c, Object changed) {
        c.a0(GROUP_CAPTION);
        if (data().get() == null) ((kotlin.jvm.functions.Function2) (Object) caption).invoke(c, changed);
        c.p(false);
    }

    // ---------------------------------------------------------------- the rows (bc/y, Movies)

    /**
     * Replaces the Movies page's single row call (vd/g.d, same arguments, plus the page model).
     * Until the rows have loaded, or on any other page, it is just the original call.
     */
    public static void movies(Object vm, List list, Function1 key, p1.r mod, float w, float h,
                              Function0 more, int i6, a0.t1 pad, j1.o item, b1.u c, int changed,
                              int defaults) {
        List rows = vm instanceof oc.t0 ? rows((oc.t0) vm) : null;
        if (rows == null) {
            c.a0(GROUP_PLAIN);
            vd.g.d(list, key, mod, w, h, more, i6, pad, item, c, changed, defaults);
            c.p(false);
            return;
        }
        c.a0(GROUP_ROWS);
        p1.r m = a0.c.u(a0.f2.a, 0f, 0f, 0f, BOTTOM, 0);
        column(m, c, () -> {
            for (int i = 0; i < rows.size() && i < TITLES.length; i++) {
                List r = (List) rows.get(i);
                c.a0(GROUP_ROW + i);
                if (r != null && !r.isEmpty()) {
                    vd.g.e(TITLES[i], null, c, 0);
                    vd.g.d(r, key, mod, w, h, NO_MORE, i6, pad, item, c, changed, defaults);
                }
                c.p(false);
            }
            vd.g.e(a.b.q0(0x7f12024c, c), null, c, 0);
            vd.g.d(list, key, mod, w, h, more, i6, pad, item, c, changed, defaults);
        });
        c.p(false);
    }

    /** A Column (top-aligned, start-aligned), emitted the way the compiled app code does it. */
    static void column(p1.r modifier, b1.u c, Runnable children) {
        a0.x policy = a0.w.a(a0.i.c, p1.c.m, c, 0);
        int hash = Long.hashCode(c.T);
        j1.s locals = c.l();
        p1.r m = p1.a.c(c, modifier);
        c.d0();
        if (c.S) {
            c.k(o2.i.b);
        } else {
            c.m0();
        }
        b1.k.r(c, policy, o2.i.f);
        b1.k.r(c, locals, o2.i.e);
        b1.k.l(c, Integer.valueOf(hash), o2.i.g);
        b1.k.o(c, o2.i.h);
        b1.k.r(c, m, o2.i.d);
        children.run();
        c.p(true);
    }

    // ---------------------------------------------------------------- data

    /** The loaded rows (read in composition so the page redraws when they arrive). */
    static List rows(oc.t0 vm) {
        Object v = data().get();
        if (v == null) load(vm);
        return v instanceof List ? (List) v : null;
    }

    static void load(oc.t0 vm) {
        if (loading) return;
        if (failedAt != 0 && System.currentTimeMillis() - failedAt < RETRY_MS) return;
        TmdbApi api;
        try {
            api = vm.b.a;
        } catch (Throwable t) {
            return;
        }
        if (api == null) return;
        loading = true;
        Thread t = new Thread(() -> {
            try {
                List out = fetch(api);
                if (out != null) {
                    data().set(out);
                    failedAt = 0;
                } else {
                    failedAt = System.currentTimeMillis();
                }
            } catch (Throwable e) {
                failedAt = System.currentTimeMillis();
                Log.w(TAG, "rows failed: " + e);
            } finally {
                loading = false;
            }
        }, "chq-rows");
        t.setDaemon(true);
        t.start();
    }

    /** The three lists, or null if none of them loaded. */
    static List fetch(TmdbApi api) {
        String today = day(0);
        String since = day(-NEW_DAYS);
        List trending = new ArrayList(), popular = new ArrayList(), fresh = new ArrayList();
        Set<Integer> a = new HashSet<>(), b = new HashSet<>(), n = new HashSet<>();
        for (int page = 1; page <= PAGES; page++) {
            final int p = page;
            add(trending, a, call(k -> api.getTrendingMovies(p, k)));
            add(popular, b, call(k -> api.discoverMovies(p, "popularity.desc", null, null, false,
                    null, null, null, null, null, k)));
            add(fresh, n, call(k -> api.discoverMovies(p, "popularity.desc", null, null, false,
                    since, today, null, null, null, k)));
        }
        if (trending.isEmpty() && popular.isEmpty() && fresh.isEmpty()) return null;
        List out = new ArrayList();
        out.add(Collections.unmodifiableList(trending));
        out.add(Collections.unmodifiableList(popular));
        out.add(Collections.unmodifiableList(fresh));
        return Collections.unmodifiableList(out);
    }

    /** Adds a page's movies, skipping repeats (a row can't show the same title twice). */
    static void add(List into, Set<Integer> seen, Object page) {
        if (!(page instanceof TmdbPagedResponse)) return;
        List results = ((TmdbPagedResponse) page).b();
        if (results == null) return;
        for (Object o : results) {
            if (o instanceof TmdbMovie && seen.add(((TmdbMovie) o).b())) into.add(o);
        }
    }

    static String day(int offset) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, offset);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.getTime());
    }

    interface Suspend {
        Object run(Continuation k);
    }

    /** Runs one of the TMDB client's suspend calls on this thread; null on failure. */
    static Object call(Suspend s) {
        CountDownLatch done = new CountDownLatch(1);
        Object[] box = new Object[1];
        Continuation k = new Continuation() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object result) {
                box[0] = result;
                done.countDown();
            }
        };
        try {
            Object r = s.run(k);
            if (r == CoroutineSingletons.COROUTINE_SUSPENDED) {
                if (!done.await(20, TimeUnit.SECONDS)) return null;
                r = box[0];
            }
            return r instanceof kotlin.Result.Failure ? null : r;
        } catch (Throwable t) {
            Log.w(TAG, "call failed: " + t);
            return null;
        }
    }
}
