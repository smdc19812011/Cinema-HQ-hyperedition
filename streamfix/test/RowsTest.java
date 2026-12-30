package com.chq.fix;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.app.mlounge.data.remote.api.TmdbApi;
import com.app.mlounge.data.remote.model.TmdbMovie;
import com.app.mlounge.data.remote.model.TmdbPagedResponse;
import com.app.mlounge.data.remote.model.TmdbTvShow;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.intrinsics.CoroutineSingletons;

/** Off-device checks for the Movies and TV Shows rows (Rows, Shelf, Charts) and the banner Play colours (Look). */
public final class RowsTest {
    static int pass, fail;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (ok) pass++; else fail++;
    }

    static Object blank(Class<?> c) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return ((sun.misc.Unsafe) f.get(null)).allocateInstance(c);
    }

    static void set(Object o, String field, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(o, v);
    }

    static TmdbMovie movie(int id) throws Exception {
        TmdbMovie m = (TmdbMovie) blank(TmdbMovie.class);
        set(m, "id", id);
        return m;
    }

    static TmdbMovie movie(int id, String title, String date) throws Exception {
        TmdbMovie m = movie(id);
        set(m, "title", title);
        set(m, "releaseDate", date);
        set(m, "posterPath", "/p.jpg");
        return m;
    }

    static TmdbMovie match(TmdbApi api, Charts.Pick p, java.util.Map known) {
        return (TmdbMovie) Shelf.MOVIES.match(api, p, known);
    }

    static TmdbTvShow show(int id, String name, String date) throws Exception {
        TmdbTvShow t = (TmdbTvShow) blank(TmdbTvShow.class);
        set(t, "id", id);
        set(t, "name", name);
        set(t, "firstAirDate", date);
        set(t, "posterPath", "/p.jpg");
        return t;
    }

    static int distinct(List rows) {
        java.util.Set<Integer> all = new java.util.HashSet<>();
        for (Object r : rows) all.addAll(ids(r));
        return all.size();
    }

    static boolean unique(List rows) {
        int n = 0;
        for (Object r : rows) n += ((List) r).size();
        return n == distinct(rows);
    }

    static TmdbPagedResponse page(Object... items) throws Exception {
        TmdbPagedResponse p = (TmdbPagedResponse) blank(TmdbPagedResponse.class);
        set(p, "results", new ArrayList<>(Arrays.asList(items)));
        return p;
    }

    static List<Integer> ids(Object list) {
        List<Integer> out = new ArrayList<>();
        for (Object o : (List) list) out.add(Shelf.id(o));
        return out;
    }

    public static void main(String[] args) throws Exception {
        // R1-R3: running the TMDB client's suspend calls
        check("R1 call returns a direct result", "x".equals(Rows.call(k -> "x")));
        Object late = Rows.call(k -> {
            new Thread(() -> k.resumeWith("later")).start();
            return CoroutineSingletons.COROUTINE_SUSPENDED;
        });
        check("R2 call waits for a suspended result", "later".equals(late));
        check("R3 call gives null on failure", Rows.call(k -> failure()) == null
                && Rows.call(k -> { throw new RuntimeException("boom"); }) == null);

        // R4: a row skips repeats and anything that isn't a movie
        List into = new ArrayList();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        Shelf.MOVIES.add(into, seen, page(movie(1), movie(2), "junk", movie(1)));
        Shelf.MOVIES.add(into, seen, page(movie(2), movie(3)));
        Shelf.MOVIES.add(into, seen, null);
        check("R4 rows skip repeats and non-movies", ids(into).equals(Arrays.asList(1, 2, 3)));

        // R5-R7: the rows, from a fake TMDB client and made-up charts
        String today = Rows.day(0), since = Rows.day(-Shelf.NEW_DAYS), old = "2001-05-05";
        int year = Charts.number(today);
        List<String> searches = java.util.Collections.synchronizedList(new ArrayList<>());
        List<TmdbMovie> all = new ArrayList<>();
        for (int i = 1; i <= 60; i++) all.add(movie(i, "Film " + i, i % 2 == 0 ? today : old));
        all.add(movie(90, "Film 7", "2050-01-01"));   // same name, not out yet
        all.add(movie(91, "Twin", old));
        all.add(movie(92, "Twin", today));
        all.add(movie(93, "Artless", today));
        set(all.get(all.size() - 1), "posterPath", null);
        TmdbApi api = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> {
                    if (m.getName().equals("searchMovies")) {
                        searches.add((String) a[0]);
                        List<Object> hit = new ArrayList<>();
                        for (TmdbMovie x : all) if (x.g().startsWith((String) a[0])) hit.add(x);
                        return page(hit.toArray());
                    }
                    int p = (Integer) a[0];
                    if (p > 1) return page();
                    if (m.getName().equals("getTrendingMovies")) return page(all.subList(0, 30).toArray());
                    if (a[5] == null) return page(all.subList(0, 30).toArray());
                    if (!since.equals(a[5]) || !today.equals(a[6])) throw new AssertionError("dates");
                    return page(all.subList(0, 30).toArray());
                });
        Charts none = new Charts();
        List rows = Shelf.MOVIES.fetch(api, new Shelf.Tmdb(Shelf.MOVIES, api), none);
        check("R5 with only TMDB up, no film is in two rows", rows != null && rows.size() == Shelf.MOVIES.titles.length
                && ids(rows.get(Shelf.TRENDING)).size() == Shelf.ROW && ids(rows.get(Shelf.POPULAR)).size() == 10
                && ids(rows.get(Shelf.NETFLIX)).isEmpty() && unique(rows) && searches.isEmpty());

        Charts c = new Charts();
        c.boxOffice = Arrays.asList(new Charts.Pick("Film 1", 0, 1, null), new Charts.Pick("Film 40", 0, 40, null));
        c.netflix = Arrays.asList(new Charts.Pick("Twin", 0, 0, null), new Charts.Pick("FILM: 7", 0, 0, null),
                new Charts.Pick("Film 40", 0, 0, null), new Charts.Pick("Not on TMDB", 0, 0, null),
                new Charts.Pick("Artless", 0, 0, null));
        c.watching = Arrays.asList(new Charts.Pick("Film 50", 0, 50, null), new Charts.Pick("Film 1", 0, 1, null));
        c.week = Arrays.asList(new Charts.Pick("Film 50", 0, 50, null), new Charts.Pick("Film 52", 0, 52, null));
        c.apple = Arrays.asList(new Charts.Pick("Film 54", year, 0, null), new Charts.Pick("Film 55", 2001, 0, null));
        rows = Shelf.MOVIES.fetch(api, new Shelf.Tmdb(Shelf.MOVIES, api), c);
        List<Integer> trend = ids(rows.get(Shelf.TRENDING)), pop = ids(rows.get(Shelf.POPULAR));
        check("R6 charts keep their own order, even a film that is on both",
                ids(rows.get(Shelf.LAST)).equals(Arrays.asList(1, 40))
                        && ids(rows.get(Shelf.NETFLIX)).equals(Arrays.asList(92, 40)));
        check("R7 other rows skip films already shown", trend.contains(50) && !trend.contains(1)
                && pop.equals(Arrays.asList(54, 52, 55)) && !ids(rows.get(Shelf.FRESH)).contains(52));
        boolean dated = true;
        for (Object m : (List) rows.get(Shelf.FRESH)) dated &= today.equals(((TmdbMovie) m).f());
        check("R7b new releases are only recent films", dated && !((List) rows.get(Shelf.FRESH)).isEmpty());
        TmdbApi down = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> { throw new java.io.IOException("offline"); });
        check("R7c nothing loaded gives no rows (page keeps its single row)",
                Shelf.MOVIES.fetch(down, new Shelf.Tmdb(Shelf.MOVIES, down), new Charts()) == null);
        check("R7d the page's own row leaves out films shown above it",
                ids(Shelf.MOVIES.without(all, rows)).size() == all.size() - distinct(rows)
                        && !ids(Shelf.MOVIES.without(all, rows)).contains(50));

        // R11-R12: the lists kept on disk
        java.util.concurrent.atomic.AtomicReference<Object> shown = new java.util.concurrent.atomic.AtomicReference<>();
        Shelf.MOVIES.data = new Rows.Cell() {
            public Object get() { return shown.get(); }

            public void set(Object v) { shown.set(v); }
        };
        java.io.File f = java.io.File.createTempFile("rows", ".json");
        long now = System.currentTimeMillis();
        Shelf.save(f, rows, now + 1000);
        boolean good = Shelf.MOVIES.restore(f, now);
        check("R11 saved rows come back the same", good && rows.equals(shown.get()) && Shelf.MOVIES.staleAt == now + 1000);
        shown.set(null);
        boolean stale = Shelf.MOVIES.restore(f, now + 60_000);
        boolean kept = shown.get() != null;
        shown.set(null);
        boolean ancient = Shelf.MOVIES.restore(f, now + Shelf.KEEP_MS + 60_000);
        java.nio.file.Files.write(f.toPath(), "{\"until\":".getBytes());
        boolean broken = Shelf.MOVIES.restore(f, now);
        check("R12 old rows show while new ones load; very old or damaged ones don't",
                !stale && kept && !ancient && !broken && shown.get() == null);
        f.delete();

        // C1-C7: reading and blending the charts
        List<Charts.Pick> t = Charts.trakt(com.google.gson.JsonParser.parseString("[{\"watchers\":9,\"movie\":{\"title\":\"A\","
                + "\"year\":2026,\"ids\":{\"trakt\":1,\"imdb\":\"tt1\",\"tmdb\":11}}},{\"movie\":{\"title\":\"B\",\"year\":null,"
                + "\"ids\":{\"tmdb\":null}}},{\"movie\":null}]"));
        check("C1 Trakt", t.size() == 2 && t.get(0).tmdb == 11 && t.get(0).year == 2026 && "tt1".equals(t.get(0).imdb)
                && t.get(1).tmdb == 0 && t.get(1).year == 0);
        List<Charts.Pick> cm = Charts.cinemeta(com.google.gson.JsonParser.parseString("{\"metas\":[{\"id\":\"tt2\",\"name\":\"C\","
                + "\"releaseInfo\":\"2025\",\"moviedb_id\":12},{\"id\":\"tt3\",\"name\":\"D\",\"year\":\"2024\"}]}"));
        check("C2 Cinemeta", cm.size() == 2 && cm.get(0).tmdb == 12 && cm.get(0).year == 2025
                && "tt3".equals(cm.get(1).imdb) && cm.get(1).year == 2024);
        List<Charts.Pick> ap = Charts.apple(com.google.gson.JsonParser.parseString("{\"feed\":{\"entry\":[{\"im:name\":{\"label\":\"E\"},"
                + "\"im:releaseDate\":{\"label\":\"2026-01-02T00:00:00-07:00\"}}]}}"));
        check("C3b Apple's added year is dropped", Charts.bare("The Odyssey (2026)").equals("The Odyssey")
                && Charts.bare("1917").equals("1917") && Charts.bare("Up (Extended)").equals("Up (Extended)"));
        TmdbApi grinch = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> page(movie(5, "Grinch Tales", old), movie(6, "The Grinch", old)));
        check("C3c a chart's longer name still finds the film, but not a different one",
                match(grinch, new Charts.Pick("Dr. Seuss' The Grinch", 0, 0, null), new java.util.HashMap<>()).b() == 6
                        && match(grinch, new Charts.Pick("The Grinch Returns", 0, 0, null), new java.util.HashMap<>()) == null);
        check("C3 Apple", ap.size() == 1 && ap.get(0).title.equals("E") && ap.get(0).year == 2026
                && Charts.apple(com.google.gson.JsonParser.parseString("{\"feed\":{}}")).isEmpty());
        String head = "week\tcategory\tweekly_rank\tshow_title\tseason_title\tweekly_hours_viewed\truntime\tweekly_views\tcumulative_weeks_in_top_10\n";
        String table = head + today + "\tFilms (English)\t1\tTop\tN/A\t1\t1.5\t900\t1\n" + today
                + "\tTV (English)\t1\tShow\tS1\t1\t1.5\t990\t1\n" + today + "\tFilms (Non-English)\t1\tMid\tN/A\t1\t1.5\t950\t1\n"
                + "2020-01-01\tFilms (English)\t1\tOld\tN/A\t1\t1.5\t999\t1\n";
        List<Charts.Pick> nf = Charts.netflix(new java.io.StringReader(table), "Films", Rows.day(-35));
        check("C4 Netflix: newest week's films by views", nf.size() == 2 && nf.get(0).title.equals("Mid")
                && nf.get(1).title.equals("Top"));
        check("C5 Netflix: an old week is ignored", Charts.netflix(new java.io.StringReader(
                head + "2021-07-04\tFilms (English)\t1\tOld\tN/A\t1\t1\t9\t1\n"), "Films", Rows.day(-35)).isEmpty());
        List<Charts.Pick> mix = Charts.blend(
                Arrays.asList(new Charts.Pick("X", 2026, 0, null), new Charts.Pick("Spider-Man: Año", 2026, 0, null)),
                Arrays.asList(new Charts.Pick("Y", 2026, 7, null), new Charts.Pick("spider man ano", 2025, 8, "tt8")));
        check("C6 blending puts films several sources agree on first", mix.size() == 3 && mix.get(0).tmdb == 8
                && mix.get(1).title.equals("X"));
        check("C6b filling up: the second list only follows the first", Charts.then(
                Arrays.asList(new Charts.Pick("X", 2026, 1, null)), Arrays.asList(new Charts.Pick("Y", 2026, 2, null),
                        new Charts.Pick("X", 2026, 1, null))).stream().map(q -> q.title).collect(java.util.stream.Collectors.toList())
                .equals(Arrays.asList("X", "Y")));
        check("C7 same name from another decade is another film",
                !new Charts.Pick("Revenge", 2017, 0, null).same(new Charts.Pick("Revenge", 2026, 0, null)));

        // T1-T6: the TV Shows page
        String later = Rows.day(40);
        List<TmdbTvShow> tv = new ArrayList<>();
        for (int i = 1; i <= 40; i++) tv.add(show(i, "Show " + i, i % 4 == 0 ? today : old));
        tv.add(show(70, "From", old));
        tv.add(show(71, "From", today)); // a newer show of the same name
        tv.add(show(72, "Not yet", later));
        List<Object> years = java.util.Collections.synchronizedList(new ArrayList<>());
        TmdbApi tvApi = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> {
                    if (m.getName().equals("searchTvShows")) {
                        List<Object> hit = new ArrayList<>();
                        for (TmdbTvShow x : tv) if (x.e().equals(a[0])) hit.add(x);
                        return page(hit.toArray());
                    }
                    if (m.getName().equals("discoverTvShows") && a[3] != null) years.add(a[3]);
                    else if (!m.getName().equals("getTrendingTvShows") && !m.getName().equals("discoverTvShows"))
                        throw new AssertionError(m.getName());
                    return (Integer) a[0] > 1 ? page() : page(tv.subList(0, 24).toArray());
                });
        Charts tc = new Charts();
        tc.netflix = Arrays.asList(new Charts.Pick("From", 0, 0, null), new Charts.Pick("Show 3", 0, 0, null));
        tc.watching = Arrays.asList(new Charts.Pick("Show 30", 0, 30, null), new Charts.Pick("Not yet", 0, 72, null));
        tc.week = Arrays.asList(new Charts.Pick("Show 30", 0, 30, null), new Charts.Pick("Show 31", 0, 31, null));
        tc.cinemeta = Arrays.asList(new Charts.Pick("From", 2001, 70, null), new Charts.Pick("Show 32", 0, 0, null));
        tc.allTime = Arrays.asList(new Charts.Pick("Show 31", 0, 31, null), new Charts.Pick("Show 33", 0, 33, null));
        List tvRows = Shelf.SHOWS.fetch(tvApi, new Shelf.Tmdb(Shelf.SHOWS, tvApi), tc);
        check("T1 Netflix names take their id from another chart", ids(tvRows.get(Shelf.NETFLIX)).equals(Arrays.asList(70, 3)));
        check("T2 a show is in one row only", unique(tvRows) && ids(tvRows.get(Shelf.TRENDING)).contains(30)
                && ids(tvRows.get(Shelf.POPULAR)).equals(Arrays.asList(31, 32))
                && ids(tvRows.get(Shelf.LAST)).equals(Arrays.asList(33)));
        check("T3 shows that aren't out yet are left out", distinct(tvRows) > 20 && !ids(tvRows.get(Shelf.TRENDING)).contains(72));
        boolean newOnly = true;
        for (Object o : (List) tvRows.get(Shelf.FRESH)) newOnly &= today.equals(Shelf.date(o));
        check("T4 New Shows asks for the right year(s) and keeps recent ones", newOnly && years.contains(Charts.number(today))
                && years.contains(Charts.number(since)) && !((List) tvRows.get(Shelf.FRESH)).isEmpty());
        shown.set(null);
        Shelf.SHOWS.data = new Rows.Cell() {
            public Object get() { return shown.get(); }

            public void set(Object v) { shown.set(v); }
        };
        java.io.File tf = java.io.File.createTempFile("rows", ".json");
        Shelf.save(tf, tvRows, now + 1000);
        check("T5 saved TV rows come back as shows", Shelf.SHOWS.restore(tf, now) && tvRows.equals(shown.get()));
        tf.delete();
        String seasons = head + today + "\tTV (English)\t1\tFrom\tFrom: Season 1\t1\t1.5\t900\t1\n" + today
                + "\tTV (English)\t2\tFrom\tFrom: Season 2\t1\t1.5\t800\t1\n" + today + "\tFilms (English)\t1\tTop\tN/A\t1\t1.5\t990\t1\n";
        List<Charts.Pick> tn = Charts.netflix(new java.io.StringReader(seasons), "TV", Rows.day(-35));
        check("T6 two seasons of a show count once on Netflix's list", tn.size() == 1 && tn.get(0).title.equals("From"));

        // R8-R9: banner Play colours
        long grey = (0xDBL << 56) | (0x333333L << 32);
        long w = Look.bannerFill(grey);
        check("R8 banner Play fill is white, keeping its alpha", (w >>> 56) == 0xDB && ((w >>> 32) & 0xFFFFFF) == 0xFFFFFF
                && (w & 0xFFFFFFFFL) == 0);
        check("R9 banner Play icon and text are black", Look.bannerInk(Look.WHITE) == Look.BLACK);

        // R10: the glide back to the top always lands exactly on the top, without overshooting
        boolean lands = true;
        for (int from : new int[]{0, 1, 3, 164, 5000, 100000}) {
            int left = from;
            for (int n = Rows.GLIDE_STEPS; n > 0 && left > 0; n--) {
                int d = Rows.step(left, n);
                lands &= d > 0 && d <= left;
                left -= d;
            }
            lands &= left == 0;
        }
        check("R10 focusing the banner's Play glides exactly to the top", lands);

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static Object failure() {
        try {
            return blank(kotlin.Result.Failure.class);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

}
