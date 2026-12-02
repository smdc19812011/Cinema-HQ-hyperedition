package com.chq.fix;

import okhttp3.OkHttpClient;

/**
 * Drop-in replacement for the app's OkHttpDataSource.Factory (obfuscated as z5.b). Takes the
 * same per-stream OkHttpClient, so the app's header/cookie interceptors still apply to every
 * request, and keeps the original factory as the fallback path.
 */
public final class ParallelSourceFactory implements x5.g {
    private final OkHttpClient client;
    private final x5.g fallback;

    public ParallelSourceFactory(OkHttpClient client) {
        this.client = client;
        this.fallback = new z5.b(client);
    }

    @Override
    public x5.h a() {
        return new ParallelDataSource(client, fallback.a());
    }
}
