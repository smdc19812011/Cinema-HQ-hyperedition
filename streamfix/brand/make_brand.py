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
    """3.5 s, 1920x1080, 60 fps, an original cinematic opener: a thin red light line flares out
    from the centre, opens like a slit to reveal MEDIA HQ backlit in red, a red glow sweeps behind
    the letters, then the slit closes back to the line, which flares and shrinks to a point."""
    import numpy as np
    import random
    W, H, FPS, N = 1920, 1080, 60, 210
    cap = 250
    mark = wordmark(fonts, cap, bar=False)
    pad = 120
    MW, MH = mark.width + 2 * pad, mark.height + 2 * pad
    letters = Image.new("L", (MW, MH), 0)
    letters.paste(mark.getchannel("A"), (pad, pad))
    let_np = np.asarray(letters).astype(np.float32) / 255
    halo_np = np.asarray(letters.filter(ImageFilter.GaussianBlur(40))).astype(np.float32) / 255
    x0, y0 = (W - MW) // 2, (H - MH) // 2
    cy = H // 2
    red = np.array(RED, np.float32)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    rnd = np.random.default_rng(5)

    os.makedirs(os.path.join(out, "raw"), exist_ok=True)
    proc = subprocess.Popen([ffmpeg, "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", "%dx%d" % (W, H),
                             "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "slow", "-crf", "18",
                             "-pix_fmt", "yuv420p", "-profile:v", "high", "-movflags", "+faststart",
                             os.path.join(out, "raw", "splash.mp4")], stdin=subprocess.PIPE)
    for n in range(N):
        t = n / FPS
        frame = np.zeros((H, W, 3), np.float32)
        # the light line: grows out from the centre, then later shrinks to a point
        grow = ease_out(t / 0.45)
        shrink = ease_in((t - 2.95) / 0.45)
        half_len = (W * 0.42) * grow * (1 - shrink)
        line_glow = 0.0
        if t < 0.55:
            line_glow = ease_out(t / 0.3)
        elif t > 2.5:
            line_glow = min(1.0, (t - 2.5) / 0.35) * (1 - ease_in((t - 3.2) / 0.3))
        # the slit: opens 0.35-1.05 s, closes 2.4-2.9 s
        opening = ease_out((t - 0.35) / 0.7) * (1 - ease_in((t - 2.4) / 0.5))
        if half_len > 1 and line_glow > 0:
            dx = np.clip(1 - np.abs(xx - W / 2) / half_len, 0, 1) ** 0.6
            core = np.exp(-((yy - cy) / 2.2) ** 2) * dx
            bloom = np.exp(-((yy - cy) / 26.0) ** 2) * dx * 0.55
            flare = np.exp(-((yy - cy) / 160.0) ** 2) * np.exp(-((xx - W / 2) / (half_len * 0.9 + 1)) ** 2) * 0.22
            lum = (bloom + flare)[..., None] * line_glow
            frame += lum * red + core[..., None] * line_glow * np.array([255, 235, 230], np.float32)
        if opening > 0:
            # letters revealed inside a band that opens from the centre line
            half_open = (MH / 2) * opening
            band = np.clip((half_open - np.abs(np.arange(MH, dtype=np.float32) - MH / 2)) / 6, 0, 1)[:, None]
            scale_push = 1.0 + 0.04 * min(max((t - 1.0) / 1.4, 0), 1)
            # red backlight that sweeps left to right behind the letters
            sweep_x = (t - 0.9) / 1.5
            cxs = MW * (-0.1 + 1.2 * min(max(sweep_x, 0), 1))
            sweep = np.exp(-((np.arange(MW, dtype=np.float32) - cxs) / (MW * 0.22)) ** 2)[None, :]
            glow = (0.55 + 0.75 * sweep) * halo_np * band
            text = let_np * band
            layer = glow[..., None] * red * 1.4
            layer = layer * (1 - text[..., None]) + text[..., None] * np.array([255, 255, 255], np.float32)
            lay_img = Image.fromarray(np.clip(layer, 0, 255).astype(np.uint8))
            if scale_push != 1.0:
                sw, sh = int(MW * scale_push), int(MH * scale_push)
                lay_img = lay_img.resize((sw, sh), Image.BICUBIC)
            else:
                sw, sh = MW, MH
            lx, ly = (W - sw) // 2, (H - sh) // 2
            region = frame[ly:ly + sh, lx:lx + sw]
            region += np.asarray(lay_img).astype(np.float32)
        # fine film grain so the blacks don't band
        frame += rnd.normal(0, 2.0, (H, W, 1)).astype(np.float32)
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
