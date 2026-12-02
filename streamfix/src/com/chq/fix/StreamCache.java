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
 * Locking: REGISTRY_LOCK is always taken before a cache's own monitor, never the reverse.
 */
final class StreamCache {
    static final String TAG = "CHQ-Parallel";

    static final int CHUNK = 2 * 1024 * 1024;
    static final int MAX_WORKERS = 3;
    /** One extra connection is allowed for the chunk a reader is blocked on. */
    static final int URGENT_EXTRA = 1;
    static final long MIN_PARALLEL_LENGTH = 8L * 1024 * 1024;
    static final long BUDGET;
    static final int AHEAD;
    static final int RETRIES = 4;
    static final long IDLE_RELEASE_MS = 30_000;
    static final long STALL_TIMEOUT_MS = 90_000;
    static final int HOST_SMALL_LIMIT = 3;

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

    static final int EMPTY = 0, LOADING = 1, DONE = 2, FAILED = 3;

    static final class Chunk {
        final int index;
        final long start;
        final int size;
        byte[] data;
        int filled;
        int state;
        IOException error;
        Response handoff;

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
        Response resp;
        try {
            resp = client.newCall(request(url, headers, chunkStart, chunkStart + CHUNK - 1)).execute();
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
        Log.d(TAG, "parallel streaming " + (total >> 20) + " MB with " + MAX_WORKERS
                + " connections, RAM budget " + (BUDGET >> 20) + " MB");
        synchronized (c) {
            c.readers = 1;
            c.focus = (int) (chunkStart / CHUNK);
            Chunk first = c.chunk(c.focus);
            first.handoff = resp;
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
            focus = idx;
            pump();
            long lastProgress = System.currentTimeMillis();
            int lastFilled = -1;
            while (true) {
                if (dead) {
                    throw new IOException("stream cache closed");
                }
                if (broken) {
                    throw new IOException("server stopped honouring range requests");
                }
                Chunk c = chunks[idx];
                if (c != null) {
                    if (c.data != null && c.filled > inChunk) {
                        int n = Math.min(len, c.filled - inChunk);
                        System.arraycopy(c.data, inChunk, buf, off, n);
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
                        lastProgress = System.currentTimeMillis();
                    }
                }
                if (c == null || c.state == EMPTY) {
                    pump();
                }
                if (System.currentTimeMillis() - lastProgress > STALL_TIMEOUT_MS) {
                    throw new SocketTimeoutException("no data for " + STALL_TIMEOUT_MS / 1000 + "s");
                }
                try {
                    wait(500);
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

    private void pump() {
        if (dead || broken || focus >= chunkCount) {
            return;
        }
        Chunk f = chunk(focus);
        if (f.state == EMPTY && active < maxWorkers + URGENT_EXTRA) {
            reserve(f.size, true);
            start(f);
        }
        if (readers == 0) {
            return;
        }
        int end = Math.min(chunkCount - 1, focus + AHEAD);
        for (int i = focus + 1; i <= end && active < maxWorkers; i++) {
            Chunk c = chunk(i);
            if (c.state != EMPTY) {
                continue;
            }
            if (!reserve(c.size, false)) {
                break;
            }
            start(c);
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

    private boolean evictOne() {
        int victim = -1;
        int worst = -1;
        for (Integer i : resident) {
            Chunk c = chunks[i];
            if (c.state != DONE || (i >= focus && i <= focus + AHEAD)) {
                continue;
            }
            int distance = Math.abs(i - focus);
            if (distance > worst) {
                worst = distance;
                victim = i;
            }
        }
        if (victim < 0) {
            return false;
        }
        free(chunks[victim]);
        chunks[victim].state = EMPTY;
        return true;
    }

    private void start(Chunk c) {
        c.data = obtain(c.size);
        c.filled = 0;
        c.state = LOADING;
        c.error = null;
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
            synchronized (this) {
                if (dead) {
                    abandon(c);
                    return;
                }
                from = c.start + c.filled;
                url = fetchUrl;
                resp = c.handoff;
                c.handoff = null;
            }
            long to = c.start + c.size - 1;
            try {
                if (resp == null) {
                    resp = client.newCall(request(url, headers, from, to)).execute();
                }
                int code = resp.code();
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
                            c.state = DONE;
                            active--;
                            if (!hardLimited && maxWorkers < MAX_WORKERS && ++cleanStreak >= 16) {
                                maxWorkers++;
                                cleanStreak = 0;
                            }
                            pump();
                            notifyAll();
                        }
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
                if ((code == 403 || code == 404 || code == 410) && !triedOriginal && !url.equals(originalUrl)) {
                    // Redirect target (signed CDN URL) expired: resolve again through the original link.
                    triedOriginal = true;
                    fetchUrl = originalUrl;
                    continue;
                }
                if (code == 429 || code == 503) {
                    synchronized (this) {
                        cleanStreak = 0;
                        if (code == 429) {
                            // Explicit rate/connection limit: stay on one connection for this stream.
                            hardLimited = true;
                            maxWorkers = 1;
                        } else if (maxWorkers > 1) {
                            maxWorkers--; // busy: back off one connection, ramp up again later
                        }
                        Log.w(TAG, "HTTP " + code + ": now using " + maxWorkers + " connection(s)");
                    }
                    last = new HttpStatusException(code);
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
            attempt++;
            if (attempt > RETRIES) {
                fail(c, last);
                return;
            }
            try {
                Thread.sleep(Math.min(4000L, 250L << attempt));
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
                notifyAll();
            }
        }
    }

    private synchronized void fail(Chunk c, IOException e) {
        free(c);
        c.state = FAILED;
        c.error = e != null ? e : new IOException("download failed");
        active--;
        pump();
        notifyAll();
    }

    private void abandon(Chunk c) {
        // Called with the lock held after dispose(): drop the buffer without recycling it.
        c.data = null;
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
        List<Integer> held = new ArrayList<>(resident);
        for (Integer i : held) {
            Chunk c = chunks[i];
            if (c.state != LOADING) {
                free(c);
            }
        }
        for (Chunk c : chunks) {
            if (c != null && c.handoff != null) {
                c.handoff.close();
                c.handoff = null;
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
