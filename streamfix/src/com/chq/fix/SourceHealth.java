package com.chq.fix;

import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Health line under each entry in the Sources list: does the link answer, how fast, and is the
 * measured speed enough for its quality. Rows ask for their label while they're on screen
 * (hooked into the row composable in bc.l), and the list asks for all of them to sort itself
 * (j8.l); the first ask starts a background check and the row
 * shows "Checking…" until the result lands in a Compose state, which redraws it.
 *
 * Checks use the player's own per-stream HTTP client (ec.a1.b), so they send the same
 * User-Agent, Referer, Origin and cookies the player would.
 */
public final class SourceHealth {
    static final String TAG = "CHQ-Health";
    static final int SAMPLE = 1024 * 1024;
    static final long MAX_READ_MS = 4000;
    static final long TTL_MS = 10 * 60_000;
    static final String CHECKING = "⚪ Checking…";

    private static final Map<String, Entry> CACHE = new HashMap<>();
    private static final ThreadPoolExecutor PROBES;

    static {
        final AtomicInteger n = new AtomicInteger();
        PROBES = new ThreadPoolExecutor(4, 4, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "chq-health-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        PROBES.allowCoreThreadTimeOut(true);
    }

    private static final class Entry {
        final b1.g1 state;
        long checkedAt;
        boolean running;

        Entry(b1.g1 state) {
            this.state = state;
        }
    }

    private SourceHealth() {
    }

    /** Called from the source row while it composes; reading the state subscribes the row to updates. */
    public static String label(Object source) {
        try {
            if (!(source instanceof com.app.mlounge.data.remote.model.ChqStream)) {
                return "";
            }
            com.app.mlounge.data.remote.model.ChqStream s = (com.app.mlounge.data.remote.model.ChqStream) source;
            String url = s.m();
            if (Boolean.TRUE.equals(s.n()) || url == null || url.startsWith("magnet:")) {
                return "⚪ Torrent · not checked here";
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return "";
            }
            Entry e;
            boolean start = false;
            synchronized (CACHE) {
                e = CACHE.get(url);
                if (e == null) {
                    e = new Entry((b1.g1) b1.k.m(CHECKING));
                    CACHE.put(url, e);
                }
                long now = System.currentTimeMillis();
                if (!e.running && (e.checkedAt == 0 || now - e.checkedAt > TTL_MS)) {
                    e.running = true;
                    start = true;
                }
            }
            if (start) {
                schedule(e, url, s.e(), s.h() + " " + s.g(), s.k());
            }
            Object v = ((b1.l3) e.state).getValue();
            return v instanceof String ? (String) v : CHECKING;
        } catch (Throwable t) {
            return ""; // a health line must never break the source list
        }
    }

    /**
     * The Sources list, best first. Patched in where the list is handed to its LazyColumn (j8.l).
     * That code runs inside Compose's derived state, so reading each row's health state here makes
     * the list re-sort by itself whenever a check finishes. Rows with the same rating keep the
     * app's order. Asking for every label also starts checks for rows that aren't on screen yet.
     */
    public static List sortPairs(List pairs) {
        try {
            int n = pairs == null ? 0 : pairs.size();
            if (n < 2) {
                return pairs;
            }
            String[] labels = new String[n];
            for (int i = 0; i < n; i++) {
                Object p = pairs.get(i);
                labels[i] = p instanceof kotlin.Pair ? label(((kotlin.Pair) p).getFirst()) : "";
            }
            return sorted(pairs, labels);
        } catch (Throwable t) {
            return pairs; // sorting must never break the source list
        }
    }

    /** {@code pairs} ordered by the rating in {@code labels} (same positions); stable. */
    static List sorted(List pairs, String[] labels) {
        int n = labels.length;
        final int[] rank = new int[n];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            rank[i] = rank(labels[i]);
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Integer.compare(rank[a], rank[b])); // stable
        int[] orig = new int[n];
        for (int i = 0; i < n; i++) {
            orig[i] = order[i];
        }
        return new Sorted(pairs, orig);
    }

    /** 0 = best. Unchecked rows (still checking, torrents) sit between usable and slow ones. */
    static int rank(String label) {
        if (label.startsWith("🟢 Good")) {
            return 0;
        }
        if (label.startsWith("🟢")) {
            return 1; // responding (embed)
        }
        if (label.startsWith("🟡 OK")) {
            return 2;
        }
        if (label.startsWith("🟡")) {
            return 3; // slow to respond (embed)
        }
        if (label.startsWith("🟠")) {
            return 5;
        }
        if (label.startsWith("🔴")) {
            return 6;
        }
        return 4;
    }

    /**
     * Item keys for the sorted list. The app's key includes the row's position, so a re-sort would
     * look like new rows and drop the TV remote's focus. This keys each row by its position in the
     * unsorted list instead, which doesn't change when the row moves.
     */
    public static Object keys(Object appKeys, Object keyOfIndexAndItem, List list) {
        if (list instanceof Sorted && keyOfIndexAndItem instanceof Function2) {
            return new Key((Function2) keyOfIndexAndItem, (Sorted) list);
        }
        return appKeys;
    }

