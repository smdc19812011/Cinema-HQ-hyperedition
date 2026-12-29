"""Checks for the Media-HQ rename: which strings change, and that the string-table rewriter keeps
resources.arsc valid. Usage: python3 brand_test.py [resources.arsc from the official APK]"""
import os
import struct
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "build"))
import apply_patches as ap  # noqa: E402
import arsc_strings  # noqa: E402

fails = 0


def check(name, ok):
    global fails
    print(("PASS " if ok else "FAIL ") + name)
    fails += 0 if ok else 1


n = ap.brand_name
check("B1 app name", n("CinemaHQ") == "Media-HQ" and n("Cinema HQ") == "Media-HQ")
check("B2 name inside text and other languages", n("Help Keep CinemaHQ Free") == "Help Keep Media-HQ Free"
      and n("CinemaHQ-Layout") == "Media-HQ-Layout" and n("CinemaHQ를") == "Media-HQ를")
check("B3 web addresses and ids stay", n("Sign In to cinemahq.app") == "Sign In to cinemahq.app"
      and n("cinemahq-kotlin") == "cinemahq-kotlin" and n("cinemas near you") == "cinemas near you")


def tiny_table(strings):
    """A minimal resources.arsc: table header, UTF-8 string pool, and a fake package chunk after it."""
    body, offs = b"", []
    for s in strings:
        raw = s.encode()
        offs.append(len(body))
        body += bytes([len(s), len(raw)]) + raw + b"\0"
    while len(body) % 4:
        body += b"\0"
    start = 28 + 4 * len(strings)
    pool = struct.pack("<HHIIIIII", 1, 28, start + len(body), len(strings), 0, 1 << 8, start, 0) \
        + struct.pack("<%dI" % len(strings), *offs) + body
    pkg = struct.pack("<HHI", 0x200, 8, 16) + b"PKGDATA!"
    return struct.pack("<HHII", 2, 12, 12 + len(pool) + len(pkg), 1) + pool + pkg


t = tiny_table(["CinemaHQ", "res/R0.xml", "cinemahq.app"])
check("B4 round trip is byte-identical", arsc_strings.rebuild(t, arsc_strings.parse(t)[2]) == t)
out = arsc_strings.rebuild(t, ["Media-HQ, a longer name", "res/mhq_favicon.png", "cinemahq.app"])
_, _, back, _ = arsc_strings.parse(out)
check("B5 longer strings rewrite, sizes and what follows stay valid",
      back == ["Media-HQ, a longer name", "res/mhq_favicon.png", "cinemahq.app"]
      and struct.unpack_from("<I", out, 4)[0] == len(out) and out.endswith(b"PKGDATA!"))

if len(sys.argv) > 1:
    data = open(sys.argv[1], "rb").read()
    _, _, ss, _ = arsc_strings.parse(data)
    check("B6 official table round-trips byte-identical", arsc_strings.rebuild(data, ss) == data)
    new = [n(s) for s in ss]
    check("B7 official table: name changed, addresses kept", new.count("Media-HQ") >= 1
          and not any("Cinema" in s for s in new) and sum("cinemahq.app" in s for s in new) > 100)
    check("B8 brand files exist", all(os.path.exists(os.path.join(ap.BRAND, f)) for f, _, _ in ap.BRAND_FILES)
          and os.path.exists(os.path.join(ap.BRAND, "drawable/favicon.png")))

print("%d failed" % fails)
sys.exit(1 if fails else 0)
