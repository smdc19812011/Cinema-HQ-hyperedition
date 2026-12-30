package com.chq.fix;

import android.content.res.Resources;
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
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

import com.app.mlounge.data.remote.api.TmdbApi;
import com.app.mlounge.data.remote.model.TmdbMovie;
import com.app.mlounge.data.remote.model.TmdbPagedResponse;

/**
 * Netflix-style rows on the Movies page: Trending Now, Most Popular and New Releases above the
 * page's own (filterable) Movies row. The rows reuse the page's own row and card composables, so
 * cards look, focus and open exactly like the ones already there.
 *
 * The page normally has room for one row, so while the rows are on screen the page frame
 * (sb/x.e) is told to lift its one-row height cap and to hide its separate "Movies" caption (it
 * is drawn here instead); and once the rows are scrolled down past the first one the banner is
 * hidden, so about three rows fit on a TV. Scrolling back up brings the banner back.
 */
public final class Rows {
    private Rows() {}

    static final String TAG = "CHQRows";
    static final String[] TITLES = {"Trending Now", "Most Popular", "New Releases"};
    /** Pages fetched per row (20 titles each). */
    static final int PAGES = 2;
    /** Days back that still count as a new release. */
    static final int NEW_DAYS = 60;
    /** Scroll distance (dp) after which the banner is hidden: most of the first row has scrolled
     *  away, so coming back up to the first row (and on to the filters) brings the banner back. */
    static final float COLLAPSE_DP = 100f;
    /** The frame's caption slot sits this far above its row slot (dp); the rows start there. */
    static final float CAPTION_LIFT = 36f;
    /** Gap between the frame's banner and its row slot when filters are shown (dp). */
    static final float ROW_TOP = 92f;
    static final float NO_CAP = 10000f;
    static final long RETRY_MS = 60_000L;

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
    /** The scroll state (u.u1) of the rows while they are on screen; null when they're not. */
    static volatile Cell active;
    /** How far a scroll state is scrolled, in pixels. */
    static java.util.function.ToIntFunction<Object> scrolled = s -> ((u.u1) s).a.g();

    static synchronized Cell data() {
        if (data == null) data = cell();
        return data;
    }

    static synchronized Cell activeCell() {
        if (active == null) active = cell();
        return active;
    }

    static volatile boolean loading;
    static volatile long failedAt;

    static final Function0 NO_MORE = () -> kotlin.Unit.INSTANCE;

    // ---------------------------------------------------------------- page frame hooks (sb/x.e)

    /** The Movies page's layout (nc/a), as handed to the page frame; set by bc/a.e. */
    static volatile Object moviesLayout;
    /** Top of the row slot (dp, in the frame) as last laid out for the Movies page. */
    static volatile float rowTop = Float.NaN;

    /** bc/a.e: remembers which layout is the Movies page's, so the frame hooks act only there. */
    public static nc.a moviesLayout(nc.a layout) {
        moviesLayout = layout;
        return layout;
    }

    /** Whether the frame being drawn is the Movies page with its rows loaded. */
    static boolean on(Object layout) {
        return layout != null && layout == moviesLayout && data().get() != null;
    }

    /** How far the banner's height moves the sections below it up when it's hidden. */
    static float shift(nc.a layout) {
        nc.c hero = layout == null ? null : layout.a;
        if (hero != null) return hero.d;
        try {
            return mc.b.b().i;
        } catch (Throwable t) {
            return 220f;
        }
    }

    static Object active() {
        return activeCell().get();
    }

    static boolean collapsed() {
        Object s = active();
        return s != null && scrolled.applyAsInt(s) > COLLAPSE_DP * density();
    }

    static float density() {
        try {
            return Resources.getSystem().getDisplayMetrics().density;
        } catch (Throwable t) {
            return 2f;
        }
    }

    /** Row slot: its one-row height cap lifted, and moved up when the banner is hidden. */
    public static nc.c rowRect(nc.a layout, nc.c r) {
        if (r == null || !on(layout)) return r;
        float y = r.b - (collapsed() ? shift(layout) : 0f);
        rowTop = y;
        return new nc.c(r.a, y, r.c, NO_CAP);
    }

    /** Filter chips: moved up when the banner is hidden. */
    public static nc.c filtersRect(nc.a layout, nc.c r) {
        if (r == null || !on(layout) || !collapsed()) return r;
        return new nc.c(r.a, r.b - shift(layout), r.c, r.d);
    }

    /** Whether the frame draws its banner. */
    public static boolean hero(Function2 f, nc.a layout) {
        return f != null && !(on(layout) && collapsed());
    }

    /** Whether the frame draws its caption ("Movies"); with the rows, they draw it themselves. */
    public static boolean caption(Function2 f, nc.a layout) {
        return f != null && !on(layout);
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
        u.u1 scroll = u.n.l(c);
        Object mount = c.P();
        if (mount == b1.p.a) {
            mount = new Mount(scroll);
            c.j0(mount);
        }
        float slot = Float.isNaN(rowTop) ? shift(null) + ROW_TOP : rowTop;
        float top = slot - CAPTION_LIFT;
        p1.r m = a0.c.o(p1.o.b, 0f, -CAPTION_LIFT);
        m = m.d(a0.f2.c);
        m = a0.c.u(m, 0f, 0f, 0f, top, 0);
        m = u.n.m(m, scroll, true);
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

    /** Marks the rows as on screen while they're in the composition. */
    static final class Mount implements b1.o2 {
        final Object scroll;

        Mount(Object scroll) {
            this.scroll = scroll;
        }

        @Override
        public void c() { // remembered
            activeCell().set(scroll);
        }

        @Override
        public void b() { // forgotten
            if (activeCell().get() == scroll) activeCell().set(null);
        }

        @Override
        public void a() { // abandoned
        }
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
