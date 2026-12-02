package x5;
// Compile-only: Media3 DataSource with its real checked-exception signatures.
public interface h extends r5.i {
    void b(t6.f listener);
    void close() throws java.io.IOException;
    default java.util.Map getResponseHeaders() { return java.util.Collections.EMPTY_MAP; }
    long s(l spec) throws java.io.IOException;
    android.net.Uri t();
}
