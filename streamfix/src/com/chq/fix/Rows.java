package com.chq.fix;

import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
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
 * Netflix-style rows on the Movies page, above the page's own (filterable) Movies row. Rankings come
 * from several places (Charts, plus TMDB) and a film is shown in one row only; TMDB supplies the
 * artwork and details. The lists are kept on disk for a few hours. The rows reuse the page's own row and card composables, so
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
    /** The rows, top to bottom. */
    static final String[] TITLES = {"Trending Now", "Most Popular", "New Releases", "Top 10 on Netflix",
            "Box Office"};
    static final int TRENDING = 0, POPULAR = 1, FRESH = 2, NETFLIX = 3, BOX_OFFICE = 4;
    /** TMDB pages fetched per list (20 titles each). */
    static final int PAGES = 3;
    /** Films in a row, and how many ranked ones to look up on TMDB to fill it. */
    static final int ROW = 20, TRY = 28;
    /** Days back that still count as a new release. */
    static final int NEW_DAYS = 90;
    /** How long the lists are good for: normally, and when most charts couldn't be reached. */
    static final long FRESH_MS = 6 * 3600_000L, PARTIAL_MS = 30 * 60_000L;
    /** Older lists than this aren't shown while new ones load. */
    static final long KEEP_MS = 7 * 24 * 3600_000L;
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

    /** The lists once loaded (List of List of TmdbMovie, in TITLES order); null until then. */
    static volatile Cell data;

    static synchronized Cell data() {
        if (data == null) data = cell();
        return data;
    }

    /** When the lists on show stop being good. */
    static volatile long staleAt;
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
            vd.g.d(unseen((oc.t0) vm, list, rows), key, mod, w, h, more, i6, pad, item, c, changed, defaults);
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
        if (v == null || System.currentTimeMillis() > staleAt) load(vm);
        return v instanceof List ? (List) v : null;
    }

    static void load(oc.t0 vm) {
        if (loading) return;
        if (failedAt != 0 && System.currentTimeMillis() - failedAt < RETRY_MS) return;
        TmdbApi api;
        File saved;
        try {
            api = vm.b.a;
            saved = new File(vm.f.getCacheDir(), "chq-rows.json");
        } catch (Throwable t) {
            return;
        }
        if (api == null) return;
        loading = true;
        Thread t = new Thread(() -> {
            try {
                if (data().get() == null && restore(saved, System.currentTimeMillis())) return;
                FutureTask<Charts> loading = new FutureTask<>(Charts::load);
                new Thread(loading, "chq-charts").start();
                Tmdb tmdb = new Tmdb(api);
                Charts charts = loading.get();
                List out = fetch(api, tmdb, charts);
                if (out != null) {
                    long until = System.currentTimeMillis() + (charts.loaded() >= 4 ? FRESH_MS : PARTIAL_MS);
                    staleAt = until;
                    failedAt = 0;
                    save(saved, out, until);
                    show(out);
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

    /** First lists: straight away. New lists over old ones: only while the page is at its top, so
     * nothing changes under someone who is browsing the rows. */
    static void show(List rows) {
        if (data().get() == null) {
            data().set(rows);
            return;
        }
        Handler h = new Handler(Looper.getMainLooper());
        h.post(new Runnable() {
            @Override
            public void run() {
                u.u1 state = scroll;
                if (state == null || state.a.g() == 0) data().set(rows);
                else h.postDelayed(this, 2000);
            }
        });
    }

    /** TMDB's own lists: trending this week, most popular, and most popular of the last NEW_DAYS. */
    static final class Tmdb {
        final List<TmdbMovie> trending, popular, fresh;

        Tmdb(TmdbApi api) throws Exception {
            String today = day(0), since = day(-NEW_DAYS);
            ExecutorService pool = Executors.newFixedThreadPool(3);
            try {
                Future<List<TmdbMovie>> a = pool.submit(() -> pages(p -> k -> api.getTrendingMovies(p, k)));
                Future<List<TmdbMovie>> b = pool.submit(() -> pages(p -> k -> api.discoverMovies(p, "popularity.desc",
                        null, null, false, null, null, null, null, null, k)));
                Future<List<TmdbMovie>> c = pool.submit(() -> pages(p -> k -> api.discoverMovies(p, "popularity.desc",
                        null, null, false, since, today, null, null, null, k)));
                trending = a.get();
                popular = b.get();
                fresh = c.get();
            } finally {
                pool.shutdownNow();
            }
        }

        interface Page {
            Suspend get(int page);
        }

        private static List<TmdbMovie> pages(Page source) {
            List<TmdbMovie> out = new ArrayList<>();
            Set<Integer> seen = new HashSet<>();
            for (int p = 1; p <= PAGES; p++) add(out, seen, call(source.get(p)));
            return out;
        }
    }

    /**
     * The rows (in TITLES order), or null if there is nothing to show. The two real charts are kept
     * whole; the blended rows leave out what is already in a chart or in a row above them.
     */
    static List fetch(TmdbApi api, Tmdb tmdb, Charts charts) {
        String today = day(0), since = day(-NEW_DAYS);
        List<TmdbMovie> trending = tmdb.trending, popular = tmdb.popular, fresh = tmdb.fresh;
        Map<Integer, TmdbMovie> known = new ConcurrentHashMap<>();
        for (List<TmdbMovie> l : Arrays.asList(trending, popular, fresh)) for (TmdbMovie m : l) known.put(m.b(), m);

        List<Charts.Pick> watched = Charts.blend(charts.week, charts.cinemeta, charts.apple);
        List<List<Charts.Pick>> want = new ArrayList<>(Collections.nCopies(TITLES.length, Collections.emptyList()));
        want.set(BOX_OFFICE, charts.boxOffice);
        want.set(NETFLIX, charts.netflix);
        want.set(TRENDING, Charts.blend(charts.watching, picks(trending)));
        want.set(POPULAR, watched.isEmpty() ? picks(popular) : watched);
        want.set(FRESH, Charts.blend(charts.apple, charts.cinemeta, charts.week, picks(fresh)));

        ExecutorService pool = Executors.newFixedThreadPool(5);
        List[] out = new List[TITLES.length];
        Set<Integer> used = new HashSet<>();
        List<Charts.Pick> taken = new ArrayList<>();
        boolean any = false;
        try {
            for (int row : new int[]{BOX_OFFICE, NETFLIX, TRENDING, POPULAR, FRESH}) {
                boolean chart = row == BOX_OFFICE || row == NETFLIX;
                List<Future<TmdbMovie>> found = new ArrayList<>();
                for (Charts.Pick p : want.get(row)) {
                    if (found.size() == (row == FRESH ? 2 * TRY : TRY)) break; // many of those turn out too old
                    if (!chart && Charts.find(taken, p) >= 0) continue;
                    if (row == FRESH && p.year != 0 && p.year < Charts.number(since)) continue;
                    found.add(pool.submit(() -> match(api, p, known)));
                }
                List<TmdbMovie> movies = new ArrayList<>();
                Set<Integer> here = new HashSet<>();
                for (Future<TmdbMovie> f : found) {
                    TmdbMovie m = f.get();
                    if (m == null || movies.size() == ROW || (!chart && used.contains(m.b()))) continue;
                    if (row == FRESH && !between(m.f(), since, today)) continue;
                    if (here.add(m.b())) movies.add(m);
                }
                used.addAll(here);
                taken.addAll(picks(movies));
                out[row] = Collections.unmodifiableList(movies);
                any |= !movies.isEmpty();
                Log.i(TAG, TITLES[row] + ": " + movies.size() + " of " + want.get(row).size());
            }
        } catch (Exception e) {
            Log.w(TAG, "rows failed: " + e);
            return null;
        } finally {
            pool.shutdownNow();
        }
        return any ? Collections.unmodifiableList(Arrays.asList(out)) : null;
    }

    static boolean between(String date, String from, String to) {
        return date != null && date.length() == 10 && date.compareTo(from) >= 0 && date.compareTo(to) <= 0;
    }

    static List<Charts.Pick> picks(List<TmdbMovie> movies) {
        List<Charts.Pick> out = new ArrayList<>();
        for (TmdbMovie m : movies) out.add(new Charts.Pick(m.g(), Charts.number(m.f()), m.b(), null));
        return out;
    }

    /** The TMDB film a chart entry stands for: by TMDB id if the chart gave one, else by title and
     * year (a wrong film would be worse than a missing one). Null if there's no match or no art. */
    static TmdbMovie match(TmdbApi api, Charts.Pick p, Map<Integer, TmdbMovie> known) {
        TmdbMovie m = p.tmdb != 0 ? known.get(p.tmdb) : null;
        if (m == null) {
            Object page = call(k -> api.searchMovies(p.title, 1, false, k));
            List<TmdbMovie> results = new ArrayList<>();
            add(results, new HashSet<>(), page);
            String title = Charts.norm(p.title), today = day(0), recent = day(-2 * 365);
            for (TmdbMovie r : results) {
                boolean hit = p.tmdb != 0 ? r.b() == p.tmdb
                        : (Charts.norm(r.g()).equals(title) || Charts.norm(r.c()).equals(title))
                        && Charts.near(p.year, Charts.number(r.f()))
                        && r.f() != null && !r.f().isEmpty() && r.f().compareTo(today) <= 0;
                if (!hit) continue;
                if (m == null) m = r; // TMDB's best match
                if (p.tmdb != 0 || p.year != 0) break;
                if (r.f().compareTo(recent) >= 0) { // no year on the chart: a recent film of that name first
                    m = r;
                    break;
                }
            }
            // "Dr. Seuss' The Grinch" on a chart is just "The Grinch" on TMDB
            for (TmdbMovie r : results) {
                String t = Charts.norm(r.g());
                if (m != null || p.tmdb != 0) break;
                if (t.length() >= 8 && title.endsWith(t) && Charts.near(p.year, Charts.number(r.f()))
                        && r.f() != null && !r.f().isEmpty() && r.f().compareTo(today) <= 0) m = r;
            }
            if (m != null) known.put(m.b(), m);
        }
        return m == null || (m.a() == null && m.e() == null) ? null : m;
    }

    // ---------------------------------------------------------------- the page's own Movies row

    private static List lastList, lastRows, lastUnseen;

    /** The page's own row without the films already in a row above; everything once a filter is set. */
    static List unseen(oc.t0 vm, List list, List rows) {
        if (vm.s.getValue() != null || vm.w.getValue() != null || !"popularity.desc".equals(vm.u.getValue()))
            return list;
        if (list != lastList || rows != lastRows) {
            lastUnseen = without(list, rows);
            lastList = list;
            lastRows = rows;
        }
        return lastUnseen;
    }

    static List without(List list, List<List> rows) {
        Set<Integer> ids = new HashSet<>();
        for (List r : rows) if (r != null) for (Object m : r) ids.add(((TmdbMovie) m).b());
        List out = new ArrayList();
        for (Object m : list) if (!(m instanceof TmdbMovie) || !ids.contains(((TmdbMovie) m).b())) out.add(m);
        return out;
    }

    // ---------------------------------------------------------------- kept on disk

    static void save(File f, List<List> rows, long until) {
        JsonObject o = new JsonObject();
        o.addProperty("until", until);
        o.add("rows", JsonParser.parseString(new Gson().toJson(rows)));
        File tmp = new File(f.getPath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write(o.toString());
        } catch (IOException e) {
            Log.w(TAG, "rows not saved: " + e);
            return;
        }
        if (!tmp.renameTo(f)) Log.w(TAG, "rows not saved");
    }

    /** Shows the saved lists. True if they are still good, so nothing needs loading. */
    static boolean restore(File f, long now) {
        if (!f.exists()) return false;
        try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
            JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
            long until = o.get("until").getAsLong();
            if (now - until > KEEP_MS || until - now > FRESH_MS) return false; // too old, or the clock moved
            JsonArray saved = o.getAsJsonArray("rows");
            if (saved.size() != TITLES.length) return false;
            Gson gson = new Gson();
            List<List> rows = new ArrayList<>();
            for (JsonElement row : saved) {
                List<TmdbMovie> movies = new ArrayList<>();
                for (JsonElement m : row.getAsJsonArray()) movies.add(gson.fromJson(m, TmdbMovie.class));
                rows.add(Collections.unmodifiableList(movies));
            }
            staleAt = until;
            data().set(Collections.unmodifiableList(rows));
            return now <= until;
        } catch (Throwable t) {
            Log.w(TAG, "saved rows unreadable: " + t);
            return false;
        }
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
