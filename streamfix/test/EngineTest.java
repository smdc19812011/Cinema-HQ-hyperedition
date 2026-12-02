import android.net.Uri;
import com.chq.fix.ParallelSourceFactory;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;

/** JVM tests for the parallel streaming engine against range_server.py. */
public class EngineTest {
    static String base;
    static byte[] ref;
    static int failures;

    public static void main(String[] args) throws Exception {
        base = "http://127.0.0.2:" + args[0];
        try (RandomAccessFile f = new RandomAccessFile(args[1], "r")) {
            ref = new byte[(int) f.length()];
            f.readFully(ref);
        }
        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build();
        ParallelSourceFactory factory = new ParallelSourceFactory(client);

        sequential("1 sequential read, whole file", factory, "/ok/a.mkv");
        randomSeeks("2 300 random seeks", factory, "/ok/b.mkv", 300);
        reopenFromCache("3 reopen after close is served from RAM", factory, "/ok/c.mkv");
        sequential("4 flaky server (503s + dropped connections)", factory, "/flaky/d.mkv");
        randomSeeks("5 flaky server random seeks (engine path)", factory, "/flaky/e.mkv", 60, 1 << 20);
        sequential("6 server without Range support -> default source", factory, "/norange/f.mkv");
        smallFile("7 small file -> default source", factory);
        interrupt("8 interrupted read during a seek", factory, "/slow/g.mkv");
        throughput("9 throughput on a throttled host (4 MB/s per connection)", factory, client);

        seekLatency("10 far seek while prefetching on a throttled host", factory, "/slow/j.mkv");
        sequential("11 host that stalls connections mid-body", factory, "/stall/k.mkv", 24L << 20);
        sequential("12 host capped at 2 connections (403 on the 3rd)", factory, "/limit2/l.mkv", 24L << 20);
        seekLatency("13 far seek on the 2-connection host", factory, "/limit2/m.mkv");
        diskWindow("14 20-minute window: prefetch ahead, keep history on disk", factory, "/ok/w.mkv");
        memoryBound("15 RAM stays within budget");
        System.out.println(failures == 0 ? "ALL TESTS PASSED" : failures + " TEST(S) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static x5.l spec(String path, long pos, long len) {
        return new x5.l(Uri.parse(base + path), 0, 1, null, Collections.emptyMap(), pos, len, null, 0);
    }

    static int retries;

    /** Reads like ExoPlayer's loader: on an I/O error, reopen at the current position (max 6). */
    static long readRange(x5.g factory, String path, long pos, long len, byte[] into) throws Exception {
        long got = 0;
        long want = len;
        int attempts = 0;
        byte[] buf = new byte[37 * 1024];
        while (true) {
            x5.h src = factory.a();
            try {
                long n = src.s(spec(path, pos + got, len == -1 ? -1 : len - got));
                if (want == -1) want = n;
                while (got < want) {
                    int r = src.read(buf, 0, (int) Math.min(buf.length, want - got));
                    if (r == -1) break;
                    System.arraycopy(buf, 0, into, (int) (pos + got), r);
                    got += r;
                }
                return got;
            } catch (java.io.IOException e) {
                if (e instanceof InterruptedIOException || ++attempts > 6) throw e;
                retries++;
                Thread.sleep(200);
            } finally {
                src.close();
            }
        }
    }

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (detail.isEmpty() ? "" : " - " + detail));
        if (!ok) failures++;
    }

    static void sequential(String name, x5.g factory, String path) { sequential(name, factory, path, -1); }

    static void sequential(String name, x5.g factory, String path, long len) {
        try {
            long t0 = System.nanoTime();
            byte[] out = new byte[ref.length];
            long got = readRange(factory, path, 0, len, out);
            double s = (System.nanoTime() - t0) / 1e9;
            int want = len == -1 ? ref.length : (int) len;
            boolean strict = path.startsWith("/stall") || path.startsWith("/limit2");
            check(name, got == want && (!strict || (retries == 0 && s < 20)) && Arrays.equals(out, 0, want, ref, 0, want),
                    String.format("%d MB in %.2fs, %d loader-style retries", got >> 20, s, retries));
            retries = 0;
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static void randomSeeks(String name, x5.g factory, String path, int n) { randomSeeks(name, factory, path, n, 1); }

    static void randomSeeks(String name, x5.g factory, String path, int n, int minLen) {
        try {
            Random r = new Random(42);
            byte[] out = new byte[ref.length];
            int bad = 0;
            for (int i = 0; i < n; i++) {
                long pos = (long) (r.nextDouble() * (ref.length - 1));
                long len = Math.min(ref.length - pos, minLen + r.nextInt(3 * 1024 * 1024));
                if (len < minLen) pos = ref.length - (len = minLen);
                long got = readRange(factory, path, pos, len, out);
                if (got != len || !Arrays.equals(Arrays.copyOfRange(out, (int) pos, (int) (pos + len)),
                        Arrays.copyOfRange(ref, (int) pos, (int) (pos + len)))) {
                    bad++;
                }
            }
            check(name, bad == 0, bad + " mismatches, " + retries + " loader-style retries");
            retries = 0;
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static String get(String path) throws Exception {
        try (java.io.InputStream in = new URL(base + path).openStream()) {
            return new String(in.readAllBytes()).trim();
        }
    }

    static void reopenFromCache(String name, x5.g factory, String path) {
        try {
            byte[] out = new byte[ref.length];
            long pos = 20L << 20;
            readRange(factory, path, pos, 6L << 20, out); // play 6 MB from 20 MB
            Thread.sleep(1500);
            get("/reset");
            // The app rebuilds the player when a subtitle is applied and seeks back: re-read 4 MB.
            long t0 = System.nanoTime();
            long got = readRange(factory, path, pos + (1L << 20), 4L << 20, out);
            double ms = (System.nanoTime() - t0) / 1e6;
            long refetched = 0;
            String starts = get("/starts");
            for (String st : starts.isEmpty() ? new String[0] : starts.split(",")) {
                long s0 = Long.parseLong(st);
                if (s0 >= pos && s0 < pos + (6L << 20)) refetched++;
            }
            boolean same = Arrays.equals(Arrays.copyOfRange(out, (int) (pos + (1 << 20)), (int) (pos + (5 << 20))),
                    Arrays.copyOfRange(ref, (int) (pos + (1 << 20)), (int) (pos + (5 << 20))));
            check(name, got == (4L << 20) && same && refetched == 0,
                    String.format("%d requests for already-played data, re-read took %.1f ms", refetched, ms));
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static void smallFile(String name, x5.g factory) {
        try {
            x5.h src = factory.a();
            long n = src.s(spec("/small/s.mp4", 0, -1));
            byte[] buf = new byte[1 << 20];
            int got = 0, r;
            while (got < buf.length && (r = src.read(buf, got, buf.length - got)) != -1) got += r;
            src.close();
            check(name, got == (1 << 20) && Arrays.equals(buf, Arrays.copyOf(ref, 1 << 20)), "");
        } catch (Throwable e) {
            check(name, false, e.toString());
        }
    }

    static void interrupt(String name, x5.g factory, String path) {
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(() -> {
            try {
                byte[] out = new byte[ref.length];
                readRange(factory, path, 40L << 20, -1, out);
            } catch (Throwable e) {
                err.set(e);
            }
        });
        try {
            t.start();
            Thread.sleep(700);
            t.interrupt();
            t.join(5000);
            check(name, !t.isAlive() && err.get() instanceof InterruptedIOException,
                    String.valueOf(err.get()));
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    /**
     * Plays 6 MB, then jumps 40 MB ahead the way ExoPlayer does on a seek: closes the source and
     * opens a new one at the target. Measures time to the first 512 KB at the new position.
     * The app shows "Seeking Unstable" if the player isn't READY 15 s after a seek.
     */
    static void seekLatency(String name, x5.g factory, String path) {
        try {
            byte[] out = new byte[ref.length];
            readRange(factory, path, 0, 6L << 20, out);
            long target = 46L << 20;
            long t0 = System.nanoTime();
            long got = readRange(factory, path, target, 512 << 10, out);
            double ms = (System.nanoTime() - t0) / 1e6;
            boolean same = Arrays.equals(Arrays.copyOfRange(out, (int) target, (int) target + (512 << 10)),
                    Arrays.copyOfRange(ref, (int) target, (int) target + (512 << 10)));
            check(name, got == (512 << 10) && same && ms < 3000 && retries == 0,
                    String.format("first 512 KB after the seek in %.0f ms, %d loader-style retries", ms, retries));
            retries = 0;
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static java.util.List<Long> starts() throws Exception {
        java.util.List<Long> out = new java.util.ArrayList<>();
        String st = get("/starts");
        for (String x : st.isEmpty() ? new String[0] : st.split(",")) out.add(Long.parseLong(x));
        return out;
    }

    /**
     * Duration chosen so 20 minutes of video = 24 MB (12 chunks). Plays from 0 with the source
     * held open like ExoPlayer does, then checks that the engine fetched the window ahead, and
     * that after playing on to 30 MB a rewind to 8 MB (evicted from RAM) needs no network.
     */
    static void diskWindow(String name, x5.g factory, String path) {
        x5.h src = factory.a();
        try {
            long chunk = 2 << 20;
            long durationMs = (long) (ref.length / (24.0 * (1 << 20)) * 20 * 60_000);
            get("/reset");
            src.s(spec(path, 0, -1));
            byte[] buf = new byte[64 * 1024];
            byte[] out = new byte[ref.length];
            long pos = 0;
            while (pos < (1 << 20)) {
                int r = src.read(buf, 0, buf.length);
                System.arraycopy(buf, 0, out, (int) pos, r);
                pos += r;
            }
            com.chq.fix.StreamWindow.onDuration(durationMs);
            long maxStart = 0;
            for (int i = 0; i < 100 && maxStart < 12 * chunk; i++) {
                Thread.sleep(100);
                for (long st : starts()) maxStart = Math.max(maxStart, st);
            }
            boolean ahead = maxStart >= 12 * chunk;
            while (pos < (30L << 20)) {
                int r = src.read(buf, 0, buf.length);
                System.arraycopy(buf, 0, out, (int) pos, r);
                pos += r;
            }
            Thread.sleep(1500); // let prefetch around 30 MB settle and push old chunks out of RAM
            get("/reset");
            long t0 = System.nanoTime();
            long got = readRange(factory, path, 8L << 20, 4L << 20, out);
            double ms = (System.nanoTime() - t0) / 1e6;
            long refetched = 0;
            for (long st : starts()) if (st >= (8L << 20) && st < (12L << 20)) refetched++;
            boolean same = Arrays.equals(out, 0, (int) pos, ref, 0, (int) pos)
                    && Arrays.equals(Arrays.copyOfRange(out, 8 << 20, 12 << 20), Arrays.copyOfRange(ref, 8 << 20, 12 << 20));
            java.io.File f = new java.io.File(System.getProperty("java.io.tmpdir"), "chq-stream-buffer.bin");
            check(name, ahead && got == (4L << 20) && refetched == 0 && same && f.length() > 0,
                    String.format("fetched ahead to %d MB, rewind to 8 MB: %d requests, %.1f ms, disk file %d MB",
                            maxStart >> 20, refetched, ms, f.length() >> 20));
        } catch (Exception e) {
            check(name, false, e.toString());
        } finally {
            try { src.close(); } catch (Exception ignored) { }
        }
    }

    static void memoryBound(String name) {
        try {
            Class<?> sc = Class.forName("com.chq.fix.StreamCache");
            java.lang.reflect.Field reg = sc.getDeclaredField("REGISTRY"); reg.setAccessible(true);
            java.lang.reflect.Field held = sc.getDeclaredField("bytesHeld"); held.setAccessible(true);
            java.lang.reflect.Field bud = sc.getDeclaredField("BUDGET"); bud.setAccessible(true);
            long budget = bud.getLong(null), max = 0;
            for (Object c : ((java.util.Map<?, ?>) reg.get(null)).values()) {
                synchronized (c) { max = Math.max(max, held.getLong(c)); }
            }
            long limit = budget + 4L * (2 << 20); // + chunks that may be in flight at once
            check(name, max <= limit, String.format("peak cache %d MB, budget %d MB, heap %d MB",
                    max >> 20, budget >> 20, Runtime.getRuntime().maxMemory() >> 20));
        } catch (Exception e) {
            check(name, false, e.toString());
        }
    }

    static void throughput(String name, x5.g factory, OkHttpClient client) {
        try {
            long size = 24L << 20;
            byte[] out = new byte[ref.length];
            long t0 = System.nanoTime();
            readRange(factory, "/slow/h.mkv", 0, size, out);
            double parallel = (System.nanoTime() - t0) / 1e9;
            // Baseline: the app's original single-connection OkHttp source.
            x5.g original = new z5.b(client);
            t0 = System.nanoTime();
            x5.h src = original.a();
            src.s(spec("/slow/i.mkv", 0, size));
            byte[] buf = new byte[64 * 1024];
            long got = 0;
            int r;
            while (got < size && (r = src.read(buf, 0, buf.length)) != -1) got += r;
            src.close();
            double single = (System.nanoTime() - t0) / 1e9;
            check(name, parallel < single, String.format("parallel %.1fs (%.1f MB/s) vs original %.1fs (%.1f MB/s)",
                    parallel, 24 / parallel, single, 24 / single));
        } catch (Throwable e) {
            check(name, false, e.toString());
        }
    }
}
