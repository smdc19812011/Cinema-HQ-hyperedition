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
    im = Image.new("RGBA", (w, cap + bar_gap + bar_h), (0, 0, 0, 0))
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


def video(fonts, out, ffmpeg="ffmpeg"):
    """3.5 s, 1920x1080, 60 fps: a red light sweep, MEDIA HQ letters rise in one by one over a red
    glow, the red bar draws out from the centre, a shine passes, then it pushes in and fades to black."""
    W, H, FPS, N = 1920, 1080, 60, 210
    cap = 210
    heavy, thin = fonts.font(True, cap_size(fonts, True, cap)), fonts.font(False, cap_size(fonts, False, cap))
    letters = [(c, ink(c, heavy)) for c in "MEDIA"] + [(" ", None)] + [(c, ink(c, thin)) for c in "HQ"]
    track = round(cap * 0.045)
    gap = round(cap * 0.30)
    xs, x = [], 0
    for c, im in letters:
        if im is None:
            x += gap - track
            xs.append(None)
            continue
        xs.append(x)
        x += im.width + track
    total_w = x - track
    bar_gap, bar_h = round(cap * 0.16), round(cap * 0.065)
    mark_h = cap + bar_gap + bar_h
    pad = 220  # room for glow and the rise
    MW, MH = total_w + 2 * pad, mark_h + 2 * pad
    ox, oy = pad, pad

    def mark_frame(t):
        im = Image.new("RGBA", (MW, MH), (0, 0, 0, 0))
        k = 0
        for (c, li), lx in zip(letters, xs):
            if li is None:
                continue
            start = 0.35 + 0.065 * k
            p = ease_out((t - start) / 0.45)
            k += 1
            if p <= 0:
                continue
            a = li.copy()
            a.putalpha(a.getchannel("A").point(lambda v, p=p: int(v * p)))
            im.alpha_composite(a, (ox + lx, oy + cap + li.info["top"] + round(36 * (1 - p))))
        bp = ease_out((t - 0.95) / 0.55)
        if bp > 0:
            bw = round(total_w * bp)
            x0 = ox + (total_w - bw) // 2
            ImageDraw.Draw(im).rectangle([x0, oy + cap + bar_gap, x0 + max(bw, 1) - 1, oy + cap + bar_gap + bar_h - 1],
                                         fill=RED + (255,))
        # shine: a soft diagonal white band crossing the letters
        st = (t - 1.6) / 0.7
        if 0 < st < 1:
            band = Image.new("L", (MW, MH), 0)
            bd = ImageDraw.Draw(band)
            cx = ox - 200 + (total_w + 400) * st
            bd.polygon([(cx - 60, 0), (cx + 20, 0), (cx - 160, MH), (cx - 240, MH)], fill=150)
            band = band.filter(ImageFilter.GaussianBlur(25))
            letters_a = im.getchannel("A")
            shine = Image.new("RGBA", (MW, MH), (255, 255, 255, 0))
            shine.putalpha(ImageChops.multiply(band, letters_a))
            base = im.copy()
            im = Image.alpha_composite(base, shine)
        return im

    def glow_of(mark, strength):
        a = mark.getchannel("A").filter(ImageFilter.GaussianBlur(48))
        g = Image.new("RGBA", mark.size, RED + (0,))
        g.putalpha(a.point(lambda v: int(min(255, v * 1.6 * strength))))
        return g

    os.makedirs(os.path.join(out, "raw"), exist_ok=True)
    proc = subprocess.Popen([ffmpeg, "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", "%dx%d" % (W, H),
                             "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "slow", "-crf", "16",
                             "-pix_fmt", "yuv420p", "-profile:v", "high", "-movflags", "+faststart",
                             os.path.join(out, "raw", "splash.mp4")], stdin=subprocess.PIPE)
    for n in range(N):
        t = n / FPS
        frame = Image.new("RGBA", (W, H), (0, 0, 0, 255))
        # opening light sweep along a diagonal, echoing the old animation's slanted panels
        sp = (t - 0.0) / 0.9
        if 0 < sp < 1:
            beam = Image.new("L", (W, H), 0)
            bd = ImageDraw.Draw(beam)
            cx = -500 + (W + 1000) * ease_out(sp)
            bd.polygon([(cx, 0), (cx + 140, 0), (cx - 340, H), (cx - 480, H)], fill=255)
            beam = beam.filter(ImageFilter.GaussianBlur(70))
            fade = math.sin(math.pi * sp) * 0.55
            layer = Image.new("RGBA", (W, H), RED + (0,))
            layer.putalpha(beam.point(lambda v: int(v * fade)))
            frame.alpha_composite(layer)
        if t < 3.45:
            mark = mark_frame(t)
            gs = ease_out((t - 0.5) / 0.6) * (1 - 0.55 * ease_out((t - 1.2) / 0.8))
            out_p = ease_in((t - 2.6) / 0.85)
            scale = 1.0 + 0.03 * min(max((t - 1.2) / 1.4, 0), 1) + 0.45 * out_p
            layer = Image.alpha_composite(glow_of(mark, gs + 0.6 * out_p), mark)
            if out_p > 0:
                layer.putalpha(layer.getchannel("A").point(lambda v: int(v * (1 - out_p))))
            sw, sh = round(MW * scale), round(MH * scale)
            layer = layer.resize((sw, sh), Image.BICUBIC)
            frame.alpha_composite(layer, ((W - sw) // 2, (H - sh) // 2 - round(10 * scale)))
        proc.stdin.write(frame.convert("RGB").tobytes())
    proc.stdin.close()
    if proc.wait() != 0:
        raise SystemExit("ffmpeg failed")


if __name__ == "__main__":
    fonts, out = Fonts(sys.argv[1]), sys.argv[2]
    stills(fonts, out)
    if "--no-video" not in sys.argv:
        video(fonts, out)
    print("artwork written to", out)
