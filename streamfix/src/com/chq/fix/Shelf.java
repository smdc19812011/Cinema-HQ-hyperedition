package com.chq.fix;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.app.mlounge.data.remote.api.TmdbApi;
import com.app.mlounge.data.remote.model.TmdbMovie;
import com.app.mlounge.data.remote.model.TmdbPagedResponse;
import com.app.mlounge.data.remote.model.TmdbTvShow;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

import kotlin.coroutines.Continuation;

/**
 * What the rows on a page (Rows) hold: MOVIES or SHOWS. Rankings come from several places (Charts,
 * plus TMDB) and a title is shown in one row only; TMDB supplies the artwork and details. The lists
 * are kept on disk for a few hours. Titles are the app's own TmdbMovie or TmdbTvShow objects.
 */
abstract class Shelf {
    static final String TAG = Rows.TAG;
    /** TMDB pages fetched per list (20 titles each). */
    static final int PAGES = 3;
    /** Titles in a row, and how many ranked ones to look up on TMDB to fill it. */
    static final int ROW = 20, TRY = 28;
    /** Days back that still count as new. */
    static final int NEW_DAYS = 90;
    /** How long the lists are good for: normally, and when most charts couldn't be reached. */
    static final long FRESH_MS = 6 * 3600_000L, PARTIAL_MS = 30 * 60_000L;
    /** Older lists than this aren't shown while new ones load. */
    static final long KEEP_MS = 7 * 24 * 3600_000L;
    static final long RETRY_MS = 60_000L;

    /** The rows, top to bottom. */
    final String[] titles;
    /** The name of the page's own row (a string of the app's). */
    final int heading;
    final Class<?> type;
    final String file;

    Shelf(Class<?> type, int heading, String file, String... titles) {
        this.type = type;
        this.heading = heading;
        this.file = file;
        this.titles = titles;
    }

    /** One row's ranking, in the order rows get to pick their titles. */
    static final class Want {
        final int row;
        final List<Charts.Pick> picks;
        /** A real chart: kept whole and in order, even if a title is in another chart too. */
        boolean chart;
        /** Only titles from the last NEW_DAYS. */
        boolean fresh;

        Want(int row, List<Charts.Pick> picks) {
            this.row = row;
            this.picks = picks;
        }

        Want chart() {
            chart = true;
            return this;
        }

        Want fresh() {
            fresh = true;
            return this;
        }
    }

    // ---------------------------------------------------------------- Movies

    static final int TRENDING = 0, POPULAR = 1, FRESH = 2, NETFLIX = 3, LAST = 4;

    static final Shelf MOVIES = new Shelf(TmdbMovie.class, 0x7f12024c, "chq-rows.json",
            "Trending Now", "Most Popular", "New Releases", "Top 10 on Netflix", "Box Office") {
        @Override
        TmdbApi api(Object vm) {
            return ((oc.t0) vm).b.a;
        }

        @Override
        boolean filtered(Object vm) {
            oc.t0 m = (oc.t0) vm;
            return m.s.getValue() != null || m.w.getValue() != null || !"popularity.desc".equals(m.u.getValue());
        }

        @Override
        Charts charts() {
            return Charts.movies();
        }

        @Override
        Object trending(TmdbApi api, int page, Continuation k) {
            return api.getTrendingMovies(page, k);
        }

        @Override
        Object popular(TmdbApi api, int page, Continuation k) {
            return api.discoverMovies(page, "popularity.desc", null, null, false, null, null, null, null, null, k);
        }

        @Override
        List fresh(TmdbApi api, String since, String today) {
            return pages(p -> k -> api.discoverMovies(p, "popularity.desc", null, null, false, since, today,
                    null, null, null, k));
        }

        @Override
        Object search(TmdbApi api, String title, Continuation k) {
            return api.searchMovies(title, 1, false, k);
        }

        @Override
        List<Want> wants(Charts c, Tmdb t) {
            List<Charts.Pick> watched = Charts.blend(c.week, c.cinemeta, c.apple);
            return Arrays.asList(
                    new Want(LAST, c.boxOffice).chart(),
                    new Want(NETFLIX, Charts.identify(c.netflix, c.watching, c.week, c.cinemeta)).chart(),
                    new Want(TRENDING, Charts.blend(c.watching, picks(t.trending))),
                    new Want(POPULAR, watched.isEmpty() ? picks(t.popular) : watched),
                    new Want(FRESH, Charts.then(Charts.blend(c.week, c.watching, c.cinemeta, c.apple), picks(t.fresh))).fresh());
        }
    };

