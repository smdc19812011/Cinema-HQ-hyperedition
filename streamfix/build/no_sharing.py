"""Take the bandwidth-sharing SDKs out of the decoded app: EarnFM (com.fleet), Hopmn (io.hopmonsdk)
and the IMSDK downloader Hopmn starts (com.imsdk).

Removed: their classes, the native library, their service and network receiver, the app's own boot
receiver (it only started them), the app's launcher for them (pc.l), the consent popup and the
Resource Sharing settings section. remove() ends by checking nothing refers to them any more.
"""
import glob
import os
import re
import struct

import arsc_strings

PKG = r"(?:com/fleet|com/imsdk|io/hopmonsdk)/"
# R8 parked shared one-line helpers here that hundreds of unrelated classes call; they stay.
KEEP = {"com/imsdk/m", "com/fleet/b"}
GONE_COMPONENTS = {"com.app.mlounge.BootReceiver", "io.hopmonsdk.service.MoneytiserService",
                   "io.hopmonsdk.support.NetworkStateReceiver"}
GONE_PERMISSIONS = {"android.permission.FOREGROUND_SERVICE_SPECIAL_USE"}  # only the sharing service used it
LAUNCHER = r"    (?:sget-object \w+, Lpc/l;->a:Lpc/l;|invoke-static \{\w+\}, Lpc/l;->[cdf]\(Landroid/app/Application;\)V)\n"


def _sub(s, pat, new, count=1):
    out, n = re.subn(pat, new, s, flags=re.S)
    assert n == count, (n, pat[:80])
    return out


def _between(s, start, end, new, anchor):
    """Replace from `start` to just before `end`, both nearest around `anchor`."""
    i = s.index(anchor)
    a, b = s.rindex(start, 0, i), s.index(end, i)
    return s[:a] + new + s[b:]


def no_calls(s):
    return re.sub(LAUNCHER, "", s)


def launch(s):
    """Where the app started the SDKs, cancel the job older builds left behind instead."""
    s = _sub(s, r"Lpc/l;->f\(Landroid/app/Application;\)V", "Lcom/chq/fix/Sharing;->cancelJobs(Landroid/content/Context;)V")
    return no_calls(s)


def main_activity(s):
    """Don't start the SDKs (see launch), and treat the consent popup as already answered so it never shows."""
    s = _sub(s, r"    invoke-static \{p1\}, Lpc/l;->e\(Landroid/app/Application;\)Z\n(?:\s*\.line \d+\n)*\s*move-result p1\n",
             "    const/4 p1, 0x1\n")
    return launch(s)


def settings_change(s):
    """eb.i: the saved sharing setting no longer starts or stops anything."""
    return _between(s, "    if-eqz p1, :cond_d\n", "    :goto_7\n", "", "Lpc/l;->b(")


def popup_okay(s):
    s = _sub(s, r"    invoke-static \{v4\}, Lpc/l;->b\(.*?sput-boolean v3, Lpc/l;->b:Z\n", "")
    return no_calls(s)


def earnfm_start(s):
    """bb.d: the coroutine that recorded consent as "grant" and started EarnFM."""
    a = s.rindex("    :pswitch_2\n", 0, s.index('"SdkHelper"'))
    b = s.index("    :pswitch_3\n", a)
    return s[:a] + "    :pswitch_2\n    sget-object p1, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;\n\n    return-object p1\n\n" + s[b:]


def settings_section(s):
    call = "Lic/s0;->s(Ljava/lang/String;ZLj1/o;Lb1/u;II)V"
    i = s.index(call, s.index("    const v2, 0x7f12033a\n"))
    return s[:i] + "Lcom/chq/fix/Look;->hiddenSection" + call[len("Lic/s0;->s"):] + s[i + len(call):]


def ag_r(s):
    return _sub(s, r"    check-cast v0, Lcom/fleet/FleetSdk;\n.*?Lcom/fleet/FleetSdk;->a\(Lcom/fleet/FleetSdk;\)V\n", "")


def ad_a(s):
    return _sub(s, r"    invoke-static \{[^}]*\}, Lio/hopmonsdk/report/BandwidthOptReporter;->a\([^\n]*\n", "")


def d6_w(s):
    s = _sub(s, r"\.method public synthetic constructor <init>\(Lio/hopmonsdk/seed/SeedDiscovery;.*?\n\.end method\n", "")
    return _sub(s, r"    check-cast v0, Lio/hopmonsdk/seed/SeedDiscovery;\n.*?Lio/hopmonsdk/seed/SeedDiscovery;->d\([^\n]*\n", "")


