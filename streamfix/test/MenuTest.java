package com.chq.fix;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function4;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.flow.FlowCollector;

/** Tests for the Media Queue / Continue Watching logic that doesn't need a device. */
public class MenuTest {
    static int failures;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + " - " + detail);
        if (!ok) failures++;
    }

    static fb.c entry(String id, String type, long watchedAt, String tmdb, Integer season, Integer episode) {
        return new fb.c("p1", id, type, id, null, null, null, null, null, watchedAt, null, null, tmdb, season, episode,
                null, false, watchedAt);
    }

    static List<String> ids(List<Object> l) {
        List<String> out = new ArrayList<>();
        for (Object o : l) out.add(((fb.c) o).b);
        return out;
    }

    /** A flow that emits one value synchronously, so it can be collected without a coroutine. */
    static Flow just(final Object v) {
        return new Flow() {
            @Override
            public Object collect(FlowCollector c, Continuation k) {
                return c.emit(v, k);
            }
        };
    }

    static Object first(Flow f) {
        final Object[] got = new Object[1];
        f.collect(new FlowCollector() {
            @Override
            public Object emit(Object value, Continuation c) {
                got[0] = value;
                return Unit.INSTANCE;
            }
        }, new Continuation<Object>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object o) {
            }
        });
        return got[0];
    }

    public static void main(String[] args) throws Exception {
        // ---- saved menu order
        List<String> saved = Arrays.asList("search", "movies", "games", "watchlist", "history");
        check("M1 saved order gets new routes after Games",
                MediaMenu.addRoutes(saved).equals(Arrays.asList("search", "movies", "games", "media_queue",
                        "continue_watching", "watchlist", "history")), String.valueOf(MediaMenu.addRoutes(saved)));
        List<String> already = Arrays.asList("media_queue", "search", "games", "continue_watching");
        check("M2 order that has them is left alone", MediaMenu.addRoutes(already) == already,
                String.valueOf(MediaMenu.addRoutes(already)));
        check("M3 empty order (= default menu) is left alone", MediaMenu.addRoutes(Collections.emptyList()).isEmpty(), "");
        List<String> noGames = Arrays.asList("search", "movies");
        check("M4 order without Games gets them at the end",
                MediaMenu.addRoutes(noGames).equals(Arrays.asList("search", "movies", "media_queue", "continue_watching")),
                String.valueOf(MediaMenu.addRoutes(noGames)));
        List<String> half = Arrays.asList("games", "search", "media_queue");
        check("M5 order with only the queue gets Continue Watching after it",
                MediaMenu.addRoutes(half).equals(Arrays.asList("games", "search", "media_queue", "continue_watching")),
                String.valueOf(MediaMenu.addRoutes(half)));
        Object mapped = first(MediaMenu.withNewItems(just(saved)));
        check("M6 saved-order flow is mapped", mapped instanceof List && ((List) mapped).contains("media_queue"),
                String.valueOf(mapped));

        // ---- texts
        MediaMenu.screenMode = MediaMenu.NONE;
        check("T1 menu labels", "Media Queue".equals(MediaMenu.text(MediaMenu.RES_QUEUE))
                && "Continue Watching".equals(MediaMenu.text(MediaMenu.RES_CONTINUE)), "");
        check("T2 History keeps its own texts", MediaMenu.text(MediaMenu.HISTORY_TITLE) == null
                && MediaMenu.text(0x7f120001) == null, "");
        MediaMenu.screenMode = MediaMenu.QUEUE;
        check("T3 queue texts", "Media Queue".equals(MediaMenu.text(MediaMenu.HISTORY_TITLE))
                && "Clear Queue".equals(MediaMenu.text(MediaMenu.HISTORY_CLEAR_ALL))
                && "Dune removed from your queue".equals(MediaMenu.text(MediaMenu.HISTORY_REMOVED, new Object[]{"Dune"})),
                MediaMenu.text(MediaMenu.HISTORY_REMOVED, new Object[]{"Dune"}));
        MediaMenu.screenMode = MediaMenu.CONTINUE;
        check("T4 continue texts", "Continue Watching".equals(MediaMenu.text(MediaMenu.HISTORY_TITLE))
                && "No movies in progress".equals(MediaMenu.text(MediaMenu.HISTORY_EMPTY_FILTERED, new Object[]{"movies"}))
                && MediaMenu.text(MediaMenu.HISTORY_REMOVED) == null, "");
        MediaMenu.screenMode = MediaMenu.NONE;

        // ---- continue watching filter (history ids and progress keys in the app's own formats)
        List<Object> history = new ArrayList<>();
        history.add(entry("tv_100", "tv", 900, "100", 1, 3)); // show, last episode S1E3 half watched
        history.add(entry("movie_7", "movie", 800, "7", null, null)); // 40%
        history.add(entry("movie_12", "movie", 750, "12", null, null)); // opened for a few seconds
        history.add(entry("tv_100", "tv", 700, "100", 1, 2)); // older row of the same show
        history.add(entry("movie_8", "movie", 600, "8", null, null)); // finished
        history.add(entry("movie_9", "movie", 500, "9", null, null)); // marked unwatched (0)
        history.add(entry("live_1", "live_tv", 400, null, null, null)); // live TV
        history.add(entry("anime_tv_5", "anime_tv", 300, "5", 1, 1)); // anime keyed by its id
        history.add(entry("movie_10", "movie", 200, "10", null, null)); // no position saved
        Map<String, Float> progress = new HashMap<>();
        progress.put("tv:100:1:3", 0.5f);
        progress.put("movie:7", 0.4f);
        progress.put("movie:12", 0.002f);
        progress.put("tv:100:1:2", 0.3f);
        progress.put("movie:8", 1.0f);
        progress.put("movie:9", 0.0f);
        progress.put("live_1", 0.5f);
        progress.put("anime:5", 0.6f);
        List<String> got = ids(MediaMenu.inProgress(history, progress));
        check("C1 started titles, newest first, one row per show",
                got.equals(Arrays.asList("tv_100", "movie_7", "movie_12", "anime_tv_5")), String.valueOf(got));
        check("C2 progress keys built like the History screen",
                "movie:7".equals(MediaMenu.progressKey(entry("movie_7", "movie", 1, "7", null, null)))
                        && "tv:100:2:5".equals(MediaMenu.progressKey(entry("tv_100", "tv", 1, "100", 2, 5)))
                        && "tv:100:0:0".equals(MediaMenu.progressKey(entry("tv_100", "tv", 1, null, null, null)))
                        && "movie:44".equals(MediaMenu.progressKey(entry("odd", "movie", 1, "44", null, null)))
                        && "anime:5".equals(MediaMenu.progressKey(entry("anime_tv_5", "anime_tv", 1, "5", 1, 1))),
                MediaMenu.progressKey(entry("tv_100", "tv", 1, "100", 2, 5)));
        fb.c deleted = new fb.c("p1", "movie_11", "movie", "x", null, null, null, null, null, 950L, null, null, "11",
                null, null, null, true, 950L);
        progress.put("movie:11", 0.5f);
        history.add(0, deleted);
        check("C3 deleted entries skipped", !ids(MediaMenu.inProgress(history, progress)).contains("movie_11"), "");
        check("C4 no history", MediaMenu.inProgress(null, progress).isEmpty(), "");

        // ---- queue storage
        File dir = new File(System.getProperty("java.io.tmpdir"), "chq-menu-test");
        dir.mkdirs();
        File f = new File(dir, "queue.tsv");
        f.delete();
        MediaMenu.Queue.resetForTest(f);
        MediaMenu.Item dune = new MediaMenu.Item("p1", "movie_438631", "movie", "Dune\tPart One", "https://img/p.jpg",
                null, 7.8, "2021-09-15", "Line one\nline two", "438631", 1000);
        MediaMenu.Item show = new MediaMenu.Item("p1", "tv_1399", "tv", "Thrones", null, null, null, null, null, "1399",
                2000);
        MediaMenu.Item other = new MediaMenu.Item("p2", "movie_1", "movie", "Other profile", null, null, null, null, null,
                "1", 3000);
        MediaMenu.Queue.toggle(dune);
        MediaMenu.Queue.toggle(show);
        MediaMenu.Queue.toggle(other);
        check("Q1 added, newest first, per profile",
                ids(MediaMenu.Queue.asHistory("p1")).equals(Arrays.asList("tv_1399", "movie_438631"))
                        && ids(MediaMenu.Queue.asHistory("p2")).equals(Collections.singletonList("movie_1")),
                String.valueOf(ids(MediaMenu.Queue.asHistory("p1"))));
        check("Q2 contains", MediaMenu.Queue.contains("p1", "movie_438631") && !MediaMenu.Queue.contains("p2", "tv_1399"),
                "");
        MediaMenu.Queue.flushForTest();
        MediaMenu.Queue.resetForTest(f);
        List<MediaMenu.Item> reloaded = MediaMenu.Queue.items("p1");
        MediaMenu.Item d = reloaded.get(1);
        check("Q3 survives a restart", reloaded.size() == 2 && d.title.equals("Dune Part One")
                        && d.overview.equals("Line one line two") && d.rating == 7.8 && d.backdrop == null
                        && d.addedAt == 1000 && "https://img/p.jpg".equals(d.poster),
                reloaded.size() + " " + d.title + " " + d.rating);
        fb.c h = (fb.c) MediaMenu.Queue.asHistory("p1").get(1);
        check("Q4 shown as a history row the screen can open", h.b.equals("movie_438631") && h.c.equals("movie")
                && h.m.equals("438631") && h.j == 1000 && !h.q, h.b + " " + h.c);
        MediaMenu.Queue.toggle(dune);
        check("Q5 toggling again removes", !MediaMenu.Queue.contains("p1", "movie_438631"), "");

        // ---- route mode, list and actions
        final Object[] vm = new Object[1];
        final Flow[] list = new Flow[1];
        Function4 historyRoute = (scope, entry, composer, changed) -> {
            vm[0] = new Object(); // stands for the ViewModel the History screen creates
            list[0] = MediaMenu.historyFlow(vm[0], just(Collections.emptyList()), just(progress));
            return Unit.INSTANCE;
        };
        new MediaMenu.Route(historyRoute, MediaMenu.QUEUE).invoke(null, null, null, 0);
        check("R1 ViewModel made on the queue route is tagged", MediaMenu.modeOf(vm[0]) == MediaMenu.QUEUE, "");
        MediaMenu.enter(vm[0]);
        check("R2 screen shows queue texts", "Media Queue".equals(MediaMenu.text(MediaMenu.HISTORY_TITLE)), "");
        Object queueList = first(list[0]);
        check("R3 queue route lists the queue (profile unknown here)", queueList instanceof List, String.valueOf(queueList));
        MediaMenu.Queue.toggle(new MediaMenu.Item("", "movie_5", "movie", "X", null, null, null, null, null, "5", 1));
        Object job = new Object();
        check("R4 remove on the queue screen leaves the queue", MediaMenu.removeJob(job, vm[0], "movie_5") == MediaMenu.NOOP
                && !MediaMenu.Queue.contains("", "movie_5"), "");
        MediaMenu.Queue.toggle(new MediaMenu.Item("", "movie_6", "movie", "Y", null, null, null, null, null, "6", 1));
        check("R5 Clear All on the queue screen empties the queue", MediaMenu.clearJob(job, vm[0]) == MediaMenu.NOOP
                && MediaMenu.Queue.items("").isEmpty(), "");

        new MediaMenu.Route(historyRoute, MediaMenu.CONTINUE).invoke(null, null, null, 0);
        check("R6 Continue Watching route tagged", MediaMenu.modeOf(vm[0]) == MediaMenu.CONTINUE, "");

        historyRoute.invoke(null, null, null, 0);
        check("R7 plain History is untouched", MediaMenu.modeOf(vm[0]) == MediaMenu.NONE
                && MediaMenu.removeJob(job, vm[0], "movie_7") == job && MediaMenu.clearJob(job, vm[0]) == job, "");
        MediaMenu.enter(vm[0]);
        check("R8 History screen texts back to normal", MediaMenu.text(MediaMenu.HISTORY_TITLE) == null, "");

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
