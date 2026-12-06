package android.opengl;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public class EGL14 {
    public static final int EGL_ALPHA_SIZE = 12321;
    public static final int EGL_BLUE_SIZE = 12322;
    public static final int EGL_CONTEXT_CLIENT_VERSION = 12440;
    public static final int EGL_DEFAULT_DISPLAY = 0;
    public static final int EGL_GREEN_SIZE = 12323;
    public static final int EGL_HEIGHT = 12374;
    public static final int EGL_NONE = 12344;
    public static final int EGL_OPENGL_ES2_BIT = 4;
    public static final int EGL_PBUFFER_BIT = 1;
    public static final int EGL_RED_SIZE = 12324;
    public static final int EGL_RENDERABLE_TYPE = 12352;
    public static final int EGL_SURFACE_TYPE = 12339;
    public static final int EGL_WIDTH = 12375;
    public static final int EGL_WINDOW_BIT = 4;
    public static EGLContext EGL_NO_CONTEXT;
    public static EGLDisplay EGL_NO_DISPLAY;
    public static EGLSurface EGL_NO_SURFACE;
    public static boolean eglChooseConfig(EGLDisplay d, int[] a, int ao, EGLConfig[] c, int co, int s, int[] n, int no) { throw new UnsupportedOperationException("stub"); }
    public static EGLContext eglCreateContext(EGLDisplay d, EGLConfig c, EGLContext s, int[] a, int o) { throw new UnsupportedOperationException("stub"); }
    public static EGLSurface eglCreatePbufferSurface(EGLDisplay d, EGLConfig c, int[] a, int o) { throw new UnsupportedOperationException("stub"); }
    public static EGLSurface eglCreateWindowSurface(EGLDisplay d, EGLConfig c, Object w, int[] a, int o) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglDestroyContext(EGLDisplay d, EGLContext c) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglDestroySurface(EGLDisplay d, EGLSurface s) { throw new UnsupportedOperationException("stub"); }
    public static EGLDisplay eglGetDisplay(int id) { throw new UnsupportedOperationException("stub"); }
    public static int eglGetError() { throw new UnsupportedOperationException("stub"); }
    public static boolean eglInitialize(EGLDisplay d, int[] ma, int mo, int[] mi, int mio) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglMakeCurrent(EGLDisplay d, EGLSurface dr, EGLSurface rd, EGLContext c) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglQuerySurface(EGLDisplay d, EGLSurface s, int a, int[] v, int o) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglReleaseThread() { throw new UnsupportedOperationException("stub"); }
    public static boolean eglSwapBuffers(EGLDisplay d, EGLSurface s) { throw new UnsupportedOperationException("stub"); }
    public static boolean eglTerminate(EGLDisplay d) { throw new UnsupportedOperationException("stub"); }
}
