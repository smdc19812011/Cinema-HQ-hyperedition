package com.chq.fix;

import android.net.Uri;
import java.io.IOException;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import okhttp3.OkHttpClient;

/**
 * Media3 DataSource (obfuscated interface x5.h) that serves large progressive files (MKV/MP4
 * from debrid and file hosts) from {@link StreamCache}: parallel ranged downloads plus a RAM
 * cache shared by every reader of the same URL. Anything else (HLS/DASH, small files, POST,
 * hosts without range support, loopback proxies) goes to the app's original OkHttp source,
 * byte-for-byte unchanged.
 *
 * Obfuscated mapping: s() = open, t() = getUri, b() = addTransferListener,
 * x5.l = DataSpec (a uri, c method, d body, e headers, f position, g length).
 */
public final class ParallelDataSource implements x5.h {
    private static final long MIN_BOUNDED_LENGTH = 1024L * 1024L;

    private final OkHttpClient client;
    private final x5.h fallback;

    private boolean useFallback;
    private StreamCache cache;
    private Uri uri;
    private long position;
    private long bytesRemaining;

    ParallelDataSource(OkHttpClient client, x5.h fallback) {
        this.client = client;
        this.fallback = fallback;
    }

    @Override
    public void b(t6.f listener) {
        // Only the fallback reports transfers; the bandwidth meter just feeds HLS/DASH bitrate
        // selection, and adaptive streams always take the fallback path.
        fallback.b(listener);
    }

    @Override
    public long s(x5.l spec) throws IOException {
        uri = spec.a;
        if (eligible(spec)) {
            StreamCache c = StreamCache.acquire(client, spec);
            if (c != null) {
                long pos = spec.f;
                if (pos > c.length) {
                    c.release();
                    throw new IOException("Position " + pos + " beyond end of stream (" + c.length + ")");
                }
                long available = c.length - pos;
                cache = c;
                useFallback = false;
                position = pos;
                bytesRemaining = spec.g == -1 ? available : Math.min(spec.g, available);
                return bytesRemaining;
            }
        }
        useFallback = true;
        return fallback.s(spec);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (useFallback) {
            return fallback.read(buffer, offset, length);
        }
        if (length == 0) {
            return 0;
        }
        if (bytesRemaining == 0) {
            return -1; // C.RESULT_END_OF_INPUT
        }
        int want = (int) Math.min(length, bytesRemaining);
        int n = cache.read(position, buffer, offset, want);
        position += n;
        bytesRemaining -= n;
        return n;
    }

    @Override
    public Uri t() {
        return useFallback ? fallback.t() : uri;
    }

    @Override
    public Map getResponseHeaders() {
        if (useFallback) {
            return fallback.getResponseHeaders();
        }
        return cache != null ? cache.responseHeaders : Collections.emptyMap();
    }

    @Override
    public void close() throws IOException {
        if (useFallback) {
            useFallback = false;
            fallback.close();
            return;
        }
        StreamCache c = cache;
        cache = null;
        if (c != null) {
            c.release();
        }
    }

    private static boolean eligible(x5.l spec) {
        if (spec.c != 1 || spec.d != null) {
            return false; // not a plain GET
        }
        if (spec.g != -1 && spec.g < MIN_BOUNDED_LENGTH) {
            return false; // small bounded read: init segment, byte-range HLS, etc.
        }
        Uri u = spec.a;
        String scheme = u.getScheme();
        if (scheme == null) {
            return false;
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return false;
        }
        String host = u.getHost();
        if (host == null || host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost")) {
            return false; // the app's own loopback HLS proxy
        }
        String path = u.getPath();
        if (path != null) {
            String p = path.toLowerCase(Locale.ROOT);
            if (p.endsWith(".m3u8") || p.endsWith(".m3u") || p.endsWith(".ts") || p.endsWith(".m4s")
                    || p.endsWith(".mpd") || p.endsWith(".vtt") || p.endsWith(".webvtt")
                    || p.endsWith(".srt") || p.endsWith(".ass") || p.endsWith(".ssa")
                    || p.endsWith(".aac") || p.endsWith(".key") || p.endsWith(".json")
                    || p.endsWith(".jpg") || p.endsWith(".png") || p.contains("/key/")) {
                return false;
            }
        }
        return !StreamCache.isHostOptedOut(host) && !StreamCache.isUrlOptedOut(u.toString());
    }
}
