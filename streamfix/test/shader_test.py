"""Runs FrameGenGl's shipped shaders on Mesa (software GLES2) with synthetic frames of known motion."""
import os, sys, ctypes
os.environ.setdefault("PYOPENGL_PLATFORM", "egl")
os.environ.setdefault("EGL_PLATFORM", "surfaceless")
import numpy as np
from OpenGL import EGL
from OpenGL import GLES2 as gl

SH = sys.argv[1]
def src(name): return open(os.path.join(SH, name)).read()

dpy = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
EGL.eglInitialize(dpy, None, None)
cfg = EGL.EGLConfig(); n = EGL.EGLint()
EGL.eglChooseConfig(dpy, (EGL.EGLint * 13)(EGL.EGL_RED_SIZE, 8, EGL.EGL_GREEN_SIZE, 8, EGL.EGL_BLUE_SIZE, 8,
    EGL.EGL_ALPHA_SIZE, 8, EGL.EGL_RENDERABLE_TYPE, EGL.EGL_OPENGL_ES2_BIT, EGL.EGL_SURFACE_TYPE, EGL.EGL_PBUFFER_BIT,
    EGL.EGL_NONE), ctypes.pointer(cfg), 1, ctypes.pointer(n))
EGL.eglBindAPI(EGL.EGL_OPENGL_ES_API)
ctx = EGL.eglCreateContext(dpy, cfg, EGL.EGL_NO_CONTEXT, (EGL.EGLint * 3)(EGL.EGL_CONTEXT_CLIENT_VERSION, 2, EGL.EGL_NONE))
pb = EGL.eglCreatePbufferSurface(dpy, cfg, (EGL.EGLint * 5)(EGL.EGL_WIDTH, 1, EGL.EGL_HEIGHT, 1, EGL.EGL_NONE))
assert EGL.eglMakeCurrent(dpy, pb, pb, ctx)

def compile_prog(frag):
    def sh(t, s):
        h = gl.glCreateShader(t); gl.glShaderSource(h, s); gl.glCompileShader(h)
        if not gl.glGetShaderiv(h, gl.GL_COMPILE_STATUS):
            raise SystemExit("compile failed: " + gl.glGetShaderInfoLog(h).decode())
        return h
    p = gl.glCreateProgram()
    gl.glAttachShader(p, sh(gl.GL_VERTEX_SHADER, src("vertex.vert")))
    gl.glAttachShader(p, sh(gl.GL_FRAGMENT_SHADER, src(frag)))
    gl.glLinkProgram(p)
    if not gl.glGetProgramiv(p, gl.GL_LINK_STATUS):
        raise SystemExit("link failed: " + gl.glGetProgramInfoLog(p).decode())
    return p

P = {k: compile_prog(k + ".frag") for k in ["luma_down", "me_coarse", "me_refine", "me_fine", "smooth", "interp", "blend", "draw",
                                         "me_coarse_light", "me_refine_light", "smooth_linear", "interp_light"]}
IDENT = np.eye(4, dtype=np.float32)
quad = np.array([-1, -1, 1, -1, -1, 1, 1, 1], dtype=np.float32)
fbo = gl.glGenFramebuffers(1)

def tex(w, h, linear, data=None):
    t = gl.glGenTextures(1); gl.glBindTexture(gl.GL_TEXTURE_2D, t)
    f = gl.GL_LINEAR if linear else gl.GL_NEAREST
    for k, v in ((gl.GL_TEXTURE_MIN_FILTER, f), (gl.GL_TEXTURE_MAG_FILTER, f),
                 (gl.GL_TEXTURE_WRAP_S, gl.GL_CLAMP_TO_EDGE), (gl.GL_TEXTURE_WRAP_T, gl.GL_CLAMP_TO_EDGE)):
        gl.glTexParameteri(gl.GL_TEXTURE_2D, k, v)
    gl.glTexImage2D(gl.GL_TEXTURE_2D, 0, gl.GL_RGBA, w, h, 0, gl.GL_RGBA, gl.GL_UNSIGNED_BYTE, data)
    return t