    // ---------------------------------------------------------------- TV Shows

    static final Shelf SHOWS = new Shelf(TmdbTvShow.class, 0x7f120254, "chq-rows-tv.json",
            "Trending Now", "Most Popular", "New Shows", "Top 10 on Netflix", "Most Watched of All Time") {
        @Override
        TmdbApi api(Object vm) {
            return ((oc.b3) vm).b.a;
        }

        @Override
        boolean filtered(Object vm) {
            oc.b3 m = (oc.b3) vm;
            return m.x.getValue() != null || m.B.getValue() != null || !"popularity.desc".equals(m.z.getValue());
        }

        @Override
        Charts charts() {
            return Charts.shows();
        }

        @Override
        Object trending(TmdbApi api, int page, Continuation k) {
            return api.getTrendingTvShows(page, k);
        }

        @Override
        Object popular(TmdbApi api, int page, Continuation k) {
            return api.discoverTvShows(page, "popularity.desc", null, null, false, Rows.day(0), k);
        }

        /** This call can only ask for a whole year, so ask for the year(s) the period is in. */
        @Override
        List fresh(TmdbApi api, String since, String today) {
            List out = new ArrayList();
            for (int y = Charts.number(today); y >= Charts.number(since); y--) {
                final int year = y;
                for (Object o : pages(p -> k -> api.discoverTvShows(p, "popularity.desc", null, year, false, today, k)))
                    if (between(date(o), since, today)) out.add(o);
            }
            return out;
        }

        @Override
        Object search(TmdbApi api, String title, Continuation k) {
            return api.searchTvShows(title, 1, k);
        }

        @Override
        List<Want> wants(Charts c, Tmdb t) {
            List<Charts.Pick> watched = Charts.blend(c.week, c.cinemeta);
            return Arrays.asList(
                    new Want(NETFLIX, Charts.identify(c.netflix, c.watching, c.week, c.cinemeta, c.allTime)).chart(),
                    new Want(TRENDING, Charts.blend(c.watching, picks(t.trending))),
                    new Want(POPULAR, watched.isEmpty() ? picks(t.popular) : watched),
                    new Want(FRESH, Charts.then(Charts.blend(c.week, c.watching, c.cinemeta), picks(t.fresh))).fresh(),
                    new Want(LAST, c.allTime));
        }
    };

    abstract TmdbApi api(Object vm);

    /** Has a genre, year or other sort been picked on the page? */
    abstract boolean filtered(Object vm);

    abstract Charts charts();

    abstract Object trending(TmdbApi api, int page, Continuation k);

    abstract Object popular(TmdbApi api, int page, Continuation k);

    abstract List fresh(TmdbApi api, String since, String today);

    abstract Object search(TmdbApi api, String title, Continuation k);

    abstract List<Want> wants(Charts c, Tmdb t);

    // ---------------------------------------------------------------- one title (TmdbMovie or TmdbTvShow)

    static int id(Object o) {
        return o instanceof TmdbTvShow ? ((TmdbTvShow) o).d() : ((TmdbMovie) o).b();
    }

    static String title(Object o) {
        return o instanceof TmdbTvShow ? ((TmdbTvShow) o).e() : ((TmdbMovie) o).g();
    }

    static String original(Object o) {
        return o instanceof TmdbTvShow ? ((TmdbTvShow) o).i() : ((TmdbMovie) o).c();
    }

    /** Release or first air date ("2026-01-02"), or null. */
    static String date(Object o) {
        return o instanceof TmdbTvShow ? ((TmdbTvShow) o).b() : ((TmdbMovie) o).f();
    }

    static boolean art(Object o) {
        return o instanceof TmdbTvShow ? ((TmdbTvShow) o).a() != null || ((TmdbTvShow) o).k() != null
                : ((TmdbMovie) o).a() != null || ((TmdbMovie) o).e() != null;
    }

    static boolean between(String date, String from, String to) {
        return date != null && date.length() == 10 && date.compareTo(from) >= 0 && date.compareTo(to) <= 0;
    }

