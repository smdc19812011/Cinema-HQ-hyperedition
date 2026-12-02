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


def method_span(s, header):
    """(start, end) of the method whose .method line is exactly `header`."""
    i = s.index(header + "\n")
    assert s.count(header + "\n") == 1, header
    return i, s.index(".end method", i) + len(".end method")


def bypass_disk_cache(s):
    """a1.e built a CacheDataSource over a 1.5 GB disk SimpleCache ("google_cdn_cache") for the
    biggest files. Every read then went through synchronous disk writes and cache-span lookups.
    The engine now keeps its own RAM + disk buffer, so return the plain DefaultDataSource."""
    i, j = method_span(s, ".method public final e(Landroid/content/Context;Lokhttp3/OkHttpClient;)Lx5/m;")
    assert "google_cdn_cache" in s[i:j]
    body = (".method public final e(Landroid/content/Context;Lokhttp3/OkHttpClient;)Lx5/m;\n"
            "    .locals 1\n\n"
            "    new-instance v0, " + FACTORY + "\n\n"
            "    invoke-direct {v0, p2}, " + FACTORY + "-><init>(Lokhttp3/OkHttpClient;)V\n\n"
            "    new-instance p2, Lx5/m;\n\n"
            "    invoke-direct {p2, p1, v0}, Lx5/m;-><init>(Landroid/content/Context;Lx5/g;)V\n\n"
            "    return-object p2\n"
            ".end method")
    return s[:i] + body + s[j:]


def duration_hook(s):
    """onPlaybackStateChanged: on STATE_READY, pass the video duration to the 20-minute buffer."""
    i, j = method_span(s, ".method public final i(I)V")
    anchor = "    move/from16 v1, p1\n"
    k = s.index(anchor, i)
    assert k < j and s.index("iget-object v2, v0, Lec/r1;->a:Lec/t1;", k) < j
    hook = (anchor + "\n    const/4 v2, 0x3\n\n    if-ne v1, v2, :chq_not_ready\n\n"
            "    iget-object v2, v0, Lec/r1;->a:Lec/t1;\n\n"
            "    invoke-static {v2}, Lcom/chq/fix/StreamWindow;->onReady(Lec/t1;)V\n\n"
            "    :chq_not_ready\n")
    return s[:k] + hook + s[k + len(anchor):]


def seekbar_drag(s):
    """Seek bar (ec.c.l): swap the tap-only pointer handler for com.chq.fix.Scrub's drag handler,
    and record the play position for mouse-wheel scrubbing. At :goto_17 the bar's scrub flag
    (b1.g1) is in v19 and its scrub fraction (b1.m1) in v26 on every path."""
    i, j = method_span(s, ".method public static final l(JJJZLkotlin/jvm/functions/Function1;"
                          "Lkotlin/jvm/functions/Function0;Lb1/u;I)V")
    m = s[i:j]
    assert m.count("    .locals 31\n") == 1
    m = m.replace("    .locals 31\n", "    .locals 34\n")
    cast = "    check-cast v4, Landroidx/compose/ui/input/pointer/PointerInputEventHandler;\n"
    k = m.index(cast)
    assert m.count(cast) == 1 and ":goto_17" in m[k - 120:k]
    k += len(cast)
    m = m[:k] + ("\n    move-object/from16 v31, v4\n\n    move-object/from16 v32, v19\n\n"
                 "    move-object/from16 v33, v26\n\n"
                 "    invoke-static/range {v31 .. v33}, Lcom/chq/fix/Scrub;->wrap(Ljava/lang/Object;"
                 "Ljava/lang/Object;Ljava/lang/Object;)Landroidx/compose/ui/input/pointer/PointerInputEventHandler;\n\n"
                 "    move-result-object v4\n") + m[k:]
    u0 = ("    invoke-direct/range {v3 .. v11}, Lec/u0;-><init>(ZLkotlin/jvm/functions/Function0;FJ"
          "Lkotlin/jvm/functions/Function1;Lb1/g1;Lb1/m1;)V\n")
    assert m.count(u0) == 1
    m = m.replace(u0, u0 + "\n    invoke-static {v10, v6}, Lcom/chq/fix/Scrub;->position(Ljava/lang/Object;F)V\n")
    return s[:i] + m + s[j:]


def seekbar_idle_timer(s):
    """ec.r0 seeks 1 s after the scrub position stops changing (made for the D-pad). Hold off
    while a finger is still on the bar; the drag handler seeks on release."""
    anchor = "    :goto_0\n    iget-object p1, p0, Lec/r0;->w:Lb1/m1;\n"
    assert s.count(anchor) == 1
    hook = ("    :goto_0\n    invoke-static {}, Lcom/chq/fix/Scrub;->isTouching()Z\n\n    move-result v1\n\n"
            "    if-eqz v1, :chq_seek\n\n    sget-object p1, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;\n\n"
            "    return-object p1\n\n    :chq_seek\n    iget-object p1, p0, Lec/r0;->w:Lb1/m1;\n")
    return s.replace(anchor, hook)