def run(prog, target, w, h, texs, uniforms):
    gl.glBindFramebuffer(gl.GL_FRAMEBUFFER, fbo)
    gl.glFramebufferTexture2D(gl.GL_FRAMEBUFFER, gl.GL_COLOR_ATTACHMENT0, gl.GL_TEXTURE_2D, target, 0)
    assert gl.glCheckFramebufferStatus(gl.GL_FRAMEBUFFER) == gl.GL_FRAMEBUFFER_COMPLETE
    gl.glViewport(0, 0, w, h)
    gl.glUseProgram(prog)
    gl.glUniformMatrix4fv(gl.glGetUniformLocation(prog, "uTexM"), 1, False, IDENT)
    for unit, (name, t) in enumerate(texs):
        gl.glActiveTexture(gl.GL_TEXTURE0 + unit); gl.glBindTexture(gl.GL_TEXTURE_2D, t)
        gl.glUniform1i(gl.glGetUniformLocation(prog, name), unit)
    for name, v in uniforms.items():
        loc = gl.glGetUniformLocation(prog, name)
        if len(v) == 1: gl.glUniform1f(loc, *v)
        elif len(v) == 2: gl.glUniform2f(loc, *v)
        else: gl.glUniform3f(loc, *v)
    loc = gl.glGetAttribLocation(prog, "aPos")
    gl.glEnableVertexAttribArray(loc)
    gl.glVertexAttribPointer(loc, 2, gl.GL_FLOAT, False, 8, quad)
    gl.glDrawArrays(gl.GL_TRIANGLE_STRIP, 0, 4)

def read(w, h):
    buf = np.zeros((h, w, 4), dtype=np.uint8)
    gl.glReadPixels(0, 0, w, h, gl.GL_RGBA, gl.GL_UNSIGNED_BYTE, buf)
    return buf