    static List<Charts.Pick> picks(List titles) {
        List<Charts.Pick> out = new ArrayList<>();
        for (Object o : titles) out.add(new Charts.Pick(title(o), Charts.number(date(o)), id(o), null));
        return out;
    }

    // ---------------------------------------------------------------- on the page

    /** The lists once loaded (List of List, in titles order); null until then. */
    volatile Rows.Cell data;
    /** When the lists on show stop being good. */
    volatile long staleAt;
    volatile boolean loading;
    volatile long failedAt;
    /** The page's scroll state while it (or the last one shown) exists. */
    volatile u.u1 scroll;

    synchronized Rows.Cell data() {
        if (data == null) data = Rows.cell();
        return data;
    }

    /** The loaded rows (read in composition so the page redraws when they arrive). */
    List rows(Object vm) {
        Object v = data().get();
        if (v == null || System.currentTimeMillis() > staleAt) load(vm);
        return v instanceof List ? (List) v : null;
    }

    void load(Object vm) {
        if (loading) return;
        if (failedAt != 0 && System.currentTimeMillis() - failedAt < RETRY_MS) return;
        TmdbApi api = api(vm);
        Context app = FrameGen.app();
        if (api == null || app == null) return;
        loading = true;
        Thread t = new Thread(() -> {
            try {
                File saved = new File(app.getCacheDir(), file);
                if (data().get() == null && restore(saved, System.currentTimeMillis())) return;
                FutureTask<Charts> reading = new FutureTask<>(this::charts);
                new Thread(reading, "chq-charts").start();
                Tmdb tmdb = new Tmdb(this, api);
                Charts charts = reading.get();
                List out = fetch(api, tmdb, charts);
                if (out != null) {
                    long until = System.currentTimeMillis() + (charts.mostLoaded() ? FRESH_MS : PARTIAL_MS);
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
    void show(List rows) {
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

    private List lastList, lastRows, lastUnseen;

    /** The page's own row without the titles already in a row above; everything once a filter is set. */
    List unseen(Object vm, List list, List rows) {
        if (filtered(vm)) return list;
        if (list != lastList || rows != lastRows) {
            lastUnseen = without(list, rows);
            lastList = list;
            lastRows = rows;
        }
        return lastUnseen;
    }

    List without(List list, List<List> rows) {
        Set<Integer> ids = new HashSet<>();
        for (List r : rows) if (r != null) for (Object o : r) ids.add(id(o));
        List out = new ArrayList();
        for (Object o : list) if (!type.isInstance(o) || !ids.contains(id(o))) out.add(o);
        return out;
    }

    // ---------------------------------------------------------------- filling the rows

    /** TMDB's own lists: trending this week, most popular, and most popular of the last NEW_DAYS. */
    static final class Tmdb {
        final List trending, popular, fresh;

        Tmdb(Shelf s, TmdbApi api) throws Exception {
            ExecutorService pool = Executors.newFixedThreadPool(3);
            try {
                Future<List> a = pool.submit(() -> s.pages(p -> k -> s.trending(api, p, k)));
                Future<List> b = pool.submit(() -> s.pages(p -> k -> s.popular(api, p, k)));
                Future<List> c = pool.submit(() -> s.fresh(api, Rows.day(-NEW_DAYS), Rows.day(0)));
                trending = a.get();
                popular = b.get();
                fresh = c.get();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    interface Page {
        Rows.Suspend get(int page);
    }

    List pages(Page source) {
        List out = new ArrayList();
        Set<Integer> seen = new HashSet<>();
        for (int p = 1; p <= PAGES; p++) add(out, seen, Rows.call(source.get(p)));
        return out;
    }

    /** Adds a page's titles, skipping repeats (a row can't show the same one twice). */
    void add(List into, Set<Integer> seen, Object page) {
        if (!(page instanceof TmdbPagedResponse)) return;
        List results = ((TmdbPagedResponse) page).b();
        if (results == null) return;
        for (Object o : results) if (type.isInstance(o) && seen.add(id(o))) into.add(o);
    }

    /**
     * The rows (in titles order), or null if there is nothing to show. Real charts are kept whole;
     * the other rows leave out what is already in a chart or in a row that picked before them, and
     * anything that isn't out yet.
     */
    List fetch(TmdbApi api, Tmdb tmdb, Charts charts) {
        String today = Rows.day(0), since = Rows.day(-NEW_DAYS);
        Map<Integer, Object> known = new ConcurrentHashMap<>();
        for (List l : new List[]{tmdb.trending, tmdb.popular, tmdb.fresh}) for (Object o : l) known.put(id(o), o);
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List[] out = new List[titles.length];
        Set<Integer> used = new HashSet<>();
        List<Charts.Pick> taken = new ArrayList<>();
        boolean any = false;
        try {
            for (Want w : wants(charts, tmdb)) {
                List<Future<Object>> found = new ArrayList<>();
                for (Charts.Pick p : w.picks) {
                    if (found.size() == (w.fresh ? 2 * TRY : TRY)) break; // many of those turn out too old
                    if (!w.chart && Charts.find(taken, p) >= 0) continue;
                    if (w.fresh && p.year != 0 && p.year < Charts.number(since)) continue;
                    found.add(pool.submit(() -> match(api, p, known)));
                }
                List row = new ArrayList();
                Set<Integer> here = new HashSet<>();
                for (Future<Object> f : found) {
                    Object o = f.get();
                    if (o == null || row.size() == ROW) continue;
                    if (!w.chart && (used.contains(id(o)) || !between(date(o), w.fresh ? since : "", today))) continue;
                    if (here.add(id(o))) row.add(o);
                }
                used.addAll(here);
                taken.addAll(picks(row));
                out[w.row] = Collections.unmodifiableList(row);
                any |= !row.isEmpty();
                Log.i(TAG, titles[w.row] + ": " + row.size() + " of " + w.picks.size());
            }
        } catch (Exception e) {
            Log.w(TAG, "rows failed: " + e);
            return null;
        } finally {
            pool.shutdownNow();
        }
        return any ? Collections.unmodifiableList(Arrays.asList(out)) : null;
    }

    /** The TMDB title a chart entry stands for: by TMDB id if the chart gave one, else by title and
     * year (a wrong one would be worse than a missing one). Null if there's no match or no art. */
    Object match(TmdbApi api, Charts.Pick p, Map<Integer, Object> known) {
        Object m = p.tmdb != 0 ? known.get(p.tmdb) : null;
        if (m == null) {
            List results = new ArrayList();
            add(results, new HashSet<>(), Rows.call(k -> search(api, p.title, k)));
            String name = Charts.norm(p.title), today = Rows.day(0), recent = Rows.day(-2 * 365);
            for (Object r : results) {
                boolean hit = p.tmdb != 0 ? id(r) == p.tmdb
                        : (Charts.norm(title(r)).equals(name) || Charts.norm(original(r)).equals(name))
                        && Charts.near(p.year, Charts.number(date(r))) && between(date(r), "", today);
                if (!hit) continue;
                if (m == null) m = r; // TMDB's best match
                if (p.tmdb != 0 || p.year != 0) break;
                if (date(r).compareTo(recent) >= 0) { // no year on the chart: a recent one of that name first
                    m = r;
                    break;
                }
            }
            // "Dr. Seuss' The Grinch" on a chart is just "The Grinch" on TMDB
            for (Object r : results) {
                String t = Charts.norm(title(r));
                if (m != null || p.tmdb != 0) break;
                if (t.length() >= 8 && name.endsWith(t) && Charts.near(p.year, Charts.number(date(r)))
                        && between(date(r), "", today)) m = r;
            }
            if (m != null) known.put(id(m), m);
        }
        return m == null || !art(m) ? null : m;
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
    boolean restore(File f, long now) {
        if (!f.exists()) return false;
        try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) {
            JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
            long until = o.get("until").getAsLong();
            if (now - until > KEEP_MS || until - now > FRESH_MS) return false; // too old, or the clock moved
            JsonArray saved = o.getAsJsonArray("rows");
            if (saved.size() != titles.length) return false;
            Gson gson = new Gson();
            List<List> rows = new ArrayList<>();
            for (JsonElement row : saved) {
                List list = new ArrayList();
                for (JsonElement t : row.getAsJsonArray()) list.add(gson.fromJson(t, (Class) type));
                rows.add(Collections.unmodifiableList(list));
            }
            staleAt = until;
            data().set(Collections.unmodifiableList(rows));
            return now <= until;
        } catch (Throwable t) {
            Log.w(TAG, "saved rows unreadable: " + t);
            return false;
        }
    }
}