    static final class Sorted extends AbstractList<Object> {
        final List source;
        final int[] orig;

        Sorted(List source, int[] orig) {
            this.source = source;
            this.orig = orig;
        }

        @Override
        public Object get(int i) {
            return source.get(orig[i]);
        }

        @Override
        public int size() {
            return orig.length;
        }
    }

    static final class Key implements Function1<Object, Object> {
        private final Function2 keyOf;
        private final Sorted list;

        Key(Function2 keyOf, Sorted list) {
            this.keyOf = keyOf;
            this.list = list;
        }

        @Override
        public Object invoke(Object index) {
            int i = ((Number) index).intValue();
            return keyOf.invoke(Integer.valueOf(list.orig[i]), list.get(i));
        }
    }

    private static void schedule(final Entry e, final String url, final Map headers, final String qualityText,
                                 final String streamType) {
        PROBES.execute(() -> {
            String text;
            try {
                while (PlaybackFocus.holdChecks()) {
                    Thread.sleep(2000); // playback focus: wait until the video stops
                }
                OkHttpClient client = ec.a1.b(url, headers).newBuilder()
                        .callTimeout(15, TimeUnit.SECONDS).build();
                text = check(client, url, headers, qualityText, streamType).label();
            } catch (Throwable t) {
                text = "🔴 Not working · " + shortError(t);
            }
            final String result = text;
            synchronized (CACHE) {
                e.running = false;
                e.checkedAt = System.currentTimeMillis();
            }
            Log.d(TAG, result + "  " + url);
            publish(e.state, result);
        });
    }

