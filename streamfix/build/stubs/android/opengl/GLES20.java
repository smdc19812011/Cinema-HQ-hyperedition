package android.opengl;

// Compile-only stand-in for the Android framework class (generated; constants copied from the
// Android 14 framework). Not packaged into the APK.
public class GLES20 {
    public static final int GL_CLAMP_TO_EDGE = 33071;
    public static final int GL_COLOR_ATTACHMENT0 = 36064;
    public static final int GL_COMPILE_STATUS = 35713;
    public static final int GL_FLOAT = 5126;
    public static final int GL_FRAGMENT_SHADER = 35632;
    public static final int GL_FRAMEBUFFER = 36160;
    public static final int GL_HIGH_FLOAT = 36338;
    public static final int GL_LINEAR = 9729;
    public static final int GL_LINK_STATUS = 35714;
    public static final int GL_NEAREST = 9728;
    public static final int GL_NO_ERROR = 0;
    public static final int GL_RGBA = 6408;
    public static final int GL_TEXTURE0 = 33984;
    public static final int GL_TEXTURE_2D = 3553;
    public static final int GL_TEXTURE_MAG_FILTER = 10240;
    public static final int GL_TEXTURE_MIN_FILTER = 10241;
    public static final int GL_TEXTURE_WRAP_S = 10242;
    public static final int GL_TEXTURE_WRAP_T = 10243;
    public static final int GL_TRIANGLE_STRIP = 5;
    public static final int GL_UNSIGNED_BYTE = 5121;
    public static final int GL_VERTEX_SHADER = 35633;
    public static void glActiveTexture(int t) { throw new UnsupportedOperationException("stub"); }
    public static void glAttachShader(int p, int s) { throw new UnsupportedOperationException("stub"); }
    public static void glBindFramebuffer(int t, int f) { throw new UnsupportedOperationException("stub"); }
    public static void glBindTexture(int t, int x) { throw new UnsupportedOperationException("stub"); }
    public static void glCompileShader(int s) { throw new UnsupportedOperationException("stub"); }
    public static int glCreateProgram() { throw new UnsupportedOperationException("stub"); }
    public static int glCreateShader(int t) { throw new UnsupportedOperationException("stub"); }
    public static void glDeleteProgram(int p) { throw new UnsupportedOperationException("stub"); }
    public static void glDeleteShader(int s) { throw new UnsupportedOperationException("stub"); }
    public static void glDeleteTextures(int n, int[] t, int o) { throw new UnsupportedOperationException("stub"); }
    public static void glDisableVertexAttribArray(int i) { throw new UnsupportedOperationException("stub"); }
    public static void glDrawArrays(int m, int f, int c) { throw new UnsupportedOperationException("stub"); }
    public static void glEnableVertexAttribArray(int i) { throw new UnsupportedOperationException("stub"); }
    public static void glFinish() { throw new UnsupportedOperationException("stub"); }
    public static void glFramebufferTexture2D(int t, int a, int tt, int x, int l) { throw new UnsupportedOperationException("stub"); }
    public static void glGenFramebuffers(int n, int[] f, int o) { throw new UnsupportedOperationException("stub"); }
    public static void glGenTextures(int n, int[] t, int o) { throw new UnsupportedOperationException("stub"); }
    public static int glGetAttribLocation(int p, String n) { throw new UnsupportedOperationException("stub"); }
    public static int glGetError() { throw new UnsupportedOperationException("stub"); }
    public static String glGetProgramInfoLog(int p) { throw new UnsupportedOperationException("stub"); }
    public static void glGetProgramiv(int p, int n, int[] v, int o) { throw new UnsupportedOperationException("stub"); }
    public static String glGetShaderInfoLog(int s) { throw new UnsupportedOperationException("stub"); }
    public static void glGetShaderPrecisionFormat(int s, int p, int[] r, int ro, int[] pr, int po) { throw new UnsupportedOperationException("stub"); }
    public static void glGetShaderiv(int s, int n, int[] v, int o) { throw new UnsupportedOperationException("stub"); }
    public static int glGetUniformLocation(int p, String n) { throw new UnsupportedOperationException("stub"); }
    public static void glLinkProgram(int p) { throw new UnsupportedOperationException("stub"); }
    public static void glShaderSource(int s, String src) { throw new UnsupportedOperationException("stub"); }
    public static void glTexImage2D(int t, int l, int i, int w, int h, int b, int f, int ty, java.nio.Buffer p) { throw new UnsupportedOperationException("stub"); }
    public static void glTexParameteri(int t, int n, int v) { throw new UnsupportedOperationException("stub"); }
    public static void glUniform1f(int l, float x) { throw new UnsupportedOperationException("stub"); }
    public static void glUniform1i(int l, int x) { throw new UnsupportedOperationException("stub"); }
    public static void glUniform2f(int l, float x, float y) { throw new UnsupportedOperationException("stub"); }
    public static void glUniform3f(int l, float x, float y, float z) { throw new UnsupportedOperationException("stub"); }
    public static void glUniformMatrix4fv(int l, int c, boolean t, float[] v, int o) { throw new UnsupportedOperationException("stub"); }
    public static void glUseProgram(int p) { throw new UnsupportedOperationException("stub"); }
    public static void glVertexAttribPointer(int i, int s, int t, boolean n, int st, java.nio.Buffer p) { throw new UnsupportedOperationException("stub"); }
    public static void glViewport(int x, int y, int w, int h) { throw new UnsupportedOperationException("stub"); }
}
