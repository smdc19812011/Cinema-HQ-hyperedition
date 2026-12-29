"""Draw the Media-HQ artwork: launcher icons, TV banners, splash logos and the opening animation.

Usage: python3 make_brand.py <fonts dir> <out dir>
The fonts dir needs Anton-Regular.ttf and Oswald[wght].ttf (both SIL Open Font License, from
github.com/google/fonts). Output goes to <out>/<type>/<name>, named like the app's resources;
apply_patches.py copies each file over the matching resource in the APK. The video needs ffmpeg.
"""
import math
import os
import subprocess
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

RED = (229, 9, 20)  # the C-flix accent (#E50914)
WHITE = (255, 255, 255)


class Fonts:
    def __init__(self, folder):
        self.heavy = os.path.join(folder, "Anton-Regular.ttf")
        self.thin = os.path.join(folder, "Oswald[wght].ttf")
        if not os.path.exists(self.thin):
            self.thin = os.path.join(folder, "Oswald%5Bwght%5D.ttf")

    def font(self, heavy, size):
        f = ImageFont.truetype(self.heavy if heavy else self.thin, size)
        if not heavy:
            f.set_variation_by_name("ExtraLight")
        return f


def ink(text, font, fill=WHITE):
    """Text drawn white-on-transparent, cropped to its ink. info["top"] is the ink's top edge
    relative to the baseline (negative), so letters can be lined up on a common baseline."""
    l, t, r, b = font.getbbox(text, anchor="ls")
    im = Image.new("RGBA", (r - l + 4, b - t + 4), (0, 0, 0, 0))
    ImageDraw.Draw(im).text((2 - l, 2 - t), text, font=font, fill=fill, anchor="ls")
    box = im.getbbox()
    im = im.crop(box)
    im.info["top"] = t + box[1] - 2
    return im


def cap_size(fonts, heavy, cap):
    """Font size whose capital H is `cap` pixels tall."""
    probe = 400
    h = ink("H", fonts.font(heavy, probe)).height
    return max(1, round(probe * cap / h))


def wordmark(fonts, cap, bar=True):
    """MEDIA (heavy) + HQ (thin), both `cap` px tall, with a red bar under them."""
    a = ink("MEDIA", fonts.font(True, cap_size(fonts, True, cap)))
    b = ink("HQ", fonts.font(False, cap_size(fonts, False, cap)))
    gap = round(cap * 0.30)
    bar_h, bar_gap = (max(2, round(cap * 0.07)), round(cap * 0.16)) if bar else (0, 0)
    w = a.width + gap + b.width
    below = max(a.height + a.info["top"], b.height + b.info["top"], 0)  # Q's tail under the baseline
    im = Image.new("RGBA", (w, cap + max(bar_gap + bar_h, below)), (0, 0, 0, 0))
    im.alpha_composite(a, (0, cap + a.info["top"]))
    im.alpha_composite(b, (a.width + gap, cap + b.info["top"]))
    if bar:
        ImageDraw.Draw(im).rectangle([0, cap + bar_gap, w - 1, cap + bar_gap + bar_h - 1], fill=RED)
    return im


def monogram(fonts, cap, bar=True):
    m = ink("MHQ", fonts.font(True, cap_size(fonts, True, cap)))
    if not bar:
        return m
    bar_h, bar_gap = max(2, round(cap * 0.08)), round(cap * 0.14)
    im = Image.new("RGBA", (m.width, m.height + bar_gap + bar_h), (0, 0, 0, 0))
    im.alpha_composite(m, (0, 0))
    inset = round(m.width * 0.18)
    ImageDraw.Draw(im).rectangle([inset, m.height + bar_gap, m.width - inset - 1, m.height + bar_gap + bar_h - 1],
                                 fill=RED)
    return im


def fit(mark, max_w, max_h):
    s = min(max_w / mark.width, max_h / mark.height, 1.0)
    if s < 1.0:
        mark = mark.resize((max(1, round(mark.width * s)), max(1, round(mark.height * s))), Image.LANCZOS)
    return mark