    /** Snapshot state is written on the main thread so the redraw is picked up right away. */
    private static void publish(final b1.g1 state, final String value) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> state.setValue(value));
        } catch (Throwable notAndroid) {
            state.setValue(value);
        }
    }

    // ------------------------------------------------------------------ measuring

    static final class Result {
        final String error;
        final long ttfbMs;
        final double mbps;
        final double needMbps;

        Result(String error, long ttfbMs, double mbps, double needMbps) {
            this.error = error;
            this.ttfbMs = ttfbMs;
            this.mbps = mbps;
            this.needMbps = needMbps;
        }

        /** Rating plus the numbers behind it, e.g. "🟢 Good · 320 ms · 18 Mbps". */
        String label() {
            if (error != null) {
                return "🔴 Not working · " + error;
            }
            String ms = ttfbMs + " ms";
            if (mbps < 0) {
                return (ttfbMs <= 2000 ? "🟢 Responding · " : "🟡 Slow to respond · ") + ms;
            }
            String speed = mbps >= 10 ? String.format(Locale.ROOT, "%.0f Mbps", mbps)
                    : String.format(Locale.ROOT, "%.1f Mbps", mbps);
            String rating;
            if (mbps >= needMbps * 1.5 && ttfbMs <= 2000) {
                rating = "🟢 Good";
            } else if (mbps >= needMbps) {
                rating = "🟡 OK";
            } else {
                rating = "🟠 Slow, may buffer";
            }
            return rating + " · " + ms + " · " + speed;
        }
    }

    /** Typical bitrate a stream of this quality needs, in Mbps. */
    static double needMbps(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (t.contains("2160") || t.contains("4k") || t.contains("uhd")) return 20;
        if (t.contains("1440")) return 12;
        if (t.contains("1080")) return 8;
        if (t.contains("720")) return 4;
        if (t.contains("480") || t.contains("360") || t.contains(" sd")) return 2;
        return 5;
    }

    static Result check(OkHttpClient client, String url, Map headers, String qualityText, String streamType) {
        String type = streamType == null ? "" : streamType.toLowerCase(Locale.ROOT);
        String path = url.toLowerCase(Locale.ROOT);
        boolean hls = type.contains("hls") || type.contains("m3u8") || path.contains(".m3u8");
        boolean pageOnly = type.contains("embed") || type.contains("dash") || path.contains(".mpd");
        long t0 = System.nanoTime();
        Response r = null;
        try {
            r = client.newCall(request(url, headers, !hls && !pageOnly)).execute();
            long ttfb = (System.nanoTime() - t0) / 1_000_000;
            if (r.code() >= 400) {
                return new Result("HTTP " + r.code(), ttfb, 0, 0);
            }
            String ct = r.header("Content-Type", "");
            ct = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
            ResponseBody body = r.body();
            if (body == null) {
                return new Result("empty reply", ttfb, 0, 0);
            }
            if (pageOnly) {
                return new Result(null, ttfb, -1, 0);
            }
            if (hls || ct.contains("mpegurl")) {
                String text = readText(body.byteStream(), 512 * 1024);
                if (!text.trim().startsWith("#EXTM3U")) {
                    return new Result("bad playlist", ttfb, 0, 0);
                }
                return checkHls(client, r.request().url(), text, headers, qualityText, ttfb, 0);
            }
            if (ct.startsWith("text/html")) {
                return new Result("web page, not video", ttfb, 0, 0);
            }
            double mbps = measure(body.byteStream());
            return new Result(null, ttfb, mbps, needMbps(qualityText));
        } catch (IOException e) {
            return new Result(shortError(e), (System.nanoTime() - t0) / 1_000_000, 0, 0);
        } finally {
            if (r != null) {
                r.close();
            }
        }
    }

    /** Master playlist -> highest-bandwidth variant -> first segment, timed. */
    private static Result checkHls(OkHttpClient client, HttpUrl base, String playlist, Map headers,
                                   String qualityText, long ttfb, int depth) throws IOException {
        double need = needMbps(qualityText);
        String next = null;
        long bestBandwidth = -1;
        boolean master = playlist.contains("#EXT-X-STREAM-INF");
        long pendingBandwidth = -1;
        for (String raw : playlist.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBandwidth = attrLong(line, "BANDWIDTH");
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }
            if (!master) {
                next = line;
                break;
            }
            if (pendingBandwidth > bestBandwidth || next == null) {
                bestBandwidth = Math.max(bestBandwidth, pendingBandwidth);
                next = line;
            }
            pendingBandwidth = -1;
        }
        if (next == null) {
            return new Result("empty playlist", ttfb, 0, 0);
        }
        HttpUrl target = base.resolve(next);
        if (target == null) {
            return new Result("bad playlist", ttfb, 0, 0);
        }
        if (bestBandwidth > 0) {
            need = bestBandwidth / 1e6;
        }
        try (Response r = client.newCall(request(target.toString(), headers, !master)).execute()) {
            if (r.code() >= 400) {
                return new Result((master ? "variant " : "segment ") + "HTTP " + r.code(), ttfb, 0, 0);
            }
            ResponseBody body = r.body();
            if (body == null) {
                return new Result("empty reply", ttfb, 0, 0);
            }
            if (master) {
                if (depth > 1) {
                    return new Result("playlist loop", ttfb, 0, 0);
                }
                String text = readText(body.byteStream(), 512 * 1024);
                Result inner = checkHls(client, r.request().url(), text, headers, qualityText, ttfb, depth + 1);
                return bestBandwidth > 0 && inner.error == null
                        ? new Result(null, inner.ttfbMs, inner.mbps, need) : inner;
            }
            return new Result(null, ttfb, measure(body.byteStream()), need);
        }
    }

    private static Request request(String url, Map headers, boolean ranged) {
        Request.Builder b = new Request.Builder().url(url);
        if (headers != null) {
            for (Object o : headers.entrySet()) {
                Map.Entry e = (Map.Entry) o;
                if (e.getKey() != null && e.getValue() != null) {
                    b.header(e.getKey().toString(), e.getValue().toString());
                }
            }
        }
        if (ranged) {
            b.header("Range", "bytes=0-" + (SAMPLE - 1));
        }
        return b.build();
    }

    /** Reads up to SAMPLE bytes (or for MAX_READ_MS) and returns throughput in Mbps. */
    static double measure(InputStream in) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long start = System.nanoTime();
        long got = 0;
        while (got < SAMPLE) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, SAMPLE - got));
            if (n < 0) {
                break;
            }
            got += n;
            if ((System.nanoTime() - start) / 1_000_000 > MAX_READ_MS) {
                break;
            }
        }
        double secs = Math.max(1e-3, (System.nanoTime() - start) / 1e9);
        if (got == 0) {
            throw new IOException("no data");
        }
        return got * 8 / secs / 1e6;
    }

    private static String readText(InputStream in, int max) throws IOException {
        byte[] buf = new byte[max];
        int got = 0;
        int n;
        while (got < max && (n = in.read(buf, got, max - got)) > 0) {
            got += n;
        }
        return new String(buf, 0, got, "UTF-8");
    }

    private static long attrLong(String line, String name) {
        int i = line.indexOf(name + "=");
        if (i < 0) {
            return -1;
        }
        int s = i + name.length() + 1;
        int e = s;
        while (e < line.length() && Character.isDigit(line.charAt(e))) {
            e++;
        }
        try {
            return Long.parseLong(line.substring(s, e));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    static String shortError(Throwable t) {
        if (t instanceof java.net.SocketTimeoutException || t instanceof java.io.InterruptedIOException) {
            return "timed out";
        }
        if (t instanceof java.net.UnknownHostException) {
            return "server not found";
        }
        if (t instanceof java.net.ConnectException) {
            return "connection refused";
        }
        if (t instanceof javax.net.ssl.SSLException) {
            return "TLS error";
        }
        return "no response";
    }
}
