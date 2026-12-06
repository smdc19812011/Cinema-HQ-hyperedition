package android.view;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public final class Choreographer {
    public interface FrameCallback { void doFrame(long frameTimeNanos); }
    public static Choreographer getInstance() { throw new UnsupportedOperationException("stub"); }
    public void postFrameCallback(FrameCallback c) { throw new UnsupportedOperationException("stub"); }
    public void removeFrameCallback(FrameCallback c) { throw new UnsupportedOperationException("stub"); }
}