def oj_n(s):
    return _sub(s, r"    check-cast v1, Lio/hopmonsdk/Hopmn;\n", "")


def helper_only(s):
    """com.fleet.b: keep the shared helper a(), drop the EarnFM interfaces and methods."""
    s = _sub(s, r"\.implements Lcom/fleet/[^\n]*\n", "", 2)
    return _sub(s, r"\.method public (?:lookup|now)\(.*?\n\.end method\n", "", 2)


EDITS = [
    ("smali/com/app/mlounge/MainActivity.smali", main_activity), ("smali/b6/a.smali", launch),
    ("smali/oc/m0.smali", no_calls), ("smali/bb/r.smali", no_calls), ("smali/bb/d.smali", earnfm_start),
    ("smali/eb/i.smali", settings_change), ("smali/jc/f.smali", popup_okay), ("smali/ic/d0.smali", settings_section),
    ("smali/ag/r.smali", ag_r), ("smali/ad/a.smali", ad_a), ("smali/d6/w.smali", d6_w),
    ("smali_classes3/oj/n.smali", oj_n), ("smali/com/fleet/b.smali", helper_only),
]


def strip_manifest(data):
    """Drop the components in GONE_* (whole elements) from a binary AndroidManifest.xml."""
    kind, hsize, size = struct.unpack_from("<HHI", data, 0)
    assert kind == 0x0003 and size == len(data)
    pool_size = struct.unpack_from("<I", data, hsize + 4)[0]
    # arsc_strings.parse reads the pool that follows a resource table header; borrow it.
    pool = data[hsize:hsize + pool_size]
    strings = arsc_strings.parse(struct.pack("<HHI", 2, 8, 8 + len(pool)) + pool)[2]
    out, pos, depth, gone = bytearray(data[:hsize + pool_size]), hsize + pool_size, 0, []
    while pos < size:
        kind, _, n = struct.unpack_from("<HHI", data, pos)
        if kind == 0x0102 and not depth:  # element start
            tag, first, asize, count = struct.unpack_from("<I", data, pos + 20)[0], *struct.unpack_from("<HHH", data, pos + 24)
            tag = strings[tag]
            for k in range(count):
                _, name, raw = struct.unpack_from("<III", data, pos + 16 + first + k * asize)
                value = strings[raw] if raw != 0xFFFFFFFF else None
                if strings[name] == "name" and ((tag in ("service", "receiver") and value in GONE_COMPONENTS)
                                                or (tag == "uses-permission" and value in GONE_PERMISSIONS)):
                    depth = 1
                    gone.append(value)
            if not depth:
                out += data[pos:pos + n]
        elif depth:
            depth += {0x0102: 1, 0x0103: -1}.get(kind, 0)
        else:
            out += data[pos:pos + n]
        pos += n
    assert not depth and sorted(gone) == sorted(GONE_COMPONENTS | GONE_PERMISSIONS), gone
    struct.pack_into("<I", out, 4, len(out))
    return bytes(out)


def remove(root):
    for rel, fn in EDITS:
        path = os.path.join(root, rel)
        src = open(path).read()
        out = fn(src)
        assert out != src, "no change applied to " + rel
        open(path, "w").write(out)
    os.remove(os.path.join(root, "smali/pc/l.smali"))
    os.remove(os.path.join(root, "smali/com/app/mlounge/BootReceiver.smali"))
    classes = 2
    every = glob.glob(os.path.join(root, "smali*/**/*.smali"), recursive=True)
    name = lambda f: re.sub(r"^smali[^/]*/", "", os.path.relpath(f, root))[:-6]
    for f in every:
        if re.match(PKG, name(f)) and name(f) not in KEEP:
            os.remove(f)
            classes += 1
    libs = glob.glob(os.path.join(root, "lib/*/libhopmn.so"))
    assert len(libs) == 4
    for f in libs:
        os.remove(f)
    path = os.path.join(root, "AndroidManifest.xml")
    data = open(path, "rb").read()
    open(path, "wb").write(strip_manifest(data))

    left = re.compile(r"L(%s[\w$/]+|pc/l|com/app/mlounge/BootReceiver);|[\"./](?:earn\.fm|earnfm\.is|abnetworks\.io)" % PKG)
    for f in every:
        if os.path.exists(f):
            for m in left.finditer(open(f).read()):
                # the unreachable popup still holds the privacy-policy link
                assert m.group(1) in KEEP or (m.group(1) is None and name(f) == "bb/b"), (name(f), m.group(0))
    print("removed sharing SDKs (%d classes, %d libraries)" % (classes, len(libs)))
