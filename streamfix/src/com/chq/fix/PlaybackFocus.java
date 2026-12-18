package com.chq.fix;

import android.view.Surface;

/**
 * "Playback focus" setting (on by default): leaves the device's resources to the video.
 * <ul>
 *   <li>While a video plays, source health checks wait (each one downloads a 1 MB sample, 4 at a
 *       time); the ones still queued run once the video stops.</li>
 *   <li>While frame generation is working, its thread runs at display priority, so it's woken in
 *       time for each screen refresh, and the far part of the buffer window downloads over one
 *       connection instead of three. The near buffer ahead of the play position (8 to 32 MB,
 *       depending on memory) keeps all three.</li>
 * </ul>
 */
final class PlaybackFocus {
    private PlaybackFocus() {
    }

    /** A video is on screen right now. */
    static boolean videoPlaying() {
        Surface s = FpsOverlay.surface;
        return FpsOverlay.player != null && s != null && s.isValid();
    }

    /** Source health checks should wait. */
    static boolean holdChecks() {
        return FrameGen.playbackFocus() && videoPlaying();
    }

    /** Connections the buffer may use for chunks beyond the near window. */
    static int farConnections(int normal) {
        return farConnections(normal, FrameGen.playbackFocus(), FrameGen.generating());
    }

    static int farConnections(int normal, boolean focus, boolean generating) {
        return focus && generating ? Math.min(1, normal) : normal;
    }

    /** Thread priority for a new frame generation pipeline. */
    static int pipelinePriority() {
        return pipelinePriority(FrameGen.playbackFocus());
    }

    static int pipelinePriority(boolean focus) {
        return focus ? android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY : android.os.Process.THREAD_PRIORITY_DEFAULT;
    }
}
