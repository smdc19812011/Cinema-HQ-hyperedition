package android.net;

// Compile/test-only stand-in for the Android framework class. Not packaged into the APK.
public abstract class Uri {
    public static Uri parse(final String s) {
        return new Uri() {
            @Override public String toString() { return s; }
        };
    }

    public String getScheme() {
        String s = toString();
        int i = s.indexOf(':');
        return i < 0 ? null : s.substring(0, i);
    }

    public String getHost() {
        try { return new java.net.URI(toString()).getHost(); } catch (Exception e) { return null; }
    }

    public String getPath() {
        try { return new java.net.URI(toString()).getPath(); } catch (Exception e) { return null; }
    }
}
