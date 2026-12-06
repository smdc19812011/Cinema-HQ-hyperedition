package com.chq.fix;

import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenGL ES 2 side of frame generation: one EGL context, the shaders, and the passes. Used from a
 * single thread (a pipeline's GL thread, or the device check's thread).
 *
 * Frames are copied out of the decoder's SurfaceTexture into RGBA textures. For motion
 * interpolation each frame also gets a luma copy at 1/4 and 1/16 size, and each pair of
 * consecutive frames a motion field with one vector per 16x16 block: a search on the 1/16 image
 * (up to 48 px), refined on the 1/4 image (8 px more), then a 3x3 vector median. In-between frames
 * are drawn by moving both frames along the field to the in-between time and mixing them, falling
 * back towards the nearer real frame where the two disagree (things appearing or disappearing).
 */
final class FrameGenGl {
    static final String TAG = "CHQ-FrameGen";

    static final String VERTEX = ""
            + "attribute vec2 aPos;\n"
            + "uniform mat4 uTexM;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  vUv = (uTexM * vec4(aPos * 0.5 + 0.5, 0.0, 1.0)).xy;\n"
            + "  gl_Position = vec4(aPos, 0.0, 1.0);\n"
            + "}\n";

    private static final String PRECISION = ""
            + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
            + "precision highp float;\n"
            + "#else\n"
            + "precision mediump float;\n"
            + "#endif\n";

    /** Motion vectors are in texture units (-0.5..0.5), stored as two 16-bit values in an RGBA8 texel. */
    private static final String VEC = ""
            + "vec4 packVec(vec2 v) {\n"
            + "  vec2 u = clamp(v + 0.5, 0.0, 1.0) * 65535.0;\n"
            + "  vec2 hi = floor(u / 256.0);\n"
            + "  vec2 lo = u - hi * 256.0;\n"
            + "  return vec4(hi.x, lo.x, hi.y, lo.y) / 255.0;\n"
            + "}\n"
            + "vec2 unpackVec(vec4 c) {\n"
            + "  vec4 b = floor(c * 255.0 + 0.5);\n"
            + "  return vec2(b.x * 256.0 + b.y, b.z * 256.0 + b.w) / 65535.0 - 0.5;\n"
            + "}\n";

    static final String COPY_OES = ""
            + "#extension GL_OES_EGL_image_external : require\n"
            + PRECISION
            + "uniform samplerExternalOES uSrc;\n"
            + "varying vec2 vUv;\n"
            + "void main() { gl_FragColor = vec4(texture2D(uSrc, vUv).rgb, 1.0); }\n";

    /** Shrinks by 4 in each direction: 4 bilinear taps, each the mean of 2x2 source texels. */
    static final String LUMA_DOWN = PRECISION
            + "uniform sampler2D uSrc;\n"
            + "uniform vec2 uSrcTexel;\n"
            + "uniform vec3 uW;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  float l = dot(texture2D(uSrc, vUv + vec2(-1.0, -1.0) * uSrcTexel).rgb, uW)\n"
            + "          + dot(texture2D(uSrc, vUv + vec2( 1.0, -1.0) * uSrcTexel).rgb, uW)\n"
            + "          + dot(texture2D(uSrc, vUv + vec2(-1.0,  1.0) * uSrcTexel).rgb, uW)\n"
            + "          + dot(texture2D(uSrc, vUv + vec2( 1.0,  1.0) * uSrcTexel).rgb, uW);\n"
            + "  l *= 0.25;\n"
            + "  gl_FragColor = vec4(l, l, l, 1.0);\n"
            + "}\n";

    /**
     * One vector per output texel (= 16x16 source block) from a +-3 texel search on the 1/16 images,
     * matching a 5x5 neighbourhood so flat or repetitive blocks still find the right place.
     */
    static final String ME_COARSE = PRECISION + VEC
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform vec2 uTexel;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  float a[25];\n"
            + "  for (int j = 0; j < 5; j++) {\n"
            + "    for (int i = 0; i < 5; i++) {\n"
            + "      a[j * 5 + i] = texture2D(uA, vUv + vec2(float(i - 2), float(j - 2)) * uTexel).r;\n"
            + "    }\n"
            + "  }\n"
            + "  float best = 1.0e9;\n"
            + "  vec2 bestD = vec2(0.0);\n"
            + "  for (int y = -3; y <= 3; y++) {\n"
            + "    for (int x = -3; x <= 3; x++) {\n"
            + "      vec2 d = vec2(float(x), float(y)) * uTexel;\n"
            + "      float c = 0.01 * (abs(float(x)) + abs(float(y)));\n"
            + "      for (int j = 0; j < 5; j++) {\n"
            + "        for (int i = 0; i < 5; i++) {\n"
            + "          vec2 o = vec2(float(i - 2), float(j - 2)) * uTexel;\n"
            + "          c += abs(a[j * 5 + i] - texture2D(uB, vUv + o + d).r);\n"
            + "        }\n"
            + "      }\n"
            + "      if (c < best) { best = c; bestD = d; }\n"
            + "    }\n"
            + "  }\n"
            + "  gl_FragColor = packVec(bestD);\n"
            + "}\n";

