package nb;

/** The app's Trakt headers interceptor. R8 dropped its constructor; apply_patches.py puts one back. */
public final class f implements okhttp3.Interceptor {
    public f() {}

    public okhttp3.Response intercept(okhttp3.Interceptor.Chain chain) {
        throw new UnsupportedOperationException("stub");
    }
}