def div(v, d): return max(1, (v + d - 1) // d)

W, H = 960, 544
rng = np.random.default_rng(5)
def scene(seed):
    r = np.random.default_rng(seed)
    base = r.random((H // 8 + 8, W // 8 + 8, 3))
    img = np.kron(base, np.ones((8, 8, 1)))  # blocky detail
    k = np.ones(5) / 5  # soften so sub-block matching is smooth
    for ax in (0, 1):
        img = np.apply_along_axis(lambda m: np.convolve(m, k, mode="same"), ax, img)
    return img

BIG = scene(1)
def view(x0, y0):
    """Frame whose pixel (x, y) shows world point (x + x0, y + y0); float offsets are interpolated."""
    xi, yi = int(np.floor(x0)), int(np.floor(y0)); fx, fy = x0 - xi, y0 - yi
    a = BIG[24 + yi:24 + yi + H + 1, 24 + xi:24 + xi + W + 1]
    out = (a[:-1, :-1] * (1 - fx) * (1 - fy) + a[:-1, 1:] * fx * (1 - fy) + a[1:, :-1] * (1 - fx) * fy + a[1:, 1:] * fx * fy)
    return out

def rgba(img):
    o = np.empty((H, W, 4), np.uint8); o[..., :3] = np.clip(img * 255 + 0.5, 0, 255); o[..., 3] = 255
    return o

def frame(img):
    t = tex(W, H, True, rgba(img))
    l4 = tex(div(W, 4), div(H, 4), True); l16 = tex(div(W, 16), div(H, 16), True)
    run(P["luma_down"], l4, div(W, 4), div(H, 4), [("uSrc", t)], {"uSrcTexel": (1 / W, 1 / H), "uW": (0.299, 0.587, 0.114)})
    run(P["luma_down"], l16, div(W, 16), div(H, 16), [("uSrc", l4)], {"uSrcTexel": (1 / div(W, 4), 1 / div(H, 4)), "uW": (1, 0, 0)})
    return t, l4, l16

def unpack(px):
    b = px.astype(np.float64)
    vx = (b[..., 0] * 256 + b[..., 1]) / 65535 - 0.5
    vy = (b[..., 2] * 256 + b[..., 3]) / 65535 - 0.5
    return vx, vy

def motion(fa, fb):
    vw, vh = div(W, 16), div(H, 16)
    ta, tb, out = tex(vw, vh, False), tex(vw, vh, False), tex(vw, vh, False)
    run(P["me_coarse"], ta, vw, vh, [("uA", fa[2]), ("uB", fb[2])], {"uTexel": (1 / vw, 1 / vh)})
    run(P["smooth"], tb, vw, vh, [("uVec", ta)], {"uVecTexel": (1 / vw, 1 / vh)})
    for src_, dst_ in ((tb, ta), (ta, tb)):
        run(P["me_refine"], dst_, vw, vh, [("uA", fa[1]), ("uB", fb[1]), ("uCoarse", src_)],
            {"uTexel": (1 / div(W, 4), 1 / div(H, 4)), "uVecTexel": (1 / vw, 1 / vh)})
    run(P["me_fine"], ta, vw, vh, [("uA", fa[0]), ("uB", fb[0]), ("uVec", tb)], {"uTexel": (1 / W, 1 / H)})
    run(P["smooth"], out, vw, vh, [("uVec", ta)], {"uVecTexel": (1 / vw, 1 / vh)})
    return out, read(vw, vh)

def motion_light(fa, fb):
    vw, vh = div(W, 16), div(H, 16)
    ta, tb, out = tex(vw, vh, False), tex(vw, vh, False), tex(vw, vh, True)
    run(P["me_coarse_light"], ta, vw, vh, [("uA", fa[2]), ("uB", fb[2])], {"uTexel": (1 / vw, 1 / vh)})
    run(P["smooth"], tb, vw, vh, [("uVec", ta)], {"uVecTexel": (1 / vw, 1 / vh)})
    for src_, dst_ in ((tb, ta), (ta, tb)):
        run(P["me_refine_light"], dst_, vw, vh, [("uA", fa[1]), ("uB", fb[1]), ("uCoarse", src_)],
            {"uTexel": (1 / div(W, 4), 1 / div(H, 4)), "uVecTexel": (1 / vw, 1 / vh)})
    run(P["smooth_linear"], out, vw, vh, [("uVec", tb)], {"uVecTexel": (1 / vw, 1 / vh), "uSize": (W, H)})
    return out, read(vw, vh)

def unpack_light(px):
    b = px.astype(np.float64)
    return (b[..., 0] - 128) * 0.5 / W, (b[..., 1] - 128) * 0.5 / H

def interp(fa, fb, vec, t, prog="interp"):
    dst = tex(W, H, True)
    if prog == "interp_light":
        run(P["interp_light"], dst, W, H, [("uA", fa[0]), ("uB", fb[0]), ("uVec", vec)], {"uSize": (W, H), "uT": (t,)})
    elif prog == "interp":
        run(P["interp"], dst, W, H, [("uA", fa[0]), ("uB", fb[0]), ("uVec", vec)],
            {"uVecSize": (div(W, 16), div(H, 16)), "uT": (t,)})
    else:
        run(P["blend"], dst, W, H, [("uA", fa[0]), ("uB", fb[0])], {"uT": (t,)})
    return read(W, H)[..., :3].astype(np.float64) / 255

def psnr(a, b, margin=40):
    a = a[margin:-margin, margin:-margin]; b = b[margin:-margin, margin:-margin]
    mse = np.mean((a - b) ** 2)
    return 99.0 if mse == 0 else 10 * np.log10(1 / mse)

fails = 0
def check(name, ok, detail):
    global fails
    print(("PASS " if ok else "FAIL ") + name + " - " + detail)
    if not ok: fails += 1

# GL texture row 0 is image row 0 here (uploaded as-is), so a scene moving +dx px right and +dy rows
# should give vectors (+dx/W, +dy/H).
for (dx, dy) in [(12, -6), (-30, 20), (3.5, 1.25), (0, 0)]:
    A = view(0, 0); B = view(-dx, -dy)  # content moves by (+dx, +dy)
    fa, fb = frame(A), frame(B)
    vec, px = motion(fa, fb)
    vx, vy = unpack(px)
    inner = (slice(4, -4), slice(4, -4))
    mx, my = np.median(vx[inner]) * W, np.median(vy[inner]) * H
    good = np.mean((np.abs(vx[inner] * W - dx) <= 1.5) & (np.abs(vy[inner] * H - dy) <= 1.5))
    check("ME shift (%g, %g)" % (dx, dy), abs(mx - dx) <= 1.0 and abs(my - dy) <= 1.0 and good > 0.9,
          "median (%.2f, %.2f) px, %.0f%% of blocks within 1.5 px" % (mx, my, good * 100))
    truth = view(-dx / 2, -dy / 2)
    mid = interp(fa, fb, vec, 0.5); bl = interp(fa, fb, vec, 0.5, "blend")
    pm, pb = psnr(mid, truth), psnr(bl, truth)
    ok = (pm >= 30) if (dx, dy) != (0, 0) else pm >= 40
    check("in-between frame (%g, %g)" % (dx, dy), ok and pm >= pb - 0.01,
          "motion %.1f dB vs blend %.1f dB against the true middle frame" % (pm, pb))
    t3 = view(-dx * 0.3, -dy * 0.3)
    p3 = psnr(interp(fa, fb, vec, 0.3), t3)
    check("t=0.3 (%g, %g)" % (dx, dy), p3 >= (30 if (dx, dy) != (0, 0) else 40), "%.1f dB" % p3)

# Light version (slower GPUs): coarser but still well ahead of blending.
for (dx, dy) in [(12, -6), (-30, 20), (3.5, 1.25), (0, 0)]:
    A = view(0, 0); B = view(-dx, -dy)
    fa, fb = frame(A), frame(B)
    vec, px = motion_light(fa, fb)
    vx, vy = unpack_light(px)
    inner = (slice(4, -4), slice(4, -4))
    mx, my = np.median(vx[inner]) * W, np.median(vy[inner]) * H
    good = np.mean((np.abs(vx[inner] * W - dx) <= 1.5) & (np.abs(vy[inner] * H - dy) <= 1.5))
    check("light ME shift (%g, %g)" % (dx, dy), abs(mx - dx) <= 1.0 and abs(my - dy) <= 1.0 and good > 0.85,
          "median (%.2f, %.2f) px, %.0f%% of blocks within 1.5 px" % (mx, my, good * 100))
    truth = view(-dx / 2, -dy / 2)
    pm = psnr(interp(fa, fb, vec, 0.5, "interp_light"), truth)
    pb = psnr(interp(fa, fb, vec, 0.5, "blend"), truth)
    ok = (pm >= 25 and pm >= pb + 6) if (dx, dy) != (0, 0) else (pm >= 40 and pm >= pb - 0.01)
    check("light in-between frame (%g, %g)" % (dx, dy), ok,
          "light motion %.1f dB vs blend %.1f dB against the true middle frame" % (pm, pb))
    p3 = psnr(interp(fa, fb, vec, 0.3, "interp_light"), view(-dx * 0.3, -dy * 0.3))
    check("light t=0.3 (%g, %g)" % (dx, dy), p3 >= (25 if (dx, dy) != (0, 0) else 40), "%.1f dB" % p3)

# Object moving over a still background (things uncovered/covered): must still beat blending.
bgA = view(0, 0)
obj = scene(9)[:160, :200]
def with_obj(x):
    f = bgA.copy(); f[180:340, int(x):int(x) + 200] = obj; return f
A, B, M = with_obj(300), with_obj(340), with_obj(320)
fa, fb = frame(A), frame(B)
vec, _ = motion(fa, fb)
pm, pb = psnr(interp(fa, fb, vec, 0.5), M), psnr(interp(fa, fb, vec, 0.5, "blend"), M)
check("moving object over still background", pm > pb + 3, "motion %.1f dB vs blend %.1f dB" % (pm, pb))
vec, _ = motion_light(fa, fb)
pl = psnr(interp(fa, fb, vec, 0.5, "interp_light"), M)
check("light: moving object over still background", pl > pb + 2, "light motion %.1f dB vs blend %.1f dB" % (pl, pb))
print("ALL PASS" if fails == 0 else "%d FAILED" % fails)
sys.exit(1 if fails else 0)
