package android.graphics;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public class SurfaceTexture {
    public interface OnFrameAvailableListener { void onFrameAvailable(SurfaceTexture surfaceTexture); }
    public SurfaceTexture(int texName) { throw new UnsupportedOperationException("stub"); }
    public long getTimestamp() { throw new UnsupportedOperationException("stub"); }
    public void getTransformMatrix(float[] m) { throw new UnsupportedOperationException("stub"); }
    public void release() { throw new UnsupportedOperationException("stub"); }
    public void setOnFrameAvailableListener(OnFrameAvailableListener l, android.os.Handler h) { throw new UnsupportedOperationException("stub"); }
    public void updateTexImage() { throw new UnsupportedOperationException("stub"); }
}
