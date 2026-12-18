package com.chq.fix;

import android.util.Log;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * One remote file, split into fixed-size chunks that a small worker pool downloads in parallel
 * with HTTP Range requests and keeps in RAM. Every reader of the same URL shares the cache, so
 * a seek back into recently played data, or the full player rebuild the app does when a
 * downloaded subtitle is applied, is served from memory instead of the network.
 *
 * Seek latency rules: when the read position jumps, downloads outside the new window are
 * cancelled so their connections serve the new position at once; the chunk a reader is
 * waiting on is cancelled and retried if it stalls; and the connection count never exceeds
 * {@link #maxWorkers}, which drops when a host signals a connection limit.
 *
 * Buffer window: once the player reports the video's duration, the cache keeps up to
 * {@link #WINDOW_MS} of video ahead of and behind the play position, sized from the file's
 * average bitrate. Chunks spill from RAM to a {@link DiskStore} file in the app's cache dir;
 * the window shrinks to fit when the device lacks the free space.
 *
 * Locking: REGISTRY_LOCK is taken before a cache's own monitor, and a cache's monitor before the
 * DiskStore's, never the reverse.
 */
final class StreamCache {
    static final String TAG = "CHQ-Parallel";

    static final int CHUNK = 2 * 1024 * 1024;
    static final int MAX_WORKERS = 3;
    static final long MIN_PARALLEL_LENGTH = 8L * 1024 * 1024;
    static final long BUDGET;
    static final int AHEAD;
    static final int RETRIES = 4;
    static final long IDLE_RELEASE_MS = 30_000;
    static final long READ_GIVE_UP_MS = 90_000;
    /** No bytes for this long on the chunk a reader waits on: cancel and retry it. Doubles per repeat. */
    static final long STALL_MS = Long.getLong("chq.stallMs", 8_000L);
    static final long STALL_MAX_MS = 30_000;
    static final int HOST_SMALL_LIMIT = 3;
    /** How much video to keep buffered on each side of the play position. */
    static final long WINDOW_MS = 20L * 60_000;
    /** Slots kept spare beyond the window, for in-flight chunks. */
    static final int SLOT_MARGIN = MAX_WORKERS + 4;

    static {
        long max = Runtime.getRuntime().maxMemory();
        long budget = max == Long.MAX_VALUE ? 64L << 20 : max / 8;
        BUDGET = Math.max(24L << 20, Math.min(96L << 20, budget));
        int chunks = (int) (BUDGET / CHUNK);
        AHEAD = Math.max(4, Math.min(16, chunks * 2 / 3));
    }

    private static final ThreadPoolExecutor WORKERS;
    private static final ScheduledThreadPoolExecutor JANITOR;

    static {
        final AtomicInteger n = new AtomicInteger();
        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "chq-fetch-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        WORKERS = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), tf);
        WORKERS.allowCoreThreadTimeOut(true);
        JANITOR = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "chq-janitor");
            t.setDaemon(true);
            return t;
        });
    }

    private static final Object REGISTRY_LOCK = new Object();
    private static final LinkedHashMap<String, StreamCache> REGISTRY = new LinkedHashMap<>(4, 0.75f, true);
    private static final Set<String> URL_OPT_OUT = Collections.newSetFromMap(
            Collections.synchronizedMap(new LinkedHashMap<String, Boolean>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) {
                    return size() > 256;
                }
            }));
    private static final Map<String, Integer> HOST_SMALL = Collections.synchronizedMap(new HashMap<>());
    private static final ArrayDeque<byte[]> SPARE = new ArrayDeque<>();

    /** ON_DISK: downloaded, no longer in RAM, readable from the disk slot. */
    static final int EMPTY = 0, LOADING = 1, DONE = 2, FAILED = 3, ON_DISK = 4;
    static final int NOT_CANCELLED = 0, CANCEL_STALE = 1, CANCEL_STALL = 2;

    static final class Chunk {
        final int index;
        final long start;
        final int size;
        byte[] data;
        int filled;
        int state;
        IOException error;
        /** Probe response that already carries this chunk's first bytes. */
        Response handoff;
        Call handoffCall;
        /** In-flight request, so a seek or stall can cancel it. */
        Call call;
        int cancel;
        long lastProgress;
        long stallMs = STALL_MS;
        /** Disk slot holding a copy of this chunk, or -1. Valid once {@code onDisk}. */
        int slot = -1;
        boolean onDisk;
        boolean writing;

        Chunk(int index, long start, int size) {
            this.index = index;
            this.start = start;
            this.size = size;
        }
    }

    static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    final String key;
    final String originalUrl;
    final long length;
    final Map responseHeaders;
    private final OkHttpClient client;
    private final Map<String, String> headers;
    private final int chunkCount;
    private final Chunk[] chunks;
    private final Set<Integer> resident = new HashSet<>();
    private volatile String fetchUrl;

    private int readers;
    private boolean dead;
    private boolean broken;
    private int maxWorkers = MAX_WORKERS;
    private boolean hardLimited;
    private int cleanStreak;
    private int active;
    private int focus;
    private long bytesHeld;
    private ScheduledFuture<?> idleTask;

    private static volatile StreamCache lastActive;
    private long durationMs;
    private int aheadChunks = AHEAD;
    private int backChunks;
    private boolean windowFull;
    /** Far-window scan resumes here; everything before it was already present. */
    private int scanFrom = 1;
    private DiskStore disk;
    private final ArrayDeque<Integer> freeSlots = new ArrayDeque<>();
    private final Set<Integer> diskResident = new HashSet<>();

    private StreamCache(OkHttpClient client, String key, Map<String, String> headers, long length,
                        String fetchUrl, Map responseHeaders) {
        this.client = client;
        this.key = key;
        this.originalUrl = key;
        this.headers = headers;
        this.length = length;
        this.fetchUrl = fetchUrl;
        this.responseHeaders = responseHeaders;
        this.chunkCount = (int) ((length + CHUNK - 1) / CHUNK);
        this.chunks = new Chunk[chunkCount];
    }

    // ---------------------------------------------------------------- registry

    static boolean isUrlOptedOut(String url) {
        return URL_OPT_OUT.contains(url);
    }

    static boolean isHostOptedOut(String host) {
        Integer n = HOST_SMALL.get(host);
        return n != null && n >= HOST_SMALL_LIMIT;
    }

    /** Returns a cache with one reader reference taken, or null to use the fallback source. */
    static StreamCache acquire(OkHttpClient client, x5.l spec) {
        String key = spec.a.toString();
        synchronized (REGISTRY_LOCK) {
            StreamCache c = REGISTRY.get(key);
            if (c != null && c.tryRetain()) {
                lastActive = c;
                return c;
            }
            if (c != null) {
                REGISTRY.remove(key);
            }
        }
        StreamCache created = probe(client, spec, key);
        if (created == null) {
            return null;
        }
        synchronized (REGISTRY_LOCK) {
            StreamCache existing = REGISTRY.get(key);
            if (existing != null && existing.tryRetain()) {
                created.dispose();
                return existing;
            }
            REGISTRY.put(key, created);
            trimRegistry(created);
        }
        lastActive = created;
        return created;
    }

    private static void trimRegistry(StreamCache keep) {
        Iterator<Map.Entry<String, StreamCache>> it = REGISTRY.entrySet().iterator();
        while (it.hasNext()) {
            StreamCache c = it.next().getValue();
            if (c != keep && c.disposeIfIdle()) {
                it.remove();
            }
        }
    }

    private static StreamCache probe(OkHttpClient client, x5.l spec, String url) {
        Map<String, String> headers = new HashMap<>();
        Map raw = spec.e;
        if (raw != null) {
            for (Object o : raw.entrySet()) {
                Map.Entry e = (Map.Entry) o;
                if (e.getKey() != null && e.getValue() != null) {
                    headers.put(e.getKey().toString(), e.getValue().toString());
                }
            }
        }
        long pos = Math.max(0, spec.f);
        long chunkStart = (pos / CHUNK) * CHUNK;
        Call call;
        Response resp;
        try {
            call = client.newCall(request(url, headers, chunkStart, chunkStart + CHUNK - 1));
            resp = call.execute();
        } catch (Exception e) { // execute() throws IOException at runtime; its throws clause is lost in the dex
            Log.d(TAG, "probe failed, using default source: " + e);
            return null;
        }
        int code = resp.code();
        if (code != 206) {
            if (code == 200) {
                URL_OPT_OUT.add(url);
                Log.d(TAG, "server ignores Range, using default source");
            }
            resp.close();
            return null;
        }
        String contentRange = resp.header("Content-Range");
        long total = parseTotal(contentRange);
        long start = parseStart(contentRange);
        String type = resp.header("Content-Type");
        type = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (total <= 0 || start != chunkStart) {
            URL_OPT_OUT.add(url);
            resp.close();
            return null;
        }
        if (total < MIN_PARALLEL_LENGTH || type.contains("mpegurl") || type.contains("dash")
                || type.contains("mp2t")) {
            URL_OPT_OUT.add(url);
            String host = spec.a.getHost();
            if (host != null) {
                synchronized (HOST_SMALL) {
                    Integer n = HOST_SMALL.get(host);
                    HOST_SMALL.put(host, n == null ? 1 : n + 1);
                }
            }
            resp.close();
            return null;
        }
        StreamCache c = new StreamCache(client, url, headers, total, resp.request().url().toString(),
                headerMap(resp.headers()));
        Log.d(TAG, "parallel streaming " + (total >> 20) + " MB with up to " + MAX_WORKERS
                + " connections, RAM budget " + (BUDGET >> 20) + " MB");
        synchronized (c) {
            c.readers = 1;
            c.focus = (int) (chunkStart / CHUNK);
            Chunk first = c.chunk(c.focus);
            first.handoff = resp;
            first.handoffCall = call;
            c.start(first);
            c.pump();
        }
        return c;
    }

    // ---------------------------------------------------------------- reader side

    private synchronized boolean tryRetain() {
        if (dead || broken) {
            return false;
        }
        readers++;
        if (idleTask != null) {
            idleTask.cancel(false);
            idleTask = null;
        }
        return true;
    }

    void release() {
        synchronized (this) {
            if (readers > 0) {
                readers--;
            }
            if (readers > 0 || dead) {
                return;
            }
            if (idleTask != null) {
                idleTask.cancel(false);
            }
            idleTask = JANITOR.schedule(this::expireIfIdle, IDLE_RELEASE_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void expireIfIdle() {
        synchronized (REGISTRY_LOCK) {
            if (disposeIfIdle() && REGISTRY.get(key) == this) {
                REGISTRY.remove(key);
            }
        }
    }

    /** Blocks until at least one byte at {@code pos} is available, then copies what it can. */
    int read(long pos, byte[] buf, int off, int len) throws IOException {
        int idx = (int) (pos / CHUNK);
        int inChunk = (int) (pos - (long) idx * CHUNK);
        synchronized (this) {
            if (focus != idx) {
                boolean jump = idx < focus || idx > focus + 2;
                focus = idx;
                dirty();
                if (jump) {
                    cancelStale();
                }
            }
            pump();
            long waitStart = System.currentTimeMillis();
            long lastProgress = waitStart;
            int lastFilled = -1;
            while (true) {
                if (dead) {
                    throw new IOException("stream cache closed");
                }
                if (broken) {
                    throw new IOException("server stopped honouring range requests");
                }
                Chunk c = chunks[idx];
                long now = System.currentTimeMillis();
                if (c != null && c.state == ON_DISK) {
                    int n = Math.min(len, c.size - inChunk);
                    if (disk != null && disk.read(this, (long) c.slot * CHUNK + inChunk, buf, off, n)) {
                        return n;
                    }
                    loseDisk();
                    continue;
                }
                if (c != null) {
                    if (c.data != null && c.filled > inChunk) {
                        int n = Math.min(len, c.filled - inChunk);
                        System.arraycopy(c.data, inChunk, buf, off, n);
                        if (now - waitStart > 2000) {
                            Log.d(TAG, "waited " + (now - waitStart) + " ms for chunk " + idx);
                        }
                        return n;
                    }
                    if (c.state == FAILED) {
                        IOException e = c.error;
                        c.state = EMPTY;
                        c.error = null;
                        throw e != null ? e : new IOException("chunk download failed");
                    }
                    if (c.filled != lastFilled) {
                        lastFilled = c.filled;
                        lastProgress = now;
                    }
                    if (c.state == LOADING && c.cancel == NOT_CANCELLED && c.call != null
                            && now - c.lastProgress > c.stallMs) {
                        // The connection serving the wanted data has gone quiet: drop it and
                        // retry on a fresh one rather than waiting out the socket read timeout.
                        Log.w(TAG, "chunk " + idx + " stalled " + (now - c.lastProgress) + " ms, retrying");
                        c.stallMs = Math.min(STALL_MAX_MS, c.stallMs * 2);
                        c.cancel = CANCEL_STALL;
                        c.call.cancel();
                    }
                }
                if (c == null || c.state == EMPTY) {
                    pump();
                }
                if (now - lastProgress > READ_GIVE_UP_MS) {
                    throw new SocketTimeoutException("no data for " + READ_GIVE_UP_MS / 1000 + "s");
                }
                try {
                    wait(250);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("read interrupted");
                }
            }
        }
    }

    // ---------------------------------------------------------------- scheduling (lock held)

    private Chunk chunk(int i) {
        Chunk c = chunks[i];
        if (c == null) {
            long start = (long) i * CHUNK;
            c = new Chunk(i, start, (int) Math.min(CHUNK, length - start));
            chunks[i] = c;
        }
        return c;
    }

    private boolean inWindow(int i) {
        return i >= focus - 1 && i <= focus + AHEAD;
    }

    /** Cancels downloads that are no longer near the read position, freeing their connections. */
    private void cancelStale() {
        for (Integer i : resident) {
            Chunk c = chunks[i];
            if (c.state == LOADING && c.cancel == NOT_CANCELLED && !inWindow(i)) {
                c.cancel = CANCEL_STALE;
                if (c.call != null) {
                    c.call.cancel();
                }
            }
        }
    }

    private void pump() {
        if (dead || broken || focus >= chunkCount) {
            return;
        }
        Chunk f = chunk(focus);
        if (f.state == EMPTY) {
            if (active >= maxWorkers) {
                makeRoomFor(focus);
            }
            if (active < maxWorkers) {
                reserve(f.size, true);
                start(f);
            }
        }
        if (readers == 0 || windowFull) {
            return;
        }
        // Near the play position first: this is what the player reads next.
        int nearEnd = Math.min(chunkCount - 1, focus + AHEAD);
        for (int i = focus + 1; i <= nearEnd; i++) {
            if (active >= maxWorkers) {
                return;
            }
            Chunk c = chunk(i);
            if (c.state != EMPTY) {
                continue;
            }
            if (!reserve(c.size, false)) {
                return;
            }
            start(c);
        }
        if (disk == null) {
            windowFull = true;
            return;
        }
        // Then the rest of the window: two chunks ahead for every one behind.
        int farAhead = aheadChunks - AHEAD;
        int steps = Math.max(farAhead, 2 * backChunks);
        for (int k = scanFrom; k <= steps; k++) {
            int fwd = focus + AHEAD + k;
            int back = focus - k / 2;
            if ((k <= farAhead && fwd < chunkCount && !startFar(fwd))
                    || (k % 2 == 0 && k / 2 <= backChunks && back >= 0 && !startFar(back))) {
                scanFrom = k;
                return;
            }
        }
        windowFull = true;
    }

    private void dirty() {
        windowFull = false;
        scanFrom = 1;
    }

    /** Starts a window chunk if it is missing; false when out of connections or memory. */
    private boolean startFar(int i) {
        Chunk c = chunk(i);
        if (c.state != EMPTY) {
            return true;
        }
        if (active >= PlaybackFocus.farConnections(maxWorkers) || !reserve(c.size, false)) {
            return false;
        }
        start(c);
        return true;
    }

    /** All connections busy and the wanted chunk not started: cancel the farthest prefetch. */
    private void makeRoomFor(int wanted) {
        int victim = -1;
        int worst = -1;
        for (Integer i : resident) {
            Chunk c = chunks[i];
            if (c.state == LOADING && c.cancel == NOT_CANCELLED && i != wanted) {
                int d = Math.abs(i - wanted);
                if (d > worst) {
                    worst = d;
                    victim = i;
                }
            }
        }
        if (victim >= 0) {
            Chunk c = chunks[victim];
            c.cancel = CANCEL_STALE;
            if (c.call != null) {
                c.call.cancel();
            }
        }
    }

    /** Frees memory for {@code size} bytes; when {@code force}, proceeds over budget if it must. */
    private boolean reserve(int size, boolean force) {
        while (bytesHeld + size > BUDGET) {
            if (!evictOne()) {
                return force;
            }
        }
        return true;
    }

    /** Frees one chunk's RAM: first one already copied to disk, else the farthest outside the near window. */
    private boolean evictOne() {
        int victim = -1;
        int worst = -1;
        boolean victimOnDisk = false;
        for (Integer i : resident) {
            Chunk c = chunks[i];
            if (c.state != DONE || c.writing) {
                continue;
            }
            int distance = Math.abs(i - focus);
            if (c.onDisk) {
                if (i >= focus && i <= focus + 1) {
                    continue; // being read right now; keep it hot
                }
                if (!victimOnDisk || distance > worst) {
                    victimOnDisk = true;
                    worst = distance;
                    victim = i;
                }
            } else if (!victimOnDisk && !(i >= focus && i <= focus + AHEAD) && distance > worst) {
                worst = distance;
                victim = i;
            }
        }
        if (victim < 0) {
            return false;
        }
        Chunk c = chunks[victim];
        free(c);
        if (c.onDisk) {
            c.state = ON_DISK;
        } else {
            c.state = EMPTY;
            dirty();
        }
        return true;
    }

    /** A disk slot for chunk {@code idx}: a free one, else one held by a chunk outside the window. */
    private int takeSlot(int idx) {
        Integer s = freeSlots.poll();
        if (s != null) {
            return s;
        }
        int lo = focus - backChunks;
        int hi = focus + aheadChunks;
        int victim = -1;
        int worst = -1;
        for (Integer i : diskResident) {
            if (i >= lo && i <= hi) {
                continue;
            }
            int distance = i < focus ? (focus - i) * 2 : i - focus; // drop old history first
            if (distance > worst) {
                worst = distance;
                victim = i;
            }
        }
        if (victim < 0) {
            return -1;
        }
        Chunk v = chunks[victim];
        int slot = v.slot;
        diskResident.remove(victim);
        v.onDisk = false;
        v.slot = -1;
        if (v.state == ON_DISK) {
            v.state = EMPTY;
        }
        return slot;
    }

    /** Lock held. The disk copy is unusable (space reclaimed, I/O error, another stream took it). */
    private void loseDisk() {
        if (disk != null) {
            Log.w(TAG, "disk buffer lost; continuing from RAM");
        }
        disk = null;
        freeSlots.clear();
        for (Integer i : diskResident) {
            Chunk c = chunks[i];
            c.onDisk = false;
            c.slot = -1;
            if (c.state == ON_DISK) {
                c.state = EMPTY;
            }
        }
        diskResident.clear();
        aheadChunks = AHEAD;
        backChunks = 0;
        dirty();
    }

    /** Worker thread, after a chunk completes: copies it to its disk slot. */
    private void persist(Chunk c) {
        int slot;
        DiskStore store;
        synchronized (this) {
            store = disk;
            if (store == null || dead || c.state != DONE || c.onDisk || c.data == null) {
                c.writing = false;
                return;
            }
            slot = takeSlot(c.index);
            if (slot < 0) {
                c.writing = false;
                return;
            }
            c.slot = slot;
        }
        boolean ok = store.write(this, (long) slot * CHUNK, c.data, c.size);
        synchronized (this) {
            c.writing = false;
            if (dead) {
                return;
            }
            if (ok && disk == store) {
                c.onDisk = true;
                diskResident.add(c.index);
            } else {
                c.slot = -1;
                if (disk == store) {
                    loseDisk();
                }
            }
            pump(); // RAM held by this chunk can now be reused for further prefetch
            notifyAll();
        }
    }

    /** Sizes the window from the video's duration; called when the player knows it. */
    synchronized void setDuration(long ms) {
        if (dead || ms <= 0 || ms == durationMs) {
            return;
        }
        durationMs = ms;
        double perMs = (double) length / ms;
        int want = (int) Math.min(chunkCount, Math.ceil(WINDOW_MS * perMs / CHUNK));
        long needBytes = (long) (2L * want + SLOT_MARGIN) * CHUNK;
        long room = DiskStore.available();
        int slots = (int) Math.min(Integer.MAX_VALUE, Math.min(needBytes, room) / CHUNK);
        DiskStore store = slots >= 16 ? DiskStore.claim(this) : null;
        loseDisk();
        if (store == null) {
            Log.d(TAG, "no room for a disk buffer; keeping " + (AHEAD * CHUNK >> 20) + " MB ahead in RAM");
            return;
        }
        disk = store;
        int usable = slots - SLOT_MARGIN;
        int ahead = Math.min(want, usable * 2 / 3);
        int back = Math.min(want, usable - ahead);
        if (ahead < want && back < want) {
            ahead = Math.min(want, usable - back);
        }
        aheadChunks = Math.max(AHEAD, ahead);
        backChunks = back;
        for (int i = 0; i < slots; i++) {
            freeSlots.add(i);
        }
        dirty();
        double chunkMs = CHUNK / perMs;
        Log.d(TAG, String.format(java.util.Locale.ROOT,
                "buffer window %.1f min ahead, %.1f min behind (%d MB/min, up to %d MB on disk)",
                aheadChunks * chunkMs / 60000, backChunks * chunkMs / 60000,
                (long) (perMs * 60000) >> 20, ((long) slots * CHUNK) >> 20));
        pump();
    }

    static void onPlayerDuration(long ms) {
        StreamCache c = lastActive;
        if (c != null) {
            c.setDuration(ms);
        }
    }

    private void start(Chunk c) {
        c.data = obtain(c.size);
        c.filled = 0;
        c.state = LOADING;
        c.error = null;
        c.cancel = NOT_CANCELLED;
        c.lastProgress = System.currentTimeMillis();
        bytesHeld += c.size;
        resident.add(c.index);
        active++;
        WORKERS.execute(() -> download(c));
    }

    private void free(Chunk c) {
        if (c.data != null) {
            recycle(c.data);
            c.data = null;
            bytesHeld -= c.size;
            resident.remove(c.index);
        }
        c.filled = 0;
    }

    // ---------------------------------------------------------------- worker side

    private void download(Chunk c) {
        IOException last = null;
        boolean triedOriginal = false;
        int attempt = 0;
        while (true) {
            Response resp = null;
            long from;
            String url;
            Call call;
            synchronized (this) {
                if (dead) {
                    abandon(c);
                    return;
                }
                if (c.cancel == CANCEL_STALE) {
                    dropStale(c);
                    return;
                }
                c.cancel = NOT_CANCELLED;
                from = c.start + c.filled;
                url = fetchUrl;
                resp = c.handoff;
                call = c.handoffCall;
                c.handoff = null;
                c.handoffCall = null;
                if (call == null) {
                    call = client.newCall(request(url, headers, from, c.start + c.size - 1));
                }
                c.call = call;
                c.lastProgress = System.currentTimeMillis();
            }
            int code = -1;
            try {
                if (resp == null) {
                    resp = call.execute();
                }
                code = resp.code();
                if (code == 206) {
                    if (parseStart(resp.header("Content-Range")) != from) {
                        throw new IOException("unexpected Content-Range " + resp.header("Content-Range"));
                    }
                    ResponseBody body = resp.body();
                    if (body == null) {
                        throw new IOException("empty response body");
                    }
                    if (stream(c, body.byteStream())) {
                        synchronized (this) {
                            c.call = null;
                            c.state = DONE;
                            c.writing = disk != null; // keep it in RAM until persist() copies it
                            c.stallMs = STALL_MS;
                            active--;
                            if (!hardLimited && maxWorkers < MAX_WORKERS && ++cleanStreak >= 16) {
                                maxWorkers++;
                                cleanStreak = 0;
                            }
                            pump();
                            notifyAll();
                        }
                        persist(c);
                    }
                    return;
                }
                if (code == 200) {
                    synchronized (this) {
                        broken = true;
                    }
                    URL_OPT_OUT.add(originalUrl);
                    Log.w(TAG, "server stopped honouring Range; falling back to default source");
                    fail(c, new IOException("range requests no longer supported"));
                    return;
                }
                boolean limitCode = code == 403 || code == 429 || code == 503 || code == 509;
                boolean othersOpen;
                synchronized (this) {
                    othersOpen = active > 1;
                }
                if (limitCode && (othersOpen || code != 403)) {
                    // Too many connections for this host: fewer connections, then retry.
                    synchronized (this) {
                        cleanStreak = 0;
                        if (code != 503) {
                            hardLimited = true;
                        }
                        int target = Math.max(1, Math.min(maxWorkers - 1, active - 1));
                        if (target < maxWorkers) {
                            maxWorkers = target;
                            Log.w(TAG, "HTTP " + code + ": host is limiting connections, now using " + maxWorkers);
                        }
                    }
                    last = new HttpStatusException(code);
                } else if ((code == 403 || code == 404 || code == 410) && !triedOriginal && !url.equals(originalUrl)) {
                    // Redirect target (signed CDN URL) expired: resolve again through the original link.
                    triedOriginal = true;
                    fetchUrl = originalUrl;
                    continue;
                } else if (code >= 500) {
                    last = new HttpStatusException(code);
                } else {
                    fail(c, new HttpStatusException(code));
                    return;
                }
            } catch (IOException e) {
                last = e;
            } catch (RuntimeException e) {
                last = new IOException(e);
            } finally {
                if (resp != null) {
                    resp.close();
                }
            }
            int reason;
            synchronized (this) {
                reason = c.cancel;
                c.call = null;
                if (reason == CANCEL_STALE) {
                    dropStale(c);
                    return;
                }
                if (reason == CANCEL_STALL && maxWorkers > 1) {
                    maxWorkers--; // a host that stalls connections is often over its limit
                    cleanStreak = 0;
                }
            }
            if (reason == CANCEL_STALL) {
                continue; // retry right away on a fresh connection, keeping the bytes we have
            }
            attempt++;
            if (attempt > RETRIES) {
                fail(c, last);
                return;
            }
            long backoff = Math.min(4000L, 250L << attempt);
            if (code == 403 || code == 429 || code == 509) {
                backoff = Math.max(backoff, 1000L);
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                fail(c, new InterruptedIOException("retry interrupted"));
                return;
            }
        }
    }

    /** Copies the body into the chunk; false if the cache was disposed mid-way. */
    private boolean stream(Chunk c, InputStream in) throws IOException {
        while (true) {
            int filled;
            synchronized (this) {
                if (dead) {
                    abandon(c);
                    return false;
                }
                filled = c.filled;
            }
            if (filled >= c.size) {
                return true;
            }
            int n = in.read(c.data, filled, Math.min(64 * 1024, c.size - filled));
            if (n < 0) {
                throw new EOFException("connection closed after " + filled + " of " + c.size + " bytes");
            }
            synchronized (this) {
                c.filled += n;
                c.lastProgress = System.currentTimeMillis();
                notifyAll();
            }
        }
    }

    /** Lock held. A cancelled prefetch: release its slot and memory without an error. */
    private void dropStale(Chunk c) {
        dirty();
        free(c);
        c.call = null;
        c.cancel = NOT_CANCELLED;
        c.state = EMPTY;
        active--;
        pump();
        notifyAll();
    }

    private synchronized void fail(Chunk c, IOException e) {
        dirty();
        free(c);
        c.call = null;
        c.cancel = NOT_CANCELLED;
        c.state = FAILED;
        c.error = e != null ? e : new IOException("download failed");
        active--;
        pump();
        notifyAll();
    }

    private void abandon(Chunk c) {
        // Called with the lock held after dispose(): drop the buffer without recycling it.
        c.data = null;
        c.call = null;
        c.state = EMPTY;
        active--;
    }

    // ---------------------------------------------------------------- disposal

    private synchronized boolean disposeIfIdle() {
        if (readers > 0) {
            return false;
        }
        disposeLocked();
        return true;
    }

    private synchronized void dispose() {
        disposeLocked();
    }

    private void disposeLocked() {
        if (dead) {
            return;
        }
        dead = true;
        if (idleTask != null) {
            idleTask.cancel(false);
            idleTask = null;
        }
        if (disk != null) {
            disk.release(this);
            disk = null;
        }
        if (lastActive == this) {
            lastActive = null;
        }
        List<Integer> held = new ArrayList<>(resident);
        for (Integer i : held) {
            Chunk c = chunks[i];
            if (c.state == LOADING) {
                if (c.call != null) {
                    c.call.cancel();
                }
            } else {
                free(c);
            }
        }
        for (Chunk c : chunks) {
            if (c != null && c.handoff != null) {
                c.handoff.close();
                c.handoff = null;
                c.handoffCall = null;
            }
        }
        notifyAll();
    }

    // ---------------------------------------------------------------- helpers

    private static byte[] obtain(int size) {
        if (size == CHUNK) {
            synchronized (SPARE) {
                byte[] b = SPARE.poll();
                if (b != null) {
                    return b;
                }
            }
        }
        return new byte[size];
    }

    private static void recycle(byte[] b) {
        if (b.length == CHUNK) {
            synchronized (SPARE) {
                if (SPARE.size() < 4) {
                    SPARE.push(b);
                }
            }
        }
    }

    private static Request request(String url, Map<String, String> headers, long from, long to) {
        Request.Builder b = new Request.Builder().url(url);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            b.header(e.getKey(), e.getValue());
        }
        b.header("Range", "bytes=" + from + "-" + to);
        b.header("Accept-Encoding", "identity");
        return b.build();
    }

    private static Map<String, List<String>> headerMap(Headers h) {
        Map<String, List<String>> out = new HashMap<>();
        for (int i = 0; i < h.size(); i++) {
            List<String> values = out.get(h.name(i));
            if (values == null) {
                values = new ArrayList<>();
                out.put(h.name(i), values);
            }
            values.add(h.value(i));
        }
        return out;
    }

    /** "bytes 100-199/1000" -> 1000; -1 if absent or unknown ("*"). */
    static long parseTotal(String contentRange) {
        if (contentRange == null) {
            return -1;
        }
        int slash = contentRange.lastIndexOf('/');
        if (slash < 0) {
            return -1;
        }
        try {
            return Long.parseLong(contentRange.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** "bytes 100-199/1000" -> 100; -1 if malformed. */
    static long parseStart(String contentRange) {
        if (contentRange == null) {
            return -1;
        }
        String s = contentRange.trim();
        if (s.regionMatches(true, 0, "bytes", 0, 5)) {
            s = s.substring(5).trim();
        }
        int dash = s.indexOf('-');
        if (dash <= 0) {
            return -1;
        }
        try {
            return Long.parseLong(s.substring(0, dash).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
