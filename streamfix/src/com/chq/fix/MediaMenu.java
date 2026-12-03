package com.chq.fix;

import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function2;
import kotlin.jvm.functions.Function3;
import kotlin.jvm.functions.Function4;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.flow.FlowCollector;
import kotlinx.coroutines.flow.FlowKt;
import kotlinx.coroutines.flow.MutableStateFlow;
import kotlinx.coroutines.flow.StateFlowKt;

/**
 * "Media Queue" and "Continue Watching" in the main menu, placed after Games.
 *
 * Both open the app's History screen (route content pb.u, screen zb.a.b, ViewModel oc.x) under a
 * new route. The route content is wrapped so the ViewModel created for it is tagged with a mode
 * ({@link #claim}), and that ViewModel's list is swapped ({@link #historyFlow}):
 *  - Media Queue: titles added with the Queue button on movie and TV show pages. Stored per
 *    profile in a file in the app's private storage; not part of the app's cloud or Trakt sync.
 *  - Continue Watching: history entries started but under 95% watched (from the same resume
 *    positions the History screen draws its progress bars from), one episode per series.
 * The screen's title, empty-state text and Clear All / remove actions follow the mode. All hooks
 * are patched in by apply_patches.py.
 */
public final class MediaMenu {
    static final String TAG = "CHQ-Menu";
    public static final String QUEUE_ROUTE = "media_queue";
    public static final String CONTINUE_ROUTE = "continue_watching";

    static final int NONE = 0;
    static final int QUEUE = 1;
    static final int CONTINUE = 2;

    /** Resource ids the app doesn't use, answered by {@link #text}. */
    static final int RES_QUEUE = 0x7f12fff0;
    static final int RES_CONTINUE = 0x7f12fff1;

    // History screen strings that change with the mode.
    static final int HISTORY_CLEAR_ALL = 0x7f120118;
    static final int HISTORY_EMPTY = 0x7f120119;
    static final int HISTORY_EMPTY_FILTERED = 0x7f12011a;
    static final int HISTORY_EMPTY_FILTERED_HINT = 0x7f12011b;
    static final int HISTORY_EMPTY_HINT = 0x7f12011c;
    static final int HISTORY_REMOVED = 0x7f12011d;
    static final int HISTORY_TITLE = 0x7f12011e;

    /** Anything the player saved a position for counts as started (it saves any position above 0). */
    static final float MIN_WATCHED = 0f;
    static final float MAX_WATCHED = 0.95f;

    private static final Map<Object, Integer> MODES = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, List<Object>> SHOWN = Collections.synchronizedMap(new WeakHashMap<>());
    /** Mode of the route whose content is being composed right now (set by {@link Route}). */
    private static int pending = NONE;
    /** Mode of the History-type screen composed most recently (set by {@link #enter}). */
    static volatile int screenMode = NONE;

    private MediaMenu() {
    }

    // ------------------------------------------------------------------ menu

    static final class Destination extends ub.y {
        Destination(String route, String title, int res, c2.f icon) {
            super(route, title, res, icon, icon, 96);
        }
    }

    /** ub.y.g, the default menu: adds the two entries after Games. */
    public static List withMenuItems(List menu) {
        try {
            List<Object> out = new ArrayList<>(menu);
            int at = indexOfRoute(out, "games");
            out.add(at < 0 ? out.size() : at + 1, new Destination(QUEUE_ROUTE, "Media Queue", RES_QUEUE, v0.f.c()));
            out.add(at < 0 ? out.size() : at + 2,
                    new Destination(CONTINUE_ROUTE, "Continue Watching", RES_CONTINUE, v0.f.e()));
            return Collections.unmodifiableList(out);
        } catch (Throwable t) {
            Log.w(TAG, "menu entries not added: " + t);
            return menu;
        }
    }

    private static int indexOfRoute(List<Object> menu, String route) {
        for (int i = 0; i < menu.size(); i++) {
            Object d = menu.get(i);
            if (d instanceof ub.y && route.equals(((ub.y) d).a)) {
                return i;
            }
        }
        return -1;
    }

    /** The saved menu order (gb.k2.T, a list of routes): a saved order from before gets the new entries too. */
    public static Flow withNewItems(final Flow savedOrder) {
        return mapFlow(savedOrder, v -> v instanceof List ? addRoutes((List) v) : v);
    }

