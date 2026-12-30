package com.chq.fix;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.app.mlounge.data.remote.api.TmdbApi;
import com.app.mlounge.data.remote.model.TmdbMovie;
import com.app.mlounge.data.remote.model.TmdbPagedResponse;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.intrinsics.CoroutineSingletons;

/** Off-device checks for the Movies page rows (Rows) and the banner Play colours (Look). */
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

    static TmdbPagedResponse page(Object... items) throws Exception {
        TmdbPagedResponse p = (TmdbPagedResponse) blank(TmdbPagedResponse.class);
        set(p, "results", new ArrayList<>(Arrays.asList(items)));
        return p;
    }

    static List<Integer> ids(Object list) {
        List<Integer> out = new ArrayList<>();
        for (Object o : (List) list) out.add(((TmdbMovie) o).b());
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
        Rows.add(into, seen, page(movie(1), movie(2), "junk", movie(1)));
        Rows.add(into, seen, page(movie(2), movie(3)));
        Rows.add(into, seen, null);
        check("R4 rows skip repeats and non-movies", ids(into).equals(Arrays.asList(1, 2, 3)));

        // R5-R6: fetching the three rows through a fake TMDB client
        List<String> calls = new ArrayList<>();
        TmdbApi api = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> {
                    int p = (Integer) a[0];
                    if (m.getName().equals("getTrendingMovies")) {
                        calls.add("trending " + p);
                        return page(movie(100 + p), movie(100)); // 100 repeats on page 2
                    }
                    if (m.getName().equals("discoverMovies")) {
                        calls.add("discover " + p + " " + a[1] + " " + a[5] + " " + a[6] + " adult=" + a[4]);
                        return a[5] == null ? page(movie(200 + p)) : page(movie(300 + p));
                    }
                    throw new AssertionError(m.getName());
                });
        List rows = Rows.fetch(api);
        check("R5 three rows: trending, popular, new", rows != null && rows.size() == 3
                && ids(rows.get(0)).equals(Arrays.asList(101, 100, 102))
                && ids(rows.get(1)).equals(Arrays.asList(201, 202))
                && ids(rows.get(2)).equals(Arrays.asList(301, 302)));
        String today = Rows.day(0), since = Rows.day(-Rows.NEW_DAYS);
        check("R6 popular sorts by popularity; new is the last " + Rows.NEW_DAYS + " days, popular first",
                calls.contains("discover 1 popularity.desc null null adult=false")
                        && calls.contains("discover 2 popularity.desc " + since + " " + today + " adult=false")
                        && calls.contains("trending 2") && calls.size() == 6);
        TmdbApi down = (TmdbApi) Proxy.newProxyInstance(TmdbApi.class.getClassLoader(), new Class[]{TmdbApi.class},
                (proxy, m, a) -> { throw new java.io.IOException("offline"); });
        check("R7 nothing loaded gives no rows (page keeps its single row)", Rows.fetch(down) == null);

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
