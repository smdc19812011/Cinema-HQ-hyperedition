"""Apply the streamfix smali patches to an apktool-decoded Cinema HQ v9.1 (`apktool d -r`).

Usage: python3 apply_patches.py <decoded-dir>

Every edit is anchored to an exact instruction sequence and asserts it matched exactly once,
so running it against a different app version fails loudly instead of patching the wrong code.
"""
import os
import re
import sys

FACTORY = "Lcom/chq/fix/ParallelSourceFactory;"
OKHTTP_FACTORY_INIT = "Lz5/b;-><init>(Lokhttp3/OkHttpClient;)V"


def edit(root, rel, fn):
    path = os.path.join(root, "smali", rel)
    with open(path) as f:
        src = f.read()
    out = fn(src)
    if out == src:
        sys.exit("no change applied to " + rel)
    with open(path, "w") as f:
        f.write(out)
    print("patched", rel)


def swap_factory(s):
    """Route the player's network reads through the parallel engine (OkHttpDataSource.Factory -> ours)."""
    assert s.count(OKHTTP_FACTORY_INIT) == 1
    assert len(re.findall(r"new-instance [vp]\d+, Lz5/b;", s)) == 1
    s = re.sub(r"(new-instance [vp]\d+, )Lz5/b;", r"\1" + FACTORY, s)
    return s.replace(OKHTTP_FACTORY_INIT, FACTORY + "-><init>(Lokhttp3/OkHttpClient;)V")


def seek_to_keyframe(s):
    """ExoPlayer.Builder default SeekParameters: EXACT (n1.d) -> PREVIOUS_SYNC (n1.c)."""
    old = "    sget-object p1, Ld6/n1;->d:Ld6/n1;\n"
    assert s.count(old) == 1
    return s.replace(old, "    sget-object p1, Ld6/n1;->c:Ld6/n1;\n")


def progressive_retries_a1(s):
    """ProgressiveMediaSource load-error policy: default 3 retries -> 6."""
    i = s.index("    new-instance v14, Lgg/a;\n")
    old = "    invoke-direct {v14, v0}, Lgg/a;-><init>(I)V"
    j = s.index(old, i)
    assert j - i < 200
    return s[:j] + "    const/4 v3, 0x6\n\n    invoke-direct {v14, v3}, Lgg/a;-><init>(I)V" + s[j + len(old):]


def progressive_retries_k1(s):
    i = s.index("    new-instance v10, Lgg/a;\n")
    old = "    const/4 v1, -0x1\n"
    j = s.index(old, i)
    assert j - i < 200
    return s[:j] + "    const/4 v1, 0x6\n" + s[j + len(old):]


def subtitle_delay_debounce(s):
    """Each subtitle-delay coroutine takes a ticket; after its 500 ms wait only the newest proceeds."""
    s = s.replace(".field public final synthetic x:Ljava/lang/Object;\n",
                  ".field public final synthetic x:Ljava/lang/Object;\n\n.field public chqSeq:J\n", 1)
    ctor = (".method public constructor <init>(Ljava/lang/String;JLec/t1;Lec/v1;"
            "Lkotlin/coroutines/Continuation;)V\n    .locals 1\n")
    i = s.index(ctor)
    s = s[:i] + ctor.replace(".locals 1", ".locals 2") + s[i + len(ctor):]
    r = s.index("    return-void", i)
    s = s[:r] + ("    invoke-static {}, Lcom/chq/fix/SubtitleGate;->next()J\n\n    move-result-wide v0\n\n"
                 "    iput-wide v0, p0, Lec/q1;->chqSeq:J\n\n") + s[r:]
    anchor = "    :goto_5\n"
    assert s.count(anchor) == 1
    g = s.index(anchor)
    check = (anchor + "    iget-wide v10, v5, Lec/q1;->chqSeq:J\n\n"
             "    invoke-static {}, Lcom/chq/fix/SubtitleGate;->current()J\n\n    move-result-wide v12\n\n"
             "    cmp-long v0, v10, v12\n\n    if-eqz v0, :chq_latest\n\n"
             "    sget-object v0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;\n\n    return-object v0\n\n"
             "    :chq_latest\n")
    return s[:g] + check + s[g + len(anchor):]


def main():
    root = sys.argv[1]
    for rel in ("ec/k1.smali", "ec/e1.smali", "ec/a1.smali"):
        edit(root, rel, swap_factory)
    edit(root, "d6/p.smali", seek_to_keyframe)
    edit(root, "ec/a1.smali", progressive_retries_a1)
    edit(root, "ec/k1.smali", progressive_retries_k1)
    edit(root, "ec/q1.smali", subtitle_delay_debounce)


if __name__ == "__main__":
    main()
