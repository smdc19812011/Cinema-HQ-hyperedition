package com.chq.fix;

import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.Reader;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Film charts from outside TMDB, for the Movies page rows (Rows): Trakt (watched right now, watched
 * this week, US box office), Netflix's published weekly Top 10, Apple's store chart and Cinemeta
 * (Stremio's catalogue). Each is a plain ranked list of titles; any that can't be read is just empty.
 */
final class Charts {
    private static final String TAG = "CHQCharts";

    static final String TRAKT = "https://api.trakt.tv/";
    static final String CINEMETA = "https://v3-cinemeta.strem.io/";
    static final String APPLE = "https://itunes.apple.com/";
    static final String NETFLIX = "https://www.netflix.com/tudum/top10/data/all-weeks-global.tsv";

    static final int LIMIT = 50;
    /** The newest week is at the top of Netflix's file (40 lines a week); the rest isn't downloaded. */
    static final int NETFLIX_LINES = 120;
    /** Ignore a Netflix week older than this many days. */
    static final int NETFLIX_DAYS = 35;
    /** Damps how much a single source's very top ranks count when lists are blended. */
    static final double DAMP = 10;

    /** One film on a chart, before it is matched to TMDB. */
    static final class Pick {
        final String title;
        final int year; // 0 = unknown
        final int tmdb; // 0 = unknown
        final String imdb; // null = unknown
        double score;

        Pick(String title, int year, int tmdb, String imdb) {
            this.title = title;
            this.year = year;
            this.tmdb = tmdb;
            this.imdb = imdb;
        }

        /** The same film? By id where both charts give one, otherwise by title and (roughly) year. */
        boolean same(Pick o) {
            if (tmdb != 0 && o.tmdb != 0) return tmdb == o.tmdb;
            if (imdb != null && o.imdb != null) return imdb.equals(o.imdb);
            return norm(title).equals(norm(o.title)) && near(year, o.year);
        }

        Pick with(Pick o) {
            Pick p = new Pick(title, year != 0 ? year : o.year, tmdb != 0 ? tmdb : o.tmdb,
                    imdb != null ? imdb : o.imdb);
            p.score = score;
            return p;
        }
    }

    List<Pick> watching = Collections.emptyList(), week = Collections.emptyList(),
            boxOffice = Collections.emptyList(), netflix = Collections.emptyList(),
            apple = Collections.emptyList(), cinemeta = Collections.emptyList();

    /** How many of the six lists loaded. */
    int loaded() {
        int n = 0;
        for (List l : new List[]{watching, week, boxOffice, netflix, apple, cinemeta}) if (!l.isEmpty()) n++;
        return n;
    }

    /** Reads all the charts side by side. */
    static Charts load() {
        OkHttpClient plain = new OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS).build();
        OkHttpClient trakt = plain.newBuilder().addInterceptor(new nb.f()).build(); // the app's Trakt headers
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Future<List<Pick>> a = pool.submit(read("trakt now", () -> trakt(json(trakt, TRAKT + "movies/trending?limit=" + LIMIT))));
            Future<List<Pick>> b = pool.submit(read("trakt week", () -> trakt(json(trakt, TRAKT + "movies/watched/weekly?limit=" + LIMIT))));
            Future<List<Pick>> c = pool.submit(read("box office", () -> trakt(json(trakt, TRAKT + "movies/boxoffice"))));
            Future<List<Pick>> d = pool.submit(read("netflix", () -> netflix(plain)));
            Future<List<Pick>> e = pool.submit(read("apple", () -> apple(plain, Locale.getDefault().getCountry())));
            Future<List<Pick>> f = pool.submit(read("cinemeta", () -> cinemeta(json(plain, CINEMETA + "catalog/movie/top.json"))));
            Charts out = new Charts();
            out.watching = a.get();
            out.week = b.get();
            out.boxOffice = c.get();
            out.netflix = d.get();
            out.apple = e.get();
            out.cinemeta = f.get();
            return out;
        } catch (Exception e) {
            Log.w(TAG, "charts failed: " + e);
            return new Charts();
        } finally {
            pool.shutdown();
        }
    }

    private static Callable<List<Pick>> read(String name, Callable<List<Pick>> source) {
        return () -> {
            try {
                List<Pick> l = source.call();
                Log.i(TAG, name + ": " + l.size());
                return l;
            } catch (Throwable t) {
                Log.w(TAG, name + " unavailable: " + t);
                return Collections.emptyList();
            }
        };
    }

    private static Response get(OkHttpClient client, String url) throws java.io.IOException {
        Response r = client.newCall(new Request.Builder().url(url).build()).execute();
        if (r.code() == 200) return r;
        r.close();
        throw new java.io.IOException("HTTP " + r.code());
    }

    private static JsonElement json(OkHttpClient client, String url) throws java.io.IOException {
        try (Response r = get(client, url)) {
            return JsonParser.parseReader(r.body().charStream());
        }
    }

    // ---------------------------------------------------------------- reading each source

    /** Trakt: [{watchers|watcher_count|revenue, movie: {title, year, ids: {imdb, tmdb}}}] in rank order. */
    static List<Pick> trakt(JsonElement root) {
        List<Pick> out = new ArrayList<>();
        for (JsonElement e : root.getAsJsonArray()) {
            JsonObject m = object(e, "movie");
            JsonObject ids = object(m, "ids");
            add(out, text(m, "title"), number(text(m, "year")), number(text(ids, "tmdb")), text(ids, "imdb"));
        }
        return out;
    }

    /** Cinemeta: {metas: [{id: "tt…", name, releaseInfo: "2026", moviedb_id}]} in rank order. */
    static List<Pick> cinemeta(JsonElement root) {
        List<Pick> out = new ArrayList<>();
        for (JsonElement e : array(root, "metas")) {
            String year = text(e, "releaseInfo");
            String id = text(e, "id");
            if (out.size() == LIMIT) break;
            add(out, text(e, "name"), number(year != null ? year : text(e, "year")), number(text(e, "moviedb_id")),
                    id != null && id.startsWith("tt") ? id : null);
        }
        return out;
    }

    /** Apple's store chart for the device's country, or the US one where there is none. */
    private static List<Pick> apple(OkHttpClient client, String country) throws java.io.IOException {
        if (country != null && country.matches("[A-Z]{2}") && !country.equals("US")) {
            try {
                List<Pick> l = apple(json(client, appleUrl(country.toLowerCase(Locale.US))));
                if (l.size() >= 10) return l;
            } catch (Exception e) {
                Log.i(TAG, "no apple chart for " + country + ": " + e);
            }
        }
        return apple(json(client, appleUrl("us")));
    }

    private static String appleUrl(String country) {
        return APPLE + country + "/rss/topmovies/limit=" + LIMIT + "/json";
    }

    /** Apple: {feed: {entry: [{"im:name": {label}, "im:releaseDate": {label: "2026-01-02T…"}}]}}. */
    static List<Pick> apple(JsonElement root) {
        List<Pick> out = new ArrayList<>();
        for (JsonElement e : array(object(root, "feed"), "entry"))
            add(out, bare(text(object(e, "im:name"), "label")), number(text(object(e, "im:releaseDate"), "label")), 0, null);
        return out;
    }

    private static List<Pick> netflix(OkHttpClient client) throws java.io.IOException {
        try (Response r = get(client, NETFLIX)) {
            return netflix(r.body().charStream(), Rows.day(-NETFLIX_DAYS));
        }
    }

    /**
     * Netflix's weekly table (tab separated, newest week first): the ten most viewed films of the
     * newest week, English and non-English together. Nothing if that week is before `oldest`.
     */
    static List<Pick> netflix(Reader in, String oldest) throws java.io.IOException {
        BufferedReader r = new BufferedReader(in);
        String line = r.readLine();
        if (line == null) return Collections.emptyList();
        List<String> head = java.util.Arrays.asList(line.replace("\uFEFF", "").split("\t", -1));
        int week = head.indexOf("week"), category = head.indexOf("category"), title = head.indexOf("show_title");
        int views = head.indexOf("weekly_views");
        if (week < 0 || category < 0 || title < 0 || views < 0) throw new java.io.IOException("unexpected columns");
        String newest = null;
        List<Pick> out = new ArrayList<>();
        for (int n = 0; n < NETFLIX_LINES && (line = r.readLine()) != null; n++) {
            String[] f = line.split("\t", -1);
            if (f.length < head.size()) continue;
            if (newest == null) newest = f[week];
            if (!f[week].equals(newest)) break;
            if (!f[category].startsWith("Films")) continue;
            Pick p = new Pick(f[title], 0, 0, null);
            p.score = number(f[views]);
            out.add(p);
        }
        if (newest == null || newest.compareTo(oldest) < 0) return Collections.emptyList();
        sort(out);
        return new ArrayList<>(out.subList(0, Math.min(10, out.size())));
    }

    private static void add(List<Pick> out, String title, int year, int tmdb, String imdb) {
        if (title != null && !title.isEmpty()) out.add(new Pick(title, year, tmdb, imdb));
    }

    // ---------------------------------------------------------------- blending

    /**
     * One ranking out of several: a film scores on every list it is on, more the higher it stands, so
     * films several sources agree on come first. Films on one list only follow by their rank there.
     */
    @SafeVarargs
    static List<Pick> blend(List<Pick>... lists) {
        List<Pick> out = new ArrayList<>();
        for (List<Pick> list : lists) {
            for (int rank = 0; rank < list.size(); rank++) {
                Pick p = list.get(rank);
                int at = find(out, p);
                Pick into = at < 0 ? p.with(p) : out.get(at).with(p);
                into.score = (at < 0 ? 0 : out.get(at).score) + 1 / (DAMP + rank);
                if (at < 0) out.add(into);
                else out.set(at, into);
            }
        }
        sort(out);
        return out;
    }

    static int find(List<Pick> in, Pick p) {
        for (int i = 0; i < in.size(); i++) if (in.get(i).same(p)) return i;
        return -1;
    }

    private static void sort(List<Pick> l) {
        Collections.sort(l, (a, b) -> Double.compare(b.score, a.score));
    }

    // ---------------------------------------------------------------- small helpers

    /** Apple adds the year to a title that other films share: "The Odyssey (2026)". */
    static String bare(String title) {
        return title == null ? null : title.replaceAll("\\s*\\((19|20)\\d\\d\\)$", "");
    }

    /** Titles compared without case, accents, punctuation or spacing ("Spider-Man" = "Spider Man"). */
    static String norm(String s) {
        if (s == null) return "";
        String t = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replace("&", "and");
        return t.replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    /** Charts can date a film by a different country's release, so a year either way still matches. */
    static boolean near(int a, int b) {
        return a == 0 || b == 0 || Math.abs(a - b) <= 1;
    }

    /** The leading digits of a value ("2026", "2026-01-02", "12.0"), or 0. */
    static int number(String s) {
        int n = 0;
        for (int i = 0; s != null && i < s.length() && i < 9 && Character.isDigit(s.charAt(i)); i++)
            n = n * 10 + (s.charAt(i) - '0');
        return n;
    }

    private static JsonElement member(JsonElement e, String name) {
        JsonElement v = e != null && e.isJsonObject() ? e.getAsJsonObject().get(name) : null;
        return v == null || v.isJsonNull() ? null : v;
    }

    private static JsonObject object(JsonElement e, String name) {
        JsonElement v = member(e, name);
        return v != null && v.isJsonObject() ? v.getAsJsonObject() : null;
    }

    private static JsonArray array(JsonElement e, String name) {
        JsonElement v = member(e, name);
        return v != null && v.isJsonArray() ? v.getAsJsonArray() : new JsonArray();
    }

    private static String text(JsonElement e, String name) {
        JsonElement v = member(e, name);
        return v != null && v.isJsonPrimitive() ? v.getAsString() : null;
    }
}