TEXT_CALL = ("invoke-static/range {v43 .. v63}, Ly0/a6;->b(Ljava/lang/String;Lp1/r;JJLd3/k;JLk3/k;JIZIIL"
             "z2/n0;Lb1/u;III)V\n")


def source_health_line(s):
    """Source row (bc.l): under the source name, a second Text with the same style showing
    com.chq.fix.SourceHealth's label. v35 holds the row's ChqStream; v43 (the text argument) is
    reassigned before its next read, so it can be reused for the extra call."""
    i = s.index("    const v8, 0x7f120391\n")  # R.string.src_unknown_source, the name fallback
    j = s.index("    " + TEXT_CALL, i)
    assert j - i < 6000 and "Lcom/app/mlounge/data/remote/model/ChqStream;->g()" in s[i - 1500:i]
    k = j + len("    " + TEXT_CALL)
    after = s[k:k + 8000]
    assert after.index("move-result-object v43") < after.index("v43, :cond")
    extra = ("\n    invoke-static/range {v35 .. v35}, Lcom/chq/fix/SourceHealth;->label(Ljava/lang/Object;)"
             "Ljava/lang/String;\n\n    move-result-object v43\n\n    " + TEXT_CALL)
    return s[:k] + extra + s[k:]


def provider_concurrency(s):
    """Provider repository (lb.v): run 10 provider searches at once instead of 4."""
    old = "    const/4 v3, 0x4\n"
    i = s.index(old)
    assert "Lkotlinx/coroutines/sync/SemaphoreKt;->Semaphore$default" in s[i:i + 400]
    return s[:i] + "    const/16 v3, 0xa\n" + s[i + len(old):]


def source_sort(s):
    """Sources LazyColumn content (j8.l, the branch that builds jc.h rows): hand it the list sorted
    by health (com.chq.fix.SourceHealth.sortPairs) and item keys that survive the re-sort."""
    load = "    iget-object v2, p0, Lj8/l;->c:Ljava/util/List;\n"
    i = s.index(load)
    assert "Ljava/util/List;->size()I" in s[i:i + 200]
    s = (s[:i + len(load)]
         + "\n    invoke-static {v2}, Lcom/chq/fix/SourceHealth;->sortPairs(Ljava/util/List;)Ljava/util/List;\n"
         + "\n    move-result-object v2\n" + s[i + len(load):])
    keys = "    invoke-direct {v4, v5, v1, v2}, Lac/e0;-><init>(ILjava/lang/Object;Ljava/lang/Object;)V\n"
    j = s.index(keys, i)
    assert "Ljc/h;-><init>(Ljava/util/List;ZLoc/u2;)V" in s[j:j + 1200]
    return (s[:j + len(keys)]
            + "\n    invoke-static {v4, v1, v2}, Lcom/chq/fix/SourceHealth;->keys(Ljava/lang/Object;"
              "Ljava/lang/Object;Ljava/util/List;)Ljava/lang/Object;\n"
            + "\n    move-result-object v4\n"
            + "\n    check-cast v4, Lkotlin/jvm/functions/Function1;\n" + s[j + len(keys):])


PROVIDER_CALL = ("Lcom/app/mlounge/data/providers/x;->a(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Integer;"
                 "Ljava/lang/Integer;Lkotlin/coroutines/jvm/internal/ContinuationImpl;)Ljava/lang/Object;")


def provider_time_limit(s):
    """Every provider search goes through com.chq.fix.ProviderTimer.a(provider, ...), which gives up
    after 30 s. Same registers: the static helper takes the provider as its first argument."""
    pat = re.compile(r"invoke-interface/range \{(v\d+) \.\. (v\d+)\}, " + re.escape(PROVIDER_CALL))
    assert pat.search(s)
    return pat.sub(lambda m: "invoke-static/range {%s .. %s}, Lcom/chq/fix/ProviderTimer;->a("
                   "Lcom/app/mlounge/data/providers/x;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Integer;"
                   "Ljava/lang/Integer;Lkotlin/coroutines/jvm/internal/ContinuationImpl;)Ljava/lang/Object;"
                   % (m.group(1), m.group(2)), s)


def main():
    root = sys.argv[1]
    for rel in ("ec/k1.smali", "ec/e1.smali", "ec/a1.smali"):
        edit(root, rel, swap_factory)
    edit(root, "d6/p.smali", seek_to_keyframe)
    edit(root, "ec/a1.smali", progressive_retries_a1)
    edit(root, "ec/k1.smali", progressive_retries_k1)
    edit(root, "ec/q1.smali", subtitle_delay_debounce)
    edit(root, "ec/a1.smali", bypass_disk_cache)
    edit(root, "ec/r1.smali", duration_hook)
    edit(root, "ec/c.smali", seekbar_drag)
    edit(root, "ec/r0.smali", seekbar_idle_timer)
    edit(root, "bc/l.smali", source_health_line)
    edit(root, "j8/l.smali", source_sort)
    edit(root, "lb/v.smali", provider_concurrency)
    for rel in ("lb/p.smali", "lb/k.smali", "lb/n.smali", "bb/t.smali", "androidx/lifecycle/i0.smali"):
        edit(root, rel, provider_time_limit)


if __name__ == "__main__":
    main()
