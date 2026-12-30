package android.content;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public abstract class Context {
    public static final java.lang.String DISPLAY_SERVICE = "display";
    public static final int MODE_PRIVATE = 0;
    public abstract SharedPreferences getSharedPreferences(String n, int m);
    public abstract Object getSystemService(String n);
    public abstract android.content.res.Resources getResources();
    public abstract java.io.File getCacheDir();
}
