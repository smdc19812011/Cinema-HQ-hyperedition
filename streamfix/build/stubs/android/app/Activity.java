// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.app;

public class Activity extends android.content.Context {
    public android.view.Window getWindow() { throw new UnsupportedOperationException("stub"); }
    public boolean isFinishing() { throw new UnsupportedOperationException("stub"); }
    public boolean isDestroyed() { throw new UnsupportedOperationException("stub"); }
    public android.content.SharedPreferences getSharedPreferences(String n, int m) { throw new UnsupportedOperationException("stub"); }
    public Object getSystemService(String n) { throw new UnsupportedOperationException("stub"); }
    public android.content.res.Resources getResources() { throw new UnsupportedOperationException("stub"); }
    public java.io.File getCacheDir() { return null; }
}
