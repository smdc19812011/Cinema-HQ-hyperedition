package com.chq.fix;

/**
 * The app's update check, pointed at this fork's repository instead of cinemahq.app. The app reads
 * {@code {"Version": <int>, "Changelog": "<text>"}} from {@link #versionUrl()} and offers an update
 * when Version is above {@link #installed()}; the update downloads from {@link #apkUrl()}. Versions
 * use the app's scheme, major * 100 + minor (902 shows as v9.2).
 */
public final class Update {
    static final String RAW = "https://raw.githubusercontent.com/smdc19812011/cinema-hq-hyperedition/main/streamfix/";
    /** This build's version. Must equal "Version" in streamfix/version.json when the APK is published. */
    static final int INSTALLED = 902;

    private Update() {
    }

    /** Replaces "https://cinemahq.app/v/version.json" in the update check (d.i). */
    public static String versionUrl() {
        return RAW + "version.json";
    }

    /** Replaces "https://chq-api.ddns.me/chqdl/release.apk" in the update download (ad.a). */
    public static String apkUrl() {
        return RAW + "CinemaHQ-v9.1-streamfix.apk";
    }

    /** Replaces the app's built-in 901 (v9.1) that the update check compares with (i0.b1). */
    public static int installed() {
        return INSTALLED;
    }
}
