package com.chq.fix;

import android.content.Context;
import android.util.Log;

/**
 * The bandwidth-sharing SDKs are removed (build/no_sharing.py), but builds up to v7.4 left an hourly
 * WorkManager job behind for one of them (IMSDK). It survives an update and would wake the app every
 * hour only to fail, so it is cancelled at launch, where the app used to start the SDKs.
 */
public final class Sharing {
    private Sharing() {}

    public static void cancelJobs(Context app) {
        try {
            t9.s work = t9.s.b(app); // WorkManager.getInstance
            work.a("DownloaderSdkQueryWork"); // cancelUniqueWork
            work.a("DownloaderSdkQueryWorkOnce");
        } catch (Throwable t) {
            Log.w("CHQSharing", "couldn't cancel old jobs: " + t);
        }
    }
}