    /**
     * Refines each block's vector on the 1/4 images around its starting vector, its eight
     * neighbours' vectors and zero, then fits a sub-texel offset. Run twice: the second run starts
     * from the first one's output, so a good vector spreads into blocks the coarse step got wrong.
     */
    static final String ME_REFINE = PRECISION + VEC
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform sampler2D uCoarse;\n"
            + "uniform vec2 uTexel;\n"
            + "uniform vec2 uVecTexel;\n"
            + "varying vec2 vUv;\n"
            + "float a[16];\n"
            + "float cost(vec2 d) {\n"
            + "  float c = 0.0;\n"
            + "  for (int j = 0; j < 4; j++) {\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "      vec2 o = (vec2(float(i), float(j)) - 1.5) * uTexel;\n"
            + "      c += abs(a[j * 4 + i] - texture2D(uB, vUv + o + d).r);\n"
            + "    }\n"
            + "  }\n"
            + "  return c + 2.0 * length(d / uTexel) * 0.002;\n"
            + "}\n"
            + "void main() {\n"
            + "  for (int j = 0; j < 4; j++) {\n"
            + "    for (int i = 0; i < 4; i++) {\n"
            + "      a[j * 4 + i] = texture2D(uA, vUv + (vec2(float(i), float(j)) - 1.5) * uTexel).r;\n"
            + "    }\n"
            + "  }\n"
            // Search +-3 texels around this block's starting vector, then try the eight neighbours'
            // vectors and zero as they are, then +-1 around whichever won.
            + "  vec2 base = unpackVec(texture2D(uCoarse, vUv));\n"
            + "  float best = 1.0e9;\n"
            + "  vec2 bestD = base;\n"
            + "  for (int y = -3; y <= 3; y++) {\n"
            + "    for (int x = -3; x <= 3; x++) {\n"
            + "      vec2 d = base + vec2(float(x), float(y)) * uTexel;\n"
            + "      float c = cost(d);\n"
            + "      if (c < best) { best = c; bestD = d; }\n"
            + "    }\n"
            + "  }\n"
            + "  vec2 cand[9];\n"
            + "  for (int j = 0; j < 3; j++) {\n"
            + "    for (int i = 0; i < 3; i++) {\n"
            + "      cand[j * 3 + i] = unpackVec(texture2D(uCoarse, vUv + vec2(float(i - 1), float(j - 1)) * uVecTexel));\n"
            + "    }\n"
            + "  }\n"
            + "  cand[4] = vec2(0.0);\n"
            + "  for (int k = 0; k < 9; k++) {\n"
            + "    float c = cost(cand[k]);\n"
            + "    if (c < best) { best = c; bestD = cand[k]; }\n"
            + "  }\n"
            + "  base = bestD;\n"
            + "  for (int y = -1; y <= 1; y++) {\n"
            + "    for (int x = -1; x <= 1; x++) {\n"
            + "      if (x == 0 && y == 0) continue;\n"
            + "      vec2 d = base + vec2(float(x), float(y)) * uTexel;\n"
            + "      float c = cost(d);\n"
            + "      if (c < best) { best = c; bestD = d; }\n"
            + "    }\n"
            + "  }\n"
            // Sub-texel step: a block-matching cost is V-shaped around its minimum, so fit two
            // lines through the neighbours' costs on each axis, kept to quarter texels (1 px at full
            // size). A near-perfect match keeps its whole-texel vector, so still pictures stay still.
            + "  float c0 = best;\n"
            + "  float cl = cost(bestD - vec2(uTexel.x, 0.0));\n"
            + "  float cr = cost(bestD + vec2(uTexel.x, 0.0));\n"
            + "  float cu = cost(bestD - vec2(0.0, uTexel.y));\n"
            + "  float cd = cost(bestD + vec2(0.0, uTexel.y));\n"
            + "  float sx = max(cl, cr) - c0;\n"
            + "  float sy = max(cu, cd) - c0;\n"
            + "  vec2 sub = vec2(sx > 1.0e-4 ? (cl - cr) / (2.0 * sx) : 0.0, sy > 1.0e-4 ? (cu - cd) / (2.0 * sy) : 0.0);\n"
            + "  if (c0 < 0.25 * min(cl, cr)) sub.x = 0.0;\n"
            + "  if (c0 < 0.25 * min(cu, cd)) sub.y = 0.0;\n"
            + "  bestD += floor(clamp(sub, -0.5, 0.5) * 4.0 + 0.5) * 0.25 * uTexel;\n"
            + "  gl_FragColor = packVec(bestD);\n"
            + "}\n";