    static List addRoutes(List saved) {
        if (saved.isEmpty() || (saved.contains(QUEUE_ROUTE) && saved.contains(CONTINUE_ROUTE))) {
            return saved;
        }
        List<Object> out = new ArrayList<>(saved);
        int at = out.indexOf("games");
        int pos = at < 0 ? out.size() : at + 1;
        if (!out.contains(QUEUE_ROUTE)) {
            out.add(pos++, QUEUE_ROUTE);
        } else {
            pos = out.indexOf(QUEUE_ROUTE) + 1;
        }
        if (!out.contains(CONTINUE_ROUTE)) {
            out.add(Math.min(pos, out.size()), CONTINUE_ROUTE);
        }
        return out;
    }

    /** Patched into a.b.q0 (stringResource), a.b.r0 and bg.t1.Y: text for our ids, else null. */
    public static String text(int id) {
        if (id == RES_QUEUE) {
            return "Media Queue";
        }
        if (id == RES_CONTINUE) {
            return "Continue Watching";
        }
        int mode = screenMode;
        if (mode == QUEUE) {
            switch (id) {
                case HISTORY_TITLE: return "Media Queue";
                case HISTORY_EMPTY: return "Your queue is empty";
                case HISTORY_EMPTY_HINT: return "Use the Queue button on a movie or TV show to add it here";
                case HISTORY_EMPTY_FILTERED: return "No %1$s in your queue";
                case HISTORY_EMPTY_FILTERED_HINT: return "Queue some %1$s and they'll appear here";
                case HISTORY_CLEAR_ALL: return "Clear Queue";
                case HISTORY_REMOVED: return "%1$s removed from your queue";
                default: return null;
            }
        }
        if (mode == CONTINUE) {
            switch (id) {
                case HISTORY_TITLE: return "Continue Watching";
                case HISTORY_EMPTY: return "Nothing in progress";
                case HISTORY_EMPTY_HINT: return "Movies and episodes you've started will appear here";
                case HISTORY_EMPTY_FILTERED: return "No %1$s in progress";
                case HISTORY_EMPTY_FILTERED_HINT: return "Start watching some %1$s and they'll appear here";
                default: return null;
            }
        }
        return null;
    }

    /** Formatted variant for a.b.r0 / bg.t1.Y. */
    public static String text(int id, Object[] args) {
        String t = text(id);
        if (t == null) {
            return null;
        }
        try {
            return args == null || args.length == 0 ? t : String.format(t, args);
        } catch (RuntimeException e) {
            return t;
        }
    }

    // ------------------------------------------------------------------ navigation

    /**
     * Called in the nav graph (pb.n) right after the History route is registered, with the same
     * content lambda, argument list and flags: registers the two new routes.
     */
    public static void addRoutes(i8.z graph, Object historyContent, List arguments, int flags) {
        try {
            t9.u.z(graph, QUEUE_ROUTE, arguments, new j1.o(true, 0x4d510001, new Route(historyContent, QUEUE)), flags);
            t9.u.z(graph, CONTINUE_ROUTE, arguments, new j1.o(true, 0x4d510002, new Route(historyContent, CONTINUE)),
                    flags);
        } catch (Throwable t) {
            Log.w(TAG, "routes not added: " + t);
        }
    }

    /** Route content: the History screen, with the ViewModel it creates tagged with our mode. */
    static final class Route implements Function4<Object, Object, Object, Object, Object> {
        private final Function4 history;
        private final int mode;

        Route(Object history, int mode) {
            this.history = (Function4) history;
            this.mode = mode;
        }

        @Override
        public Object invoke(Object scope, Object entry, Object composer, Object changed) {
            int before = pending;
            pending = mode;
            try {
                return history.invoke(scope, entry, composer, changed);
            } finally {
                pending = before;
            }
        }
    }

    /** Tags a History ViewModel created while one of our routes is composing. */
    static void claim(Object viewModel) {
        int mode = pending;
        if (mode != NONE) {
            MODES.put(viewModel, mode);
        }
    }

    static int modeOf(Object viewModel) {
        Integer m = MODES.get(viewModel);
        return m == null ? NONE : m;
    }

    /** History screen (zb.a.b), once it has its ViewModel: which texts the screen shows. */
    public static void enter(Object viewModel) {
        screenMode = modeOf(viewModel);
    }

