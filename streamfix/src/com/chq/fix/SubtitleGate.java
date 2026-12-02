package com.chq.fix;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Debounce for subtitle-delay changes. Each delay tap launches a coroutine that waits 500 ms
 * and then rebuilds the media source. Every launch takes a ticket; after the wait only the
 * newest ticket proceeds, so a burst of taps causes one reload instead of one per tap.
 */
public final class SubtitleGate {
    private static final AtomicLong SEQ = new AtomicLong();

    private SubtitleGate() {}

    public static long next() {
        return SEQ.incrementAndGet();
    }

    public static long current() {
        return SEQ.get();
    }
}
