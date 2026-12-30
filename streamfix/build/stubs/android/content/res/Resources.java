// Compile-only stand-in for the Android framework class (constants copied from the Android 14
// framework). Not packaged into the APK.
package android.content.res;

public class Resources {
    public static Resources getSystem() { throw new UnsupportedOperationException("stub"); }
    public android.util.DisplayMetrics getDisplayMetrics() { throw new UnsupportedOperationException("stub"); }
}