    /** Built in the History ViewModel's constructor (source of oc.x.e): our list in our modes. */
    public static Flow historyFlow(final Object viewModel, Flow history, Flow progress) {
        claim(viewModel);
        int mode = modeOf(viewModel);
        if (mode == QUEUE) {
            final String profile = profileOfHistory(viewModel);
            return mapFlow(Queue.changes(), v -> remember(viewModel, Queue.asHistory(profile)));
        }
        if (mode == CONTINUE && progress != null) {
            return FlowKt.combine(history, progress, new Function3<Object, Object, Object, Object>() {
                @Override
                public Object invoke(Object list, Object map, Object continuation) {
                    return remember(viewModel, inProgress((List) list, (Map) map));
                }
            });
        }
        return history;
    }

    private static List<Object> remember(Object viewModel, List<Object> shown) {
        SHOWN.put(viewModel, shown);
        return shown;
    }

    private static String profileOfHistory(Object viewModel) {
        try {
            return ((oc.x) viewModel).b.c.d();
        } catch (Throwable t) {
            return "";
        }
    }

    /** Entries started and at most {@link #MAX_WATCHED} watched, newest first, one per series. */
    static List<Object> inProgress(List history, Map progress) {
        List<Object> out = new ArrayList<>();
        Set<String> series = new HashSet<>();
        if (history == null) {
            return out;
        }
        for (Object o : history) {
            if (!(o instanceof fb.c)) {
                continue;
            }
            fb.c e = (fb.c) o;
            if (e.q || e.c == null || e.b == null) {
                continue;
            }
            boolean anime = e.c.startsWith("anime");
            if (!anime && !"movie".equals(e.c) && !"tv".equals(e.c)) {
                continue;
            }
            Float f = null;
            if (progress != null) {
                Object v = progress.get(progressKey(e));
                if (v == null) {
                    v = progress.get(e.b);
                }
                f = v instanceof Number ? ((Number) v).floatValue() : null;
            }
            if (f == null && e.k != null && e.l != null && e.l > 0) {
                f = (float) e.k / e.l;
            }
            if (f == null || f <= MIN_WATCHED || f > MAX_WATCHED) {
                continue;
            }
            String show = seriesKey(e);
            if (show != null && !series.add(show)) {
                continue; // an older episode of a series already listed
            }
            out.add(e);
        }
        return out;
    }

    /**
     * Key of the entry's resume position in the watch_progress map, built the way the History
     * screen builds it (zb.d): movie:ID, tv:ID:SEASON:EPISODE (0 when missing), anime:ID. The ID
     * comes from the history id (movie_ID / tv_ID), else from the TMDB id.
     */
    static String progressKey(fb.c e) {
        if (e.c.startsWith("anime")) {
            return e.m == null ? null : "anime:" + e.m;
        }
        boolean movie = "movie".equals(e.c);
        Integer id = toInt(stripPrefix(e.b, movie ? "movie_" : "tv_"));
        if (id == null) {
            id = toInt(e.m);
        }
        if (id == null) {
            return null;
        }
        if (movie) {
            return "movie:" + id;
        }
        return "tv:" + id + ":" + (e.n == null ? 0 : e.n) + ":" + (e.o == null ? 0 : e.o);
    }

    private static String stripPrefix(String s, String prefix) {
        return s.startsWith(prefix) ? s.substring(prefix.length()) : s;
    }