def centered(size, mark, bg=(0, 0, 0, 255), dy=0):
    im = Image.new("RGBA", size, bg)
    im.alpha_composite(mark, ((size[0] - mark.width) // 2, (size[1] - mark.height) // 2 + dy))
    return im


def santa_hat(width):
    """A small Santa hat, `width` px wide, tilted to sit on the first letter."""
    k = 4
    w, h = width * k, int(width * 0.95) * k
    im = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    band_top = int(h * 0.68)
    d.polygon([(int(w * 0.10), band_top), (int(w * 0.45), int(h * 0.12)), (int(w * 0.80), int(h * 0.05)),
               (int(w * 0.72), int(h * 0.30)), (int(w * 0.92), band_top)], fill=(200, 16, 46, 255))
    d.rounded_rectangle([0, band_top - int(h * 0.04), w - 1, int(h * 0.92)], radius=int(h * 0.12),
                        fill=(250, 250, 250, 255))
    r = int(w * 0.11)
    cx, cy = int(w * 0.82), int(h * 0.09)
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(250, 250, 250, 255))
    im = im.rotate(18, resample=Image.BICUBIC, expand=True)
    return im.resize((im.width // k, im.height // k), Image.LANCZOS)


def with_hat(im, mark_box):
    """Puts a hat on the top-left corner of the mark at mark_box (x, y, w, h)."""
    x, y, w, h = mark_box
    hat = santa_hat(max(8, round(h * 0.62)))
    out = im.copy()
    out.alpha_composite(hat, (max(0, x - hat.width // 4), max(0, y - round(hat.height * 0.62))))
    return out


def rounded_icon(fonts, size, round_shape):
    """Dark tile (rounded square or circle) with the MHQ monogram, on transparent, with a soft shadow."""
    k = 4
    S = size * k
    im = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    if round_shape:
        box = [round(S * 0.035), round(S * 0.04), round(S * 0.965), round(S * 0.97)]
    else:
        box = [round(S * 0.095), round(S * 0.105), round(S * 0.905), round(S * 0.915)]
    shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sbox = [box[0], box[1] + round(S * 0.012), box[2], box[3] + round(S * 0.012)]
    if round_shape:
        sd.ellipse(sbox, fill=(0, 0, 0, 110))
    else:
        sd.rounded_rectangle(sbox, radius=round(S * 0.07), fill=(0, 0, 0, 110))
    im.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(S * 0.02)))
    grad = Image.new("RGBA", (S, S))
    gd = ImageDraw.Draw(grad)
    for yy in range(S):
        v = round(30 - 26 * yy / S)
        gd.line([(0, yy), (S, yy)], fill=(v, v, v, 255))
    mask = Image.new("L", (S, S), 0)
    md = ImageDraw.Draw(mask)
    if round_shape:
        md.ellipse(box, fill=255)
    else:
        md.rounded_rectangle(box, radius=round(S * 0.07), fill=255)
    im.paste(grad, (0, 0), mask)
    side = box[2] - box[0]
    mark = fit(monogram(fonts, round(side * (0.30 if round_shape else 0.33))), side * 0.72, side * 0.6)
    im.alpha_composite(mark, ((S - mark.width) // 2, (box[1] + box[3] - mark.height) // 2))
    return im.resize((size, size), Image.LANCZOS)


def save(im, out, rel, mode=None):
    path = os.path.join(out, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if mode:
        im = im.convert(mode)
    im.save(path, optimize=True)
    return path


def stills(fonts, out):
    # Splash logo (512): monogram on black, about as large as the old CHQ.
    logo = fit(monogram(fonts, 180), 300, 230)
    sl = centered((512, 512), logo)
    save(sl, out, "drawable/splashlogo.png", "RGB")
    box = ((512 - logo.width) // 2, (512 - logo.height) // 2, logo.width, logo.height)
    save(with_hat(sl, box), out, "drawable/splashlogo_xmas.png", "RGBA")

    # TV banners (320x180): wordmark on black, and on transparent.
    for name, bg in (("tv_banner", (0, 0, 0, 255)), ("tv_banner_trans", (0, 0, 0, 0))):
        mark = fit(wordmark(fonts, 64), 210, 90)
        im = centered((320, 180), mark, bg)
        save(im, out, "drawable/%s.png" % name, "RGB" if bg[3] else "RGBA")
        box = ((320 - mark.width) // 2, (180 - mark.height) // 2, mark.width, mark.height)
        hat = with_hat(im, (box[0], box[1], box[2], round(mark.height * 0.8)))
        save(hat, out, "drawable/%s_xmas.png" % name, "RGB" if bg[3] else "RGBA")

    # Launcher banner for Android TV (16:9) at each density, and the icons.
    for dpi, (bw, bh), icon in (("mdpi", (160, 90), 48), ("hdpi", (240, 135), 72), ("xhdpi", (320, 180), 96),
                                ("xxhdpi", (480, 270), 144), ("xxxhdpi", (640, 360), 192)):
        mark = fit(wordmark(fonts, round(bh * 0.42)), bw * 0.72, bh * 0.6)
        save(centered((bw, bh), mark), out, "mipmap-%s/ic_banner.png" % dpi, "RGB")
        save(rounded_icon(fonts, icon, False), out, "mipmap-%s/ic_launcher.png" % dpi)
        save(rounded_icon(fonts, icon, True), out, "mipmap-%s/ic_launcher_round.png" % dpi)
    save(rounded_icon(fonts, 192, True), out, "mipmap-xxxhdpi/favicon.png")
    save(rounded_icon(fonts, 192, True), out, "drawable/favicon.png")  # notification icon


def ease_out(t):
    t = min(max(t, 0.0), 1.0)
    return 1 - (1 - t) ** 3


def ease_in(t):
    t = min(max(t, 0.0), 1.0)
    return t * t * t


def mosaic_wall(W, H, seed=7):
    """A wall of small made-up 'film stills' (sky/ground gradients, glows, silhouettes), dimmed."""
    import random
    rnd = random.Random(seed)
    wall = Image.new("RGB", (W, H), (6, 6, 10))
    tones = [((40, 60, 90), (15, 20, 30)), ((90, 70, 50), (30, 20, 15)), ((30, 80, 70), (10, 25, 20)),
             ((100, 40, 60), (25, 10, 20)), ((70, 70, 80), (20, 20, 25)), ((120, 90, 40), (35, 25, 10)),
             ((40, 40, 110), (10, 10, 35)), ((80, 30, 30), (20, 8, 8))]
    y = 0
    while y < H:
        th = rnd.choice((96, 110, 124, 140))
        x = -rnd.randint(0, 60)
        while x < W:
            tw = int(th * rnd.choice((1.5, 1.78, 1.78, 2.0, 2.35)))
            top, bot = rnd.choice(tones)
            tile = Image.new("RGB", (tw, th))
            d = ImageDraw.Draw(tile)
            horizon = rnd.randint(th // 3, th * 3 // 4)
            for yy in range(th):
                t = yy / th
                c = tuple(int(top[k] * (1 - t) + bot[k] * t) for k in range(3))
                d.line([(0, yy), (tw, yy)], fill=c)
            d.rectangle([0, horizon, tw, th], fill=tuple(v // 2 for v in bot))
            for _ in range(rnd.randint(1, 3)):  # lights / faces / shapes
                r = rnd.randint(th // 12, th // 4)
                cx, cy = rnd.randint(0, tw), rnd.randint(0, th)
                col = tuple(min(255, v + rnd.randint(40, 120)) for v in top)
                d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=col)
            for _ in range(rnd.randint(0, 2)):  # figures
                fx, fw = rnd.randint(0, tw), rnd.randint(th // 8, th // 4)
                d.rectangle([fx, horizon - rnd.randint(th // 4, th // 2), fx + fw, th], fill=(8, 8, 10))
            tile = tile.filter(ImageFilter.GaussianBlur(2.0))
            wall.paste(tile, (x, y))
            x += tw + 4
        y += th + 4
    return wall


def video(fonts, out, ffmpeg="ffmpeg"):
    """3.5 s, 1920x1080, 60 fps: a dim, drifting wall of film-still tiles; MEDIA HQ arrives in
    glitch tears with colour-split stripes inside white-outlined letters, holds with the stripes
    flickering (one burst mid-way), then glitches out to black."""
    import numpy as np
    import random
    W, H, FPS, N = 1920, 1080, 60, 210
    rnd = random.Random(11)
    wall = mosaic_wall(W + 240, H + 140)
    wall_np = np.asarray(wall).astype(np.float32)

    cap = 300
    mark = wordmark(fonts, cap, bar=False)
    pad = 60
    MW, MH = mark.width + 2 * pad, mark.height + 2 * pad
    alpha = Image.new("L", (MW, MH), 0)
    alpha.paste(mark.getchannel("A"), (pad, pad))
    outline = alpha.filter(ImageFilter.MaxFilter(11))
    a_np = np.asarray(alpha).astype(np.float32) / 255
    o_np = np.asarray(outline).astype(np.float32) / 255
    shadow_np = np.asarray(outline.filter(ImageFilter.GaussianBlur(14))).astype(np.float32) / 255
    stripes_pal = np.array([(214, 52, 214), (94, 224, 230), (242, 215, 74), (255, 255, 255), (40, 20, 60),
                            (229, 9, 20), (160, 60, 220), (255, 140, 200)], np.float32)
    x0, y0 = (W - MW) // 2, (H - MH) // 2 - 20

    def stripes(n):
        r = random.Random(n // 3)  # change every 3 frames
        col = np.zeros((MH, 3), np.float32)
        yy = 0
        while yy < MH:
            h = r.randint(4, 26)
            col[yy:yy + h] = stripes_pal[r.randrange(len(stripes_pal))]
            yy += h
        img = np.repeat(col[:, None, :], MW, axis=1)
        for _ in range(6):  # short horizontal blocks of a different colour
            by, bx = r.randrange(MH), r.randrange(MW)
            img[by:by + r.randint(3, 14), bx:bx + r.randint(40, 260)] = stripes_pal[r.randrange(len(stripes_pal))]
        return img

    def glitch_amount(t):
        g = 0.0
        if t < 1.15:
            g = max(g, 1 - (t - 0.35) / 0.8) if t > 0.35 else 0.0
        if 1.95 < t < 2.15:
            g = max(g, 0.55)
        if t > 2.75:
            g = max(g, min(1.0, (t - 2.75) / 0.5))
        return g

    proc = None
    os.makedirs(os.path.join(out, "raw"), exist_ok=True)
    proc = subprocess.Popen([ffmpeg, "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", "%dx%d" % (W, H),
                             "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "slow", "-crf", "20",
                             "-pix_fmt", "yuv420p", "-profile:v", "high", "-movflags", "+faststart",
                             os.path.join(out, "raw", "splash.mp4")], stdin=subprocess.PIPE)
    yy, xx = np.mgrid[0:H, 0:W]
    vignette = np.clip(1.25 - (((xx - W / 2) / (W * 0.62)) ** 2 + ((yy - H / 2) / (H * 0.58)) ** 2), 0, 1)
    vignette = vignette.astype(np.float32)[..., None]
    for n in range(N):
        t = n / FPS
        # background: drifting wall, fades in, dims under the logo, fades out at the end
        dx, dy = int(40 + 120 * t / 3.5), int(30 + 40 * t / 3.5)
        bg = wall_np[dy:dy + H, dx:dx + W]
        level = 0.36 * ease_out(t / 0.5) * (1 - ease_in((t - 2.9) / 0.55))
        frame = bg * level * vignette
        g = glitch_amount(t)
        appear = ease_out((t - 0.35) / 0.5) * (1 - ease_in((t - 3.05) / 0.4))
        if appear > 0:
            fill = stripes(n)
            letter = a_np[..., None]
            ring = np.clip(o_np - a_np, 0, 1)[..., None]
            layer = fill * letter + 255 * ring
            lay_a = np.clip(o_np, 0, 1)[..., None] * appear
            # glitch: tear horizontal slices sideways, split colour channels
            if g > 0:
                rr = random.Random(n * 7919)
                layer = layer.copy()
                lay_a = lay_a.copy()
                for _ in range(int(3 + 14 * g)):
                    sy, sh = rr.randrange(MH), rr.randint(4, int(10 + 50 * g))
                    shift = int(rr.uniform(-1, 1) * 160 * g)
                    layer[sy:sy + sh] = np.roll(layer[sy:sy + sh], shift, axis=1)
                    lay_a[sy:sy + sh] = np.roll(lay_a[sy:sy + sh], shift, axis=1)
                split = int(18 * g)
                if split:
                    layer[..., 0] = np.roll(layer[..., 0], split, axis=1)
                    layer[..., 2] = np.roll(layer[..., 2], -split, axis=1)
            region = frame[y0:y0 + MH, x0:x0 + MW]
            sh_a = shadow_np[..., None] * 0.75 * appear
            region *= (1 - sh_a)
            region[:] = region * (1 - lay_a) + layer * lay_a
        # thin scan-line flicker over everything while glitching
        if g > 0.2:
            rr = random.Random(n)
            for _ in range(int(4 * g)):
                ly = rr.randrange(H)
                frame[ly:ly + 2] = np.clip(frame[ly:ly + 2] + 90 * g, 0, 255)
        proc.stdin.write(np.clip(frame, 0, 255).astype(np.uint8).tobytes())
    proc.stdin.close()
    if proc.wait() != 0:
        raise SystemExit("ffmpeg failed")


if __name__ == "__main__":
    fonts, out = Fonts(sys.argv[1]), sys.argv[2]
    stills(fonts, out)
    if "--no-video" not in sys.argv:
        video(fonts, out)
    print("artwork written to", out)
