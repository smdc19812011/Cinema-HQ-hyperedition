package android.content;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public interface SharedPreferences {
    interface Editor { Editor putBoolean(String k, boolean v); Editor putInt(String k, int v); Editor putString(String k, String v); void apply(); }
    Editor edit();
    boolean getBoolean(String k, boolean d);
    int getInt(String k, int d);
    String getString(String k, String d);
}
