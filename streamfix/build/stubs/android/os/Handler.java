package android.os;

// Compile-only stand-in for the Android framework class. Not packaged into the APK.
public class Handler {
    public Handler(Looper looper) {
        throw new UnsupportedOperationException("stub");
    }

    public final boolean post(Runnable r) {
        throw new UnsupportedOperationException("stub");
    }

    public final boolean postDelayed(Runnable r, long delayMillis) {
        throw new UnsupportedOperationException("stub");
    }
}