    /**
     * Final per-block step on the full-size frames: +-1 pixel around the refined vector, matching
     * the block's 16x16 pixels (every other one), then the same sub-pixel fit.
     */
    static final String ME_FINE = PRECISION + VEC
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform sampler2D uVec;\n"
            + "uniform vec2 uTexel;\n"
            + "varying vec2 vUv;\n"
            + "const vec3 Y = vec3(0.299, 0.587, 0.114);\n"
            + "float a[64];\n"
            + "float cost(vec2 d) {\n"
            + "  float c = 0.0;\n"
            + "  for (int j = 0; j < 8; j++) {\n"
            + "    for (int i = 0; i < 8; i++) {\n"
            + "      vec2 o = (vec2(float(i), float(j)) * 2.0 - 7.0) * uTexel;\n"
            + "      c += abs(a[j * 8 + i] - dot(texture2D(uB, vUv + o + d).rgb, Y));\n"
            + "    }\n"
            + "  }\n"
            + "  return c;\n"
            + "}\n"
            + "void main() {\n"
            + "  for (int j = 0; j < 8; j++) {\n"
            + "    for (int i = 0; i < 8; i++) {\n"
            + "      a[j * 8 + i] = dot(texture2D(uA, vUv + (vec2(float(i), float(j)) * 2.0 - 7.0) * uTexel).rgb, Y);\n"
            + "    }\n"
            + "  }\n"
            + "  vec2 base = unpackVec(texture2D(uVec, vUv));\n"
            + "  base = floor(base / uTexel + 0.5) * uTexel;\n"
            + "  float best = cost(base);\n"
            + "  vec2 bestD = base;\n"
            + "  for (int y = -1; y <= 1; y++) {\n"
            + "    for (int x = -1; x <= 1; x++) {\n"
            + "      if (x == 0 && y == 0) continue;\n"
            + "      vec2 d = base + vec2(float(x), float(y)) * uTexel;\n"
            + "      float c = cost(d);\n"
            + "      if (c < best) { best = c; bestD = d; }\n"
            + "    }\n"
            + "  }\n"
            + "  float c0 = best;\n"
            + "  float cl = cost(bestD - vec2(uTexel.x, 0.0));\n"
            + "  float cr = cost(bestD + vec2(uTexel.x, 0.0));\n"
            + "  float cu = cost(bestD - vec2(0.0, uTexel.y));\n"
            + "  float cd = cost(bestD + vec2(0.0, uTexel.y));\n"
            + "  float sx = max(cl, cr) - c0;\n"
            + "  float sy = max(cu, cd) - c0;\n"
            + "  vec2 sub = vec2(sx > 1.0e-4 ? (cl - cr) / (2.0 * sx) : 0.0, sy > 1.0e-4 ? (cu - cd) / (2.0 * sy) : 0.0);\n"
            + "  if (c0 < 0.25 * min(cl, cr)) sub.x = 0.0;\n"
            + "  if (c0 < 0.25 * min(cu, cd)) sub.y = 0.0;\n"
            + "  gl_FragColor = packVec(bestD + clamp(sub, -0.5, 0.5) * uTexel);\n"
            + "}\n";

    /** 3x3 vector median: keeps the neighbour vector closest to all the others, which removes stray blocks. */
    static final String SMOOTH = PRECISION + VEC
            + "uniform sampler2D uVec;\n"
            + "uniform vec2 uVecTexel;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  vec2 v[9];\n"
            + "  for (int j = 0; j < 3; j++) {\n"
            + "    for (int i = 0; i < 3; i++) {\n"
            + "      v[j * 3 + i] = unpackVec(texture2D(uVec, vUv + vec2(float(i - 1), float(j - 1)) * uVecTexel));\n"
            + "    }\n"
            + "  }\n"
            + "  float best = 1.0e9;\n"
            + "  vec2 pick = v[4];\n"
            + "  for (int k = 0; k < 9; k++) {\n"
            + "    float s = 0.0;\n"
            + "    for (int m = 0; m < 9; m++) { s += length(v[k] - v[m]); }\n"
            + "    if (s < best) { best = s; pick = v[k]; }\n"
            + "  }\n"
            + "  gl_FragColor = packVec(pick);\n"
            + "}\n";

