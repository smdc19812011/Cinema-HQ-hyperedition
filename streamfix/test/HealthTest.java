package com.chq.fix;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.jvm.internal.ContinuationImpl;
import kotlin.coroutines.jvm.internal.SuspendLambda;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.DelayKt;
import okhttp3.OkHttpClient;

/** Tests for the source health check and the provider time limit, against range_server.py. */
public class HealthTest {
    static int failures;
    static String base;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + " - " + detail);
        if (!ok) failures++;
    }

    static void health(OkHttpClient c, String name, String path, String quality, String type, String expectPrefix) {
        String label = SourceHealth.check(c, base + path, Collections.singletonMap("Referer", "https://example.test/"),
                quality, type).label();
        check(name, label.startsWith(expectPrefix), label);
    }

    public static void main(String[] a) throws Exception {
        base = "http://127.0.0.2:" + a[0];
        OkHttpClient c = new OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build();
        health(c, "H1 fast direct file", "/ok/h1.mkv", "1080p", "mkv", "🟢 Good");
        health(c, "H2 2 Mbps host, 1080p file", "/crawl/h2.mkv", "1080p", "mkv", "🟠 Slow");
        health(c, "H3 2 Mbps host, 480p file", "/crawl/h3.mkv", "480p", "mp4", "🟡 OK");
        health(c, "H4 dead link (404)", "/gone/h4.mkv", "1080p", "mp4", "🔴 Not working · HTTP 404");
        health(c, "H5 file host returns a web page", "/html/h5.mp4", "720p", "mp4", "🔴 Not working · web page");
        health(c, "H6 HLS master -> 6 Mbps variant -> segment at 32 Mbps", "/hls/master.m3u8", "Auto", "hls", "🟢 Good");
        String dead = SourceHealth.check(c, "http://127.0.0.2:1/x.mkv", null, "1080p", "mp4").label();
        check("H7 nothing listening", dead.equals("🔴 Not working · connection refused"), dead);
        check("H8 embed page: responsiveness only",
                SourceHealth.check(c, base + "/html/e.html", null, "Auto", "embed").label().startsWith("🟢 Responding"),
                SourceHealth.check(c, base + "/html/e.html", null, "Auto", "embed").label());

        sortTests(c);

        // Provider time limit (chq.providerLimitMs=500 for this run).
        check("P1 provider that answers at once", "fast".equals(runProvider(0)), "result passed through");
        long t0 = System.nanoTime();
        Object slow = runProvider(60_000);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        check("P2 provider that never answers is cut off", slow instanceof List && ((List) slow).isEmpty() && ms < 2000,
                "empty list after " + ms + " ms");
        Object mid = runProvider(100);
        check("P3 provider that suspends, then answers within the limit", mid == Unit.INSTANCE, "resumed with its result");

        System.out.println(failures == 0 ? "ALL HEALTH TESTS PASSED" : failures + " HEALTH TEST(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static kotlin.Pair source(String name, String path, String quality, boolean torrent) {
        String url = torrent ? "magnet:?xt=urn:btih:" + name : base + path;
        return new kotlin.Pair(new com.app.mlounge.data.remote.model.ChqStream(name, url, quality, "mkv", "mkv", null,
                null, null, null, null, torrent, null, null), null);
    }

    static String names(List sorted) {
        StringBuilder b = new StringBuilder();
        for (Object p : sorted) {
            b.append(b.length() == 0 ? "" : ",").append(((com.app.mlounge.data.remote.model.ChqStream) ((kotlin.Pair) p).getFirst()).g());
        }
        return b.toString();
    }

    /** The Sources list order (SourceHealth.sorted, fed real check results) and its item keys. */
    static void sortTests(OkHttpClient c) {
        List<Object> list = new ArrayList<>(Arrays.asList(
                source("dead", "/gone/s1.mkv", "1080p", false),
                source("slow", "/crawl/s2.mkv", "1080p", false),
                source("torrent", null, "1080p", true),
                source("good", "/ok/s3.mkv", "1080p", false),
                source("ok", "/crawl/s4.mkv", "480p", false),
                source("good2", "/ok/s5.mkv", "720p", false)));
        String[] labels = new String[list.size()];
        for (int i = 0; i < labels.length; i++) {
            com.app.mlounge.data.remote.model.ChqStream s =
                    (com.app.mlounge.data.remote.model.ChqStream) ((kotlin.Pair) list.get(i)).getFirst();
            labels[i] = Boolean.TRUE.equals(s.n()) ? SourceHealth.label(s)
                    : SourceHealth.check(c, s.m(), null, s.h(), s.k()).label();
        }
        List sorted = SourceHealth.sorted(list, labels);
        check("S1 best first, equal ratings in the app's order, broken last",
                names(sorted).equals("good,good2,ok,torrent,slow,dead"), names(sorted));

        Function2<Object, Object, Object> appKey = (i, p) -> i + "_" + ((com.app.mlounge.data.remote.model.ChqStream) ((kotlin.Pair) p).getFirst()).g();
        kotlin.jvm.functions.Function1 keys = (kotlin.jvm.functions.Function1) SourceHealth.keys("app", appKey, sorted);
        List<Object> got = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            got.add(keys.invoke(i));
        }
        check("S2 each row keeps the key it had before sorting",
                got.equals(Arrays.asList("3_good", "5_good2", "4_ok", "2_torrent", "1_slow", "0_dead"))
                        && new HashSet<>(got).size() == got.size(), got.toString());
        check("S3 an unsorted list keeps the app's keys", "app".equals(SourceHealth.keys("app", appKey, list)), "unchanged");
        List one = Collections.singletonList(list.get(0));
        check("S4 a list of one is passed through", SourceHealth.sortPairs(one) == one, "same list");
    }

    /** A provider that delays `ms` (returning delay's Unit), or answers "fast" when ms == 0. */
    static Object runProvider(long ms) throws Exception {
        com.app.mlounge.data.providers.x p = new com.app.mlounge.data.providers.x() {
            public Object a(String s, String s2, Integer n, Integer n2, ContinuationImpl k) {
                return ms == 0 ? "fast" : DelayKt.delay(ms, k);
            }
            public String getName() {
                return "fake-" + ms;
            }
        };
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, new Block(p, null));
    }

    static final class Block extends SuspendLambda implements Function2<Object, Object, Object> {
        final com.app.mlounge.data.providers.x p;
        int label;
        Block(com.app.mlounge.data.providers.x p, Continuation c) { super(2, c); this.p = p; }
        public Continuation create(Object v, Continuation c) { return new Block(p, c); }
        public Object invoke(Object s, Object c) { return ((Block) create(s, (Continuation) c)).invokeSuspend(Unit.INSTANCE); }
        public Object invokeSuspend(Object r) {
            if (label == 0) { label = 1; return ProviderTimer.a(p, "1", "movie", null, null, this); }
            kotlin.ResultKt.throwOnFailure(r);
            return r;
        }
    }
}
