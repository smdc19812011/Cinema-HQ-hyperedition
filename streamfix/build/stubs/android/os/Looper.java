package android.os;

// Compile-only stand-in for the Android framework class. Not packaged into the APK.
public final class Looper {
    public static Looper getMainLooper() {
        throw new UnsupportedOperationException("stub");
    }

    public static Looper myLooper() {
        throw new UnsupportedOperationException("stub");
    }
}