    private static Integer toInt(String s) {
        if (s == null) {
            return null;
        }
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String seriesKey(fb.c e) {
        if (e.c.equals("movie") || e.c.endsWith("_movie")) {
            return null;
        }
        if (e.m != null && !e.m.isEmpty()) {
            return e.c + ":" + e.m;
        }
        int s = e.b.indexOf("_s");
        return s > 0 ? e.b.substring(0, s) : e.b;
    }

    // ------------------------------------------------------------------ History screen actions

    /** Remove one entry (kc.g): in the queue it leaves the queue instead of touching history. */
    public static Object removeJob(Object appJob, Object viewModel, String contentId) {
        if (modeOf(viewModel) != QUEUE) {
            return appJob;
        }
        Queue.remove(profileOfHistory(viewModel), contentId);
        return NOOP;
    }

    /** Clear All (oc.x.clearAll): empties the queue, or removes only the listed in-progress titles. */
    public static Object clearJob(Object appJob, Object viewModel) {
        int mode = modeOf(viewModel);
        if (mode == QUEUE) {
            Queue.clear(profileOfHistory(viewModel));
            return NOOP;
        }
        if (mode == CONTINUE) {
            List<Object> shown = SHOWN.get(viewModel);
            if (shown != null) {
                for (Object o : new ArrayList<>(shown)) {
                    removeFromHistory(viewModel, ((fb.c) o).b);
                }
            }
            return NOOP;
        }
        return appJob;
    }

    private static volatile Constructor<?> removeHistory;

    /** The History screen's own per-item removal (ac.i0 mode 27), launched on the ViewModel. */
    private static void removeFromHistory(Object viewModel, String contentId) {
        try {
            Constructor<?> c = removeHistory;
            if (c == null) {
                c = Class.forName("ac.i0").getDeclaredConstructor(Object.class, Object.class, Continuation.class, int.class);
                c.setAccessible(true);
                removeHistory = c;
            }
            Function2 job = (Function2) c.newInstance(viewModel, contentId, null, 27);
            CoroutineScope scope = androidx.lifecycle.s0.h((androidx.lifecycle.b1) viewModel);
            BuildersKt.launch(scope, kotlin.coroutines.EmptyCoroutineContext.INSTANCE,
                    kotlinx.coroutines.CoroutineStart.DEFAULT, job);
        } catch (Throwable t) {
            Log.w(TAG, "could not remove " + contentId + " from history: " + t);
        }
    }

    static final Function2<Object, Object, Object> NOOP = (scope, continuation) -> Unit.INSTANCE;

    // ------------------------------------------------------------------ Queue button

    /**
     * Called right after the Favourite button (bc.a.b) on movie and TV show pages, with the same
     * arguments, so the patch can reuse that call's registers: draws a Queue button next to it with
     * the same modifier.
     */
    public static void queueAfterButton(String label, c2.f icon, Function0 favouriteClick, p1.r modifier,
                                        boolean flag, b1.u composer, int changed, int defaults) {
        queueButton(favouriteClick, composer, (defaults & 0x8) != 0 ? null : modifier);
    }

    /**
     * Same, after the round heart button (sb.x.F) of the other movie page layout. Its modifier is
     * sized for an icon, so the Queue button keeps its own size there.
     */
    public static void queueAfterHeart(boolean favourited, Function0 favouriteClick, p1.r modifier, String label,
                                       String label2, b1.u composer, int changed, int defaults) {
        queueButton(favouriteClick, composer, null);
    }

    /**
     * {@code favouriteClick} is the Favourite button's click handler (bc.i or kc.i), which holds the
     * page's ViewModel (field c) and the title's details (field e).
     */
    static void queueButton(Object favouriteClick, b1.u composer, p1.r modifier) {
        final Item item = Item.from(favouriteClick);
        boolean queued = item != null && Queue.contains(item.profile, item.contentId);
        String label = queued ? "Queued" : "Queue";
        c2.f icon = queued ? v0.c.c() : v0.f.c();
        Function0 click = () -> {
            if (item != null) {
                Queue.toggle(item);
            }
            return Unit.INSTANCE;
        };
        bc.a.b(label, icon, click, modifier, false, composer, 0, modifier == null ? 0x38 : 0x30);
    }

    /** One queued title, in the shape the History screen opens (movie_ID / tv_ID). */
    static final class Item {
        final String profile;
        final String contentId;
        final String type;
        final String title;
        final String poster;
        final String backdrop;
        final Double rating;
        final String date;
        final String overview;
        final String externalId;
        final long addedAt;

        Item(String profile, String contentId, String type, String title, String poster, String backdrop, Double rating,
             String date, String overview, String externalId, long addedAt) {
            this.profile = profile == null ? "" : profile;
            this.contentId = contentId;
            this.type = type;
            this.title = title == null ? "" : title;
            this.poster = poster;
            this.backdrop = backdrop;
            this.rating = rating;
            this.date = date;
            this.overview = overview;
            this.externalId = externalId;
            this.addedAt = addedAt;
        }

        static Item from(Object favouriteClick) {
            try {
                Object vm = field(favouriteClick, "c");
                Object detail = field(favouriteClick, "e");
                String profile = profileOfDetail(vm);
                if (detail instanceof com.app.mlounge.data.remote.api.TmdbMovieDetailResponse) {
                    com.app.mlounge.data.remote.api.TmdbMovieDetailResponse m =
                            (com.app.mlounge.data.remote.api.TmdbMovieDetailResponse) detail;
                    // getters (obfuscated): d id, k title, f poster, a backdrop, m rating, g release date, e overview
                    return new Item(profile, "movie_" + m.d(), "movie", m.k(), image("w500", m.f()),
                            image("w1280", m.a()), m.m(), m.g(), m.e(), String.valueOf(m.d()), System.currentTimeMillis());
                }
                if (detail instanceof com.app.mlounge.data.remote.api.TmdbTvDetailResponse) {
                    com.app.mlounge.data.remote.api.TmdbTvDetailResponse t =
                            (com.app.mlounge.data.remote.api.TmdbTvDetailResponse) detail;
                    // getters (obfuscated): h id, j name, m poster, a backdrop, p rating, f first air date, l overview
                    return new Item(profile, "tv_" + t.h(), "tv", t.j(), image("w500", t.m()),
                            image("w1280", t.a()), t.p(), t.f(), t.l(), String.valueOf(t.h()), System.currentTimeMillis());
                }
            } catch (Throwable t) {
                Log.w(TAG, "queue button: " + t);
            }
            return null;
        }

        private static String profileOfDetail(Object vm) {
            if (vm instanceof oc.t0) {
                return ((oc.t0) vm).c.c.d();
            }
            if (vm instanceof oc.b3) {
                return ((oc.b3) vm).c.c.d();
            }
            return "";
        }

        fb.c asHistory() {
            return new fb.c(profile, contentId, type, title, poster, backdrop, rating, date, overview, addedAt, null, null,
                    externalId, null, null, null, false, addedAt);
        }
    }

    static String image(String size, String path) {
        return path == null ? null : "https://image.tmdb.org/t/p/" + size + path;
    }

    private static final Map<String, Field> FIELDS = new HashMap<>();

    private static Object field(Object o, String name) throws ReflectiveOperationException {
        String key = o.getClass().getName() + "." + name;
        Field f;
        synchronized (FIELDS) {
            f = FIELDS.get(key);
            if (f == null) {
                f = o.getClass().getDeclaredField(name);
                f.setAccessible(true);
                FIELDS.put(key, f);
            }
        }
        return f.get(o);
    }

    // ------------------------------------------------------------------ queue storage

    /**
     * Queued titles per profile, newest first, kept in memory and written to one file in the app's
     * private storage. Changes bump a Compose state (Queue buttons) and a StateFlow (the queue screen).
     */
    static final class Queue {
        private static final Map<String, List<Item>> BY_PROFILE = new LinkedHashMap<>();
        private static final MutableStateFlow VERSION = StateFlowKt.MutableStateFlow(0);
        private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "chq-queue-writer");
            t.setDaemon(true);
            return t;
        });
        private static Object composeVersion; // b1.g1, created on first use
        private static boolean loaded;
        static File file; // tests point this elsewhere

        static Flow changes() {
            return VERSION;
        }

        static synchronized boolean contains(String profile, String contentId) {
            readComposeVersion();
            load();
            for (Item i : list(profile)) {
                if (i.contentId.equals(contentId)) {
                    return true;
                }
            }
            return false;
        }

        static synchronized List<Object> asHistory(String profile) {
            load();
            List<Object> out = new ArrayList<>();
            for (Item i : list(profile)) {
                out.add(i.asHistory());
            }
            return out;
        }

        static synchronized List<Item> items(String profile) {
            load();
            return new ArrayList<>(list(profile));
        }

        static void toggle(Item item) {
            synchronized (Queue.class) {
                load();
                List<Item> l = list(item.profile);
                boolean removed = l.removeIf(i -> i.contentId.equals(item.contentId));
                if (!removed) {
                    l.add(0, item);
                }
            }
            changed();
        }

        static void remove(String profile, String contentId) {
            synchronized (Queue.class) {
                load();
                list(profile).removeIf(i -> i.contentId.equals(contentId));
            }
            changed();
        }

        static void clear(String profile) {
            synchronized (Queue.class) {
                load();
                list(profile).clear();
            }
            changed();
        }

        private static List<Item> list(String profile) {
            return BY_PROFILE.computeIfAbsent(profile == null ? "" : profile, p -> new ArrayList<>());
        }

        private static void changed() {
            final byte[] data;
            synchronized (Queue.class) {
                data = serialize();
            }
            VERSION.setValue(((Integer) VERSION.getValue()) + 1);
            bumpComposeVersion();
            WRITER.execute(() -> write(data));
        }

        /** Reading the state subscribes the composing Queue button to changes. */
        private static void readComposeVersion() {
            try {
                if (composeVersion == null) {
                    composeVersion = b1.k.m(0);
                }
                ((b1.l3) composeVersion).getValue();
            } catch (Throwable notCompose) {
                // desktop tests have no Compose runtime
            }
        }

        private static void bumpComposeVersion() {
            try {
                if (composeVersion != null) {
                    b1.g1 s = (b1.g1) composeVersion;
                    s.setValue(((Integer) ((b1.l3) composeVersion).getValue()) + 1);
                }
            } catch (Throwable notCompose) {
                // desktop tests have no Compose runtime
            }
        }

        static File file() {
            if (file == null) {
                File dir = null;
                try {
                    Object app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
                    dir = (File) app.getClass().getMethod("getFilesDir").invoke(app);
                } catch (Throwable notAndroid) {
                    dir = new File(System.getProperty("java.io.tmpdir"));
                }
                file = new File(dir, "chq_media_queue.tsv");
            }
            return file;
        }

        private static void load() {
            if (loaded) {
                return;
            }
            loaded = true;
            File f = file();
            if (!f.isFile()) {
                return;
            }
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 8 << 20)];
                int n = 0;
                int r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) {
                    n += r;
                }
                for (String line : new String(buf, 0, n, StandardCharsets.UTF_8).split("\n")) {
                    String[] p = line.split("\t", -1);
                    if (p.length < 11 || p[1].isEmpty()) {
                        continue;
                    }
                    Double rating = null;
                    try {
                        rating = p[6].isEmpty() ? null : Double.valueOf(p[6]);
                    } catch (NumberFormatException ignored) {
                        // leave the rating out
                    }
                    long added;
                    try {
                        added = Long.parseLong(p[10]);
                    } catch (NumberFormatException e) {
                        added = 0;
                    }
                    list(p[0]).add(new Item(p[0], p[1], p[2], p[3], blank(p[4]), blank(p[5]), rating, blank(p[7]),
                            blank(p[8]), blank(p[9]), added));
                }
            } catch (IOException e) {
                Log.w(TAG, "queue file unreadable: " + e);
            }
        }

        private static byte[] serialize() {
            StringBuilder b = new StringBuilder();
            for (List<Item> l : BY_PROFILE.values()) {
                for (Item i : l) {
                    b.append(clean(i.profile)).append('\t').append(clean(i.contentId)).append('\t').append(clean(i.type))
                            .append('\t').append(clean(i.title)).append('\t').append(clean(i.poster)).append('\t')
                            .append(clean(i.backdrop)).append('\t').append(i.rating == null ? "" : i.rating.toString())
                            .append('\t').append(clean(i.date)).append('\t').append(clean(i.overview)).append('\t')
                            .append(clean(i.externalId)).append('\t').append(i.addedAt).append('\n');
                }
            }
            return b.toString().getBytes(StandardCharsets.UTF_8);
        }

        private static void write(byte[] data) {
            File f = file();
            File tmp = new File(f.getPath() + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            } catch (IOException e) {
                Log.w(TAG, "queue not saved: " + e);
                return;
            }
            if (!tmp.renameTo(f)) {
                Log.w(TAG, "queue not saved: rename failed");
            }
        }

        static void flushForTest() throws Exception {
            WRITER.submit(() -> { }).get();
        }

        static synchronized void resetForTest(File f) {
            BY_PROFILE.clear();
            loaded = false;
            file = f;
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
        }

        private static String blank(String s) {
            return s.isEmpty() ? null : s;
        }
    }

    // ------------------------------------------------------------------ flow helper

    interface Fn {
        Object apply(Object v);
    }

    static Flow mapFlow(final Flow upstream, final Fn fn) {
        return new Flow() {
            @Override
            public Object collect(final FlowCollector collector, Continuation continuation) {
                return upstream.collect(new FlowCollector() {
                    @Override
                    public Object emit(Object value, Continuation c) {
                        return collector.emit(fn.apply(value), c);
                    }
                }, continuation);
            }
        };
    }
}