    /** In-between frame at time uT (0 = frame A, 1 = frame B) from A, B and the A->B motion field. */
    static final String INTERP = PRECISION + VEC
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform sampler2D uVec;\n"
            + "uniform vec2 uVecSize;\n"
            + "uniform float uT;\n"
            + "varying vec2 vUv;\n"
            + "vec2 vecAt(vec2 uv) {\n"
            + "  vec2 p = uv * uVecSize - 0.5;\n"
            + "  vec2 i = floor(p);\n"
            + "  vec2 f = p - i;\n"
            + "  vec2 c = (i + 0.5) / uVecSize;\n"
            + "  vec2 s = 1.0 / uVecSize;\n"
            + "  vec2 v00 = unpackVec(texture2D(uVec, c));\n"
            + "  vec2 v10 = unpackVec(texture2D(uVec, c + vec2(s.x, 0.0)));\n"
            + "  vec2 v01 = unpackVec(texture2D(uVec, c + vec2(0.0, s.y)));\n"
            + "  vec2 v11 = unpackVec(texture2D(uVec, c + s));\n"
            + "  return mix(mix(v00, v10, f.x), mix(v01, v11, f.x), f.y);\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 v = vecAt(vUv);\n"
            + "  vec3 ca = texture2D(uA, vUv - uT * v).rgb;\n"
            + "  vec3 cb = texture2D(uB, vUv + (1.0 - uT) * v).rgb;\n"
            + "  vec3 moved = mix(ca, cb, uT);\n"
            + "  vec3 near = mix(texture2D(uA, vUv).rgb, texture2D(uB, vUv).rgb, smoothstep(0.3, 0.7, uT));\n"
            + "  float agree = 1.0 - smoothstep(0.08, 0.25, length(ca - cb));\n"
            + "  gl_FragColor = vec4(mix(near, moved, agree), 1.0);\n"
            + "}\n";

    // ---- light motion interpolation, for slower GPUs: a 3x3 coarse patch, refine passes with a
    // +-2 search, no full-size pass, and in-between frames from 3 texture reads per pixel instead
    // of 8 (vectors stored filterable at half-pixel steps, up to 64 px per frame).

    static final String ME_COARSE_LIGHT = ME_COARSE.replace("a[25]", "a[9]").replace("< 5;", "< 3;")
            .replace("* 5 + i", "* 3 + i").replace("- 2)", "- 1)")
            .replace("0.01 * (abs", "0.004 * (abs"); // same motion penalty per sample as the 5x5 version

    static final String ME_REFINE_LIGHT = ME_REFINE.replace("= -3; y <= 3;", "= -2; y <= 2;")
            .replace("= -3; x <= 3;", "= -2; x <= 2;");

    /** The vector median, written as two bytes per vector (half pixels, 128 = still) for filtering. */
    static final String SMOOTH_LINEAR = SMOOTH.replace("uniform vec2 uVecTexel;\n",
            "uniform vec2 uVecTexel;\nuniform vec2 uSize;\n").replace("gl_FragColor = packVec(pick);",
            "gl_FragColor = vec4(clamp(floor(pick * uSize * 2.0 + 128.5), 0.0, 255.0) / 255.0, 0.0, 1.0);");

    static final String INTERP_LIGHT = PRECISION
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform sampler2D uVec;\n"
            + "uniform vec2 uSize;\n"
            + "uniform float uT;\n"
            + "varying vec2 vUv;\n"
            + "void main() {\n"
            + "  vec2 v = (texture2D(uVec, vUv).rg * 255.0 - 128.0) * 0.5 / uSize;\n"
            + "  vec3 ca = texture2D(uA, vUv - uT * v).rgb;\n"
            + "  vec3 cb = texture2D(uB, vUv + (1.0 - uT) * v).rgb;\n"
            + "  vec3 near = uT < 0.5 ? ca : cb;\n"
            + "  float agree = 1.0 - smoothstep(0.08, 0.25, length(ca - cb));\n"
            + "  gl_FragColor = vec4(mix(near, mix(ca, cb, uT), agree), 1.0);\n"
            + "}\n";

    static final String BLEND = PRECISION
            + "uniform sampler2D uA;\n"
            + "uniform sampler2D uB;\n"
            + "uniform float uT;\n"
            + "varying vec2 vUv;\n"
            + "void main() { gl_FragColor = vec4(mix(texture2D(uA, vUv).rgb, texture2D(uB, vUv).rgb, uT), 1.0); }\n";

    static final String DRAW = PRECISION
            + "uniform sampler2D uA;\n"
            + "varying vec2 vUv;\n"
            + "void main() { gl_FragColor = vec4(texture2D(uA, vUv).rgb, 1.0); }\n";

