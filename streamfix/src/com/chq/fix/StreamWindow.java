package com.chq.fix;

/**
 * Hook called from the player's onPlaybackStateChanged (ec.r1.i) on STATE_READY. Hands the
 * video's duration to the stream cache so it can size its 20-minute buffer window in bytes.
 */
public final class StreamWindow {
    private StreamWindow() {
    }

    public static void onReady(ec.t1 viewModel) {
        try {
            d6.g0 player = viewModel == null ? null : viewModel.m;
            if (player != null) {
                onDuration(player.p());
            }
        } catch (Throwable ignored) {
            // never let the buffer hook break playback
        }
    }

    public static void onDuration(long durationMs) {
        if (durationMs > 0) {
            StreamCache.onPlayerDuration(durationMs);
        }
    }
}
