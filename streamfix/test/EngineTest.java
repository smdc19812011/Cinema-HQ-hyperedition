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

        memoryBound("10 RAM stays within budget");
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

    static void sequential(String name, x5.g factory, String path) {
        try {
            long t0 = System.nanoTime();
            byte[] out = new byte[ref.length];
            long got = readRange(factory, path, 0, -1, out);
            double s = (System.nanoTime() - t0) / 1e9;
            check(name, got == ref.length && Arrays.equals(out, ref),
                    String.format("%d MB in %.2fs", got >> 20, s));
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