    /** All fragment shaders by name (tests compile them with a GLSL ES validator). */
    static Map<String, String> fragmentShaders() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("copy_oes", COPY_OES);
        m.put("luma_down", LUMA_DOWN);
        m.put("me_coarse", ME_COARSE);
        m.put("me_refine", ME_REFINE);
        m.put("me_fine", ME_FINE);
        m.put("smooth", SMOOTH);
        m.put("interp", INTERP);
        m.put("me_coarse_light", ME_COARSE_LIGHT);
        m.put("me_refine_light", ME_REFINE_LIGHT);
        m.put("smooth_linear", SMOOTH_LINEAR);
        m.put("interp_light", INTERP_LIGHT);
        m.put("blend", BLEND);
        m.put("draw", DRAW);
        return m;
    }

    static final float[] IDENTITY = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    private static final int EGL_RECORDABLE_ANDROID = 0x3142;

    EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    EGLConfig config;
    EGLContext context = EGL14.EGL_NO_CONTEXT;
    EGLSurface pbuffer = EGL14.EGL_NO_SURFACE;
    EGLSurface window = EGL14.EGL_NO_SURFACE;
    boolean highp;

    int pCopy;
    int pLuma;
    int pCoarse;
    int pRefine;
    int pFine;
    int pSmooth;
    int pInterp;
    int pCoarseLight;
    int pRefineLight;
    int pSmoothLinear;
    int pInterpLight;
    /** Which motion interpolation variants this GPU's driver accepted. */
    boolean motionFull;
    boolean motionLight;
    int pBlend;
    int pDraw;

    private FloatBuffer quad;
    private int fbo;

    /** Creates the context and a 1x1 offscreen surface and makes them current. */
    boolean init() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, ver, 0, ver, 1)) {
            Log.w(TAG, "no EGL display");
            return false;
        }
        int[] attribs = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT | EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] num = new int[1];
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) || num[0] < 1) {
            Log.w(TAG, "no EGL config");
            return false;
        }
        config = configs[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        if (context == EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "no EGL context");
            return false;
        }
        pbuffer = EGL14.eglCreatePbufferSurface(display, config,
                new int[]{EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
        if (pbuffer == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) {
            Log.w(TAG, "could not make EGL context current");
            return false;
        }
        int[] range = new int[2];
        int[] precision = new int[1];
        GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER, GLES20.GL_HIGH_FLOAT, range, 0, precision, 0);
        highp = precision[0] >= 16;
        quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        int[] f = new int[1];
        GLES20.glGenFramebuffers(1, f, 0);
        fbo = f[0];
        return true;
    }

    /** Compiles the shaders a mode needs; false (and logged) if the driver rejects one. */
    boolean compile(boolean motion) {
        pCopy = program(COPY_OES);
        pDraw = program(DRAW);
        pBlend = program(BLEND);
        boolean ok = pCopy != 0 && pDraw != 0 && pBlend != 0;
        if (motion && ok) {
            pLuma = program(LUMA_DOWN);
            pSmooth = program(SMOOTH);
            pRefine = program(ME_REFINE);
            pCoarseLight = program(ME_COARSE_LIGHT);
            pSmoothLinear = program(SMOOTH_LINEAR);
            pInterpLight = program(INTERP_LIGHT);
            boolean shared = pLuma != 0 && pSmooth != 0;
            motionLight = shared && pCoarseLight != 0 && pSmoothLinear != 0 && pInterpLight != 0
                    && (pRefineLight = program(ME_REFINE_LIGHT)) != 0;
            pCoarse = program(ME_COARSE);
            pFine = program(ME_FINE);
            pInterp = program(INTERP);
            motionFull = shared && pRefine != 0 && pCoarse != 0 && pFine != 0 && pInterp != 0;
            ok = motionFull || motionLight;
        }
        return ok;
    }

    /** Window surface on the real output. */
    boolean attachWindow(Object surface) {
        window = EGL14.eglCreateWindowSurface(display, config, surface, new int[]{EGL14.EGL_NONE}, 0);
        if (window == EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "could not create window surface: 0x" + Integer.toHexString(EGL14.eglGetError()));
            return false;
        }
        return true;
    }

    void detachWindow() {
        if (window != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
            EGL14.eglDestroySurface(display, window);
            window = EGL14.EGL_NO_SURFACE;
        }
    }

    int windowSize(int which) {
        int[] v = new int[1];
        EGL14.eglQuerySurface(display, window, which == 0 ? EGL14.EGL_WIDTH : EGL14.EGL_HEIGHT, v, 0);
        return v[0];
    }

    void makeCurrentOffscreen() {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context);
    }

    boolean makeCurrentWindow() {
        return window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, context);
    }

    /** Shows what was drawn at {@code presentNs} (System.nanoTime clock); false if the window is gone. */
    boolean present(long presentNs) {
        EGLExt.eglPresentationTimeANDROID(display, window, presentNs);
        return EGL14.eglSwapBuffers(display, window);
    }

    void release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            detachWindow();
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            if (pbuffer != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(display, pbuffer);
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(display, context);
            }
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(display);
        }
        display = EGL14.EGL_NO_DISPLAY;
        context = EGL14.EGL_NO_CONTEXT;
        pbuffer = EGL14.EGL_NO_SURFACE;
    }

    // ------------------------------------------------------------------ textures

    static int oesTexture() {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return t[0];
    }

    /** RGBA8 texture; vectors use nearest filtering because their bytes can't be blended. */
    static int texture(int w, int h, boolean linear, ByteBuffer data) {
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        int filter = linear ? GLES20.GL_LINEAR : GLES20.GL_NEAREST;
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, data);
        return t[0];
    }

    static void deleteTextures(int... ids) {
        int n = 0;
        for (int id : ids) {
            if (id != 0) {
                n++;
            }
        }
        if (n == 0) {
            return;
        }
        int[] t = new int[n];
        int k = 0;
        for (int id : ids) {
            if (id != 0) {
                t[k++] = id;
            }
        }
        GLES20.glDeleteTextures(n, t, 0);
    }

    /** One decoded frame and, for motion interpolation, its luma pyramid and the motion field from the frame before. */
    static final class Frame {
        int w;
        int h;
        int rgba;
        int luma4;
        int luma16;
        int vec;
        int vecLinear;
        boolean hasVec;
        /** The vectors are in {@code vecLinear} (light mode), not {@code vec}. */
        boolean vecLight;
        long ts;
        long seq;

        void allocate(int w, int h, boolean motion) {
            this.w = w;
            this.h = h;
            rgba = texture(w, h, true, null);
            if (motion) {
                luma4 = texture(div(w, 4), div(h, 4), true, null);
                luma16 = texture(div(w, 16), div(h, 16), true, null);
                vec = texture(div(w, 16), div(h, 16), false, null);
                vecLinear = texture(div(w, 16), div(h, 16), true, null);
            }
        }

        void free() {
            deleteTextures(rgba, luma4, luma16, vec, vecLinear);
            rgba = luma4 = luma16 = vec = vecLinear = 0;
            hasVec = false;
        }
    }

    static int div(int v, int d) {
        return Math.max(1, (v + d - 1) / d);
    }

    // ------------------------------------------------------------------ passes

    /** Copies the decoder's current image into {@code f} (and builds its luma pyramid for motion mode). */
    void takeFrame(int oesTex, float[] texMatrix, Frame f, boolean motion) {
        target(f.rgba, f.w, f.h);
        use(pCopy, texMatrix);
        bindExternal(pCopy, "uSrc", 0, oesTex);
        drawQuad(pCopy);
        if (motion) {
            downscale(f.rgba, f.w, f.h, f.luma4, div(f.w, 4), div(f.h, 4), true);
            downscale(f.luma4, div(f.w, 4), div(f.h, 4), f.luma16, div(f.w, 16), div(f.h, 16), false);
        }
    }

    private void downscale(int src, int sw, int sh, int dst, int dw, int dh, boolean fromRgb) {
        target(dst, dw, dh);
        use(pLuma, IDENTITY);
        bind(pLuma, "uSrc", 0, src);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(pLuma, "uSrcTexel"), 1f / sw, 1f / sh);
        if (fromRgb) {
            GLES20.glUniform3f(GLES20.glGetUniformLocation(pLuma, "uW"), 0.299f, 0.587f, 0.114f);
        } else {
            GLES20.glUniform3f(GLES20.glGetUniformLocation(pLuma, "uW"), 1f, 0f, 0f);
        }
        drawQuad(pLuma);
    }

    /** Motion field from {@code a} to {@code b}, stored in {@code b.vec}. {@code tmpA}/{@code tmpB} are vector-sized scratch textures. */
    void estimateMotion(Frame a, Frame b, int tmpA, int tmpB, boolean light) {
        int vw = div(b.w, 16);
        int vh = div(b.h, 16);
        int coarse = light ? pCoarseLight : pCoarse;
        target(tmpA, vw, vh);
        use(coarse, IDENTITY);
        bind(coarse, "uA", 0, a.luma16);
        bind(coarse, "uB", 1, b.luma16);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(coarse, "uTexel"), 1f / vw, 1f / vh);
        drawQuad(coarse);

        smooth(tmpA, tmpB, vw, vh); // drop stray coarse vectors before refining around them

        int lw = div(b.w, 4);
        int lh = div(b.h, 4);
        if (light) {
            refine(pRefineLight, a, b, tmpB, tmpA, lw, lh, vw, vh);
            refine(pRefineLight, a, b, tmpA, tmpB, lw, lh, vw, vh);
            target(b.vecLinear, vw, vh);
            use(pSmoothLinear, IDENTITY);
            bind(pSmoothLinear, "uVec", 0, tmpB);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(pSmoothLinear, "uVecTexel"), 1f / vw, 1f / vh);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(pSmoothLinear, "uSize"), b.w, b.h);
            drawQuad(pSmoothLinear);
            b.hasVec = true;
            b.vecLight = true;
            return;
        }
        refine(pRefine, a, b, tmpB, tmpA, lw, lh, vw, vh);
        refine(pRefine, a, b, tmpA, tmpB, lw, lh, vw, vh);

        target(tmpA, vw, vh);
        use(pFine, IDENTITY);
        bind(pFine, "uA", 0, a.rgba);
        bind(pFine, "uB", 1, b.rgba);
        bind(pFine, "uVec", 2, tmpB);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(pFine, "uTexel"), 1f / b.w, 1f / b.h);
        drawQuad(pFine);

        smooth(tmpA, b.vec, vw, vh);
        b.hasVec = true;
        b.vecLight = false;
    }

    private void refine(int prog, Frame a, Frame b, int start, int dst, int lw, int lh, int vw, int vh) {
        target(dst, vw, vh);
        use(prog, IDENTITY);
        bind(prog, "uA", 0, a.luma4);
        bind(prog, "uB", 1, b.luma4);
        bind(prog, "uCoarse", 2, start);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uTexel"), 1f / lw, 1f / lh);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uVecTexel"), 1f / vw, 1f / vh);
        drawQuad(prog);
    }

    private void smooth(int src, int dst, int vw, int vh) {
        target(dst, vw, vh);
        use(pSmooth, IDENTITY);
        bind(pSmooth, "uVec", 0, src);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(pSmooth, "uVecTexel"), 1f / vw, 1f / vh);
        drawQuad(pSmooth);
    }

    /** Draws into the current target (window: {@code fboTex} 0) frame A, or the in-between frame at {@code t}. */
    void output(int fboTex, int w, int h, Frame a, Frame b, float t, int mode) {
        target(fboTex, w, h);
        if (b == null || t <= 0.02f || mode == FrameTiming.OFF) {
            use(pDraw, IDENTITY);
            bind(pDraw, "uA", 0, a.rgba);
            drawQuad(pDraw);
        } else if (t >= 0.98f) {
            use(pDraw, IDENTITY);
            bind(pDraw, "uA", 0, b.rgba);
            drawQuad(pDraw);
        } else if (mode == FrameTiming.MOTION && b.hasVec && b.vecLight && pInterpLight != 0) {
            use(pInterpLight, IDENTITY);
            bind(pInterpLight, "uA", 0, a.rgba);
            bind(pInterpLight, "uB", 1, b.rgba);
            bind(pInterpLight, "uVec", 2, b.vecLinear);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(pInterpLight, "uSize"), b.w, b.h);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(pInterpLight, "uT"), t);
            drawQuad(pInterpLight);
        } else if (mode == FrameTiming.MOTION && b.hasVec && !b.vecLight && pInterp != 0) {
            use(pInterp, IDENTITY);
            bind(pInterp, "uA", 0, a.rgba);
            bind(pInterp, "uB", 1, b.rgba);
            bind(pInterp, "uVec", 2, b.vec);
            GLES20.glUniform2f(GLES20.glGetUniformLocation(pInterp, "uVecSize"), div(b.w, 16), div(b.h, 16));
            GLES20.glUniform1f(GLES20.glGetUniformLocation(pInterp, "uT"), t);
            drawQuad(pInterp);
        } else {
            use(pBlend, IDENTITY);
            bind(pBlend, "uA", 0, a.rgba);
            bind(pBlend, "uB", 1, b.rgba);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(pBlend, "uT"), t);
            drawQuad(pBlend);
        }
    }

    private void target(int tex, int w, int h) {
        if (tex == 0) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        } else {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex, 0);
        }
        GLES20.glViewport(0, 0, w, h);
    }

    private void use(int program, float[] texMatrix) {
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTexM"), 1, false, texMatrix, 0);
    }

    private static void bind(int program, String name, int unit, int tex) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, name), unit);
    }

    private static void bindExternal(int program, String name, int unit, int tex) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, name), unit);
    }

    private void drawQuad(int program) {
        int loc = GLES20.glGetAttribLocation(program, "aPos");
        GLES20.glEnableVertexAttribArray(loc);
        GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 8, quad);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(loc);
    }

    private static int program(String fragment) {
        int vs = shader(GLES20.GL_VERTEX_SHADER, VERTEX);
        int fs = shader(GLES20.GL_FRAGMENT_SHADER, fragment);
        if (vs == 0 || fs == 0) {
            return 0;
        }
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (ok[0] == 0) {
            Log.w(TAG, "shader link failed: " + GLES20.glGetProgramInfoLog(p));
            GLES20.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            Log.w(TAG, "shader compile failed: " + GLES20.glGetShaderInfoLog(s));
            GLES20.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    // ------------------------------------------------------------------ device check

    /**
     * Times each pass at 1080p on this GPU. Returns {copyMs, blendMs, motionMs, interpMs,
     * lightMotionMs, lightInterpMs}; a pass whose shaders don't compile reads -1. Must run on a thread with no other EGL context.
     */
    static double[] benchmark(boolean[] highpOut) {
        FrameGenGl gl = new FrameGenGl();
        double[] r = {-1, -1, -1, -1, -1, -1};
        try {
            if (!gl.init()) {
                return r;
            }
            highpOut[0] = gl.highp;
            boolean basic = gl.compile(false);
            boolean motion = basic && gl.compile(true);
            int w = 1920;
            int h = 1080;
            ByteBuffer noise = ByteBuffer.allocateDirect(w * h * 4);
            java.util.Random rnd = new java.util.Random(7);
            byte[] row = new byte[w * 4];
            for (int y = 0; y < h; y++) {
                rnd.nextBytes(row);
                noise.put(row);
            }
            noise.position(0);
            int src = texture(w, h, true, noise);
            int dst = texture(w, h, true, null);
            Frame a = new Frame();
            Frame b = new Frame();
            a.allocate(w, h, motion);
            b.allocate(w, h, motion);
            if (basic) {
                // A 2D texture stands in for the decoder's external one: same copy shader cost class.
                r[0] = time(gl, 10, () -> {
                    gl.target(a.rgba, w, h);
                    gl.use(gl.pDraw, IDENTITY);
                    bind(gl.pDraw, "uA", 0, src);
                    gl.drawQuad(gl.pDraw);
                });
                r[1] = time(gl, 20, () -> gl.output(dst, w, h, a, a, 0.5f, FrameTiming.BLEND));
            }
            if (motion) {
                gl.target(b.rgba, w, h);
                gl.use(gl.pDraw, IDENTITY);
                bind(gl.pDraw, "uA", 0, src);
                gl.drawQuad(gl.pDraw);
                int tmpA = texture(div(w, 16), div(h, 16), false, null);
                int tmpB = texture(div(w, 16), div(h, 16), false, null);
                double pyramid = time(gl, 6, () -> {
                    gl.downscale(a.rgba, w, h, a.luma4, div(w, 4), div(h, 4), true);
                    gl.downscale(a.luma4, div(w, 4), div(h, 4), a.luma16, div(w, 16), div(h, 16), false);
                });
                gl.downscale(b.rgba, w, h, b.luma4, div(w, 4), div(h, 4), true);
                gl.downscale(b.luma4, div(w, 4), div(h, 4), b.luma16, div(w, 16), div(h, 16), false);
                if (gl.motionFull) {
                    r[2] = pyramid + time(gl, 6, () -> gl.estimateMotion(a, b, tmpA, tmpB, false));
                    r[3] = time(gl, 20, () -> gl.output(dst, w, h, a, b, 0.5f, FrameTiming.MOTION));
                }
                if (gl.motionLight) {
                    r[4] = pyramid + time(gl, 6, () -> gl.estimateMotion(a, b, tmpA, tmpB, true));
                    r[5] = time(gl, 20, () -> gl.output(dst, w, h, a, b, 0.5f, FrameTiming.MOTION));
                }
                deleteTextures(tmpA, tmpB);
            }
            a.free();
            b.free();
            deleteTextures(src, dst);
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                Log.w(TAG, "GL error during device check");
            }
            return r;
        } catch (Throwable t) {
            Log.w(TAG, "device check failed: " + t);
            return r;
        } finally {
            gl.release();
        }
    }

    private static double time(FrameGenGl gl, int runs, Runnable pass) {
        pass.run(); // warm-up: first use compiles and allocates in many drivers
        GLES20.glFinish();
        long start = System.nanoTime();
        for (int i = 0; i < runs; i++) {
            pass.run();
        }
        GLES20.glFinish();
        return (System.nanoTime() - start) / 1e6 / runs;
    }
}
