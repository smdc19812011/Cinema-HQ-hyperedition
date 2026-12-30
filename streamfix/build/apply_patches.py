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

MENU = "Lcom/chq/fix/MediaMenu;"
FLOW = "Lkotlinx/coroutines/flow/Flow;"


def menu_items(s):
    """Default main menu (ub.y.g): add Media Queue and Continue Watching after Games."""
    old = "    sput-object v0, Lub/y;->g:Ljava/util/List;\n"
    assert s.count(old) == 1
    return s.replace(old, "    invoke-static {v0}, " + MENU + "->withMenuItems(Ljava/util/List;)Ljava/util/List;\n\n"
                     "    move-result-object v0\n\n" + old)


def saved_menu_order(s):
    """A menu order the user saved before (gb.k2.T, list of routes) gets the two new routes too."""
    old = "    iput-object v0, p0, Lgb/k2;->T:Lkotlinx/coroutines/flow/Flow;\n"
    assert s.count(old) == 1
    return s.replace(old, "    invoke-static {v0}, " + MENU + "->withNewItems(" + FLOW + ")" + FLOW + "\n\n"
                     "    move-result-object v0\n\n" + old)


def _text_lookup(regs, sig, label):
    return ("    invoke-static {%s}, %s->text%sLjava/lang/String;\n\n    move-result-object v0\n\n"
            "    if-eqz v0, :%s\n\n    return-object v0\n\n    :%s\n\n" % (regs, MENU, sig, label, label))


def _before_in_method(s, header, anchor, code):
    i = s.index(header)
    end = s.index(".end method", i)
    j = s.index(anchor, i)
    assert j < end
    return s[:j] + code + s[j:]


def menu_text_compose(s):
    """stringResource (a.b.q0) and its formatted form (a.b.r0): our labels, and the History screen's
    texts when it is showing the queue or Continue Watching."""
    s = _before_in_method(s, ".method public static final q0(ILb1/u;)Ljava/lang/String;\n",
                          "    invoke-virtual {p1, p0}, Landroid/content/res/Resources;->getString(I)Ljava/lang/String;\n",
                          _text_lookup("p0", "(I)", "chq_text"))
    return _before_in_method(s, ".method public static final r0(I[Ljava/lang/Object;Lb1/u;)Ljava/lang/String;\n",
                             "    array-length v0, p1\n",
                             _text_lookup("p0, p1", "(I[Ljava/lang/Object;)", "chq_text"))


def menu_text_context(s):
    """Context string helper (bg.t1.Y), used for the "removed" toast."""
    return _before_in_method(s, ".method public static varargs Y(Landroid/content/Context;I[Ljava/lang/Object;)Ljava/lang/String;\n",
                             "    invoke-virtual {p0}, Ljava/lang/Object;->getClass()Ljava/lang/Class;\n",
                             _text_lookup("p1, p2", "(I[Ljava/lang/Object;)", "chq_text"))


def menu_routes(s):
    """Nav graph (pb.n): right after the History route, register our two routes with the same content."""
    key = "    const v8, -0x78ee2fd2\n"
    assert s.count(key) == 1
    i = s.index(key)
    assert "Lub/h;->h:Lub/h;" in s[i - 2500:i] and "Lpb/u;-><init>" in s[i - 1500:i]
    call = "    invoke-static {v1, v2, v3, v6, v14}, Lt9/u;->z(Li8/z;Ljava/lang/String;Ljava/util/List;Lj1/o;I)V\n"
    j = s.index(call, i)
    assert j - i < 400
    j += len(call)
    return (s[:j] + "\n    invoke-static {v1, v5, v3, v14}, " + MENU
            + "->addRoutes(Li8/z;Ljava/lang/Object;Ljava/util/List;I)V\n" + s[j:])


def history_list(s):
    """History ViewModel (oc.x): its list comes from MediaMenu.historyFlow (queue / in progress / history)."""
    call = "    invoke-virtual {p2, p1}, Leb/j;->a(Ljava/lang/String;)Lx8/k;\n"
    assert s.count(call) == 1
    i = s.index(call)
    res = "    move-result-object p1\n"
    j = s.index(res, i)
    assert j - i < 200
    j += len(res)
    return (s[:j] + "\n    iget-object v0, p0, Loc/x;->c:Lkotlinx/coroutines/flow/StateFlow;\n\n"
            "    invoke-static {p0, p1, v0}, " + MENU + "->historyFlow(Ljava/lang/Object;" + FLOW + FLOW + ")" + FLOW + "\n\n"
            "    move-result-object p1\n" + s[j:])


def history_screen_mode(s):
    """History screen (zb.a.b), once it has its ViewModel: pick the texts for its mode."""
    old = "    iget-object v0, v15, Loc/x;->e:Lkotlinx/coroutines/flow/StateFlow;\n"
    assert s.count(old) == 1
    return s.replace(old, "    invoke-static {v15}, " + MENU + "->enter(Ljava/lang/Object;)V\n\n" + old)


def history_remove(s):
    """Remove button on a History row (kc.g): in the queue it removes from the queue instead."""
    old = ("    invoke-direct {v12, v6, v1, v3, v4}, Lac/i0;-><init>(Ljava/lang/Object;Ljava/lang/Object;"
           "Lkotlin/coroutines/Continuation;I)V\n")
    assert s.count(old) == 1
    i = s.index(old)
    assert "0x7f12011d" in s[i:i + 1500]
    j = i + len(old)
    return (s[:j] + "\n    invoke-static {v12, v6, v1}, " + MENU
            + "->removeJob(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;\n\n"
            "    move-result-object v12\n\n    check-cast v12, Lkotlin/jvm/functions/Function2;\n" + s[j:])


def history_clear(s):
    """Clear All (oc.x clear, in ac.l0): empties the queue / removes only the in-progress titles."""
    old = "    invoke-direct {v7, v1, v3, v2}, Lbb/e;-><init>(Ljava/lang/Object;Lkotlin/coroutines/Continuation;I)V\n"
    hits = [m.start() for m in re.finditer(re.escape(old), s)
            if "check-cast v1, Loc/x;" in s[max(0, m.start() - 600):m.start()]
            and "const/16 v2, 0xe" in s[max(0, m.start() - 120):m.start()]]
    assert len(hits) == 1
    j = hits[0] + len(old)
    return (s[:j] + "\n    invoke-static {v7, v1}, " + MENU
            + "->clearJob(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;\n\n"
            "    move-result-object v7\n\n    check-cast v7, Lkotlin/jvm/functions/Function2;\n" + s[j:])


FAV_BUTTON = "Lbc/a;->b(Ljava/lang/String;Lc2/f;Lkotlin/jvm/functions/Function0;Lp1/r;ZLb1/u;II)V"


def _queue_after(s, target, helper):
    """After the Favourite call whose click handler is bc.i / kc.i, call the MediaMenu helper with the
    same registers (same parameter list), which draws the Queue button beside it."""
    pat = re.compile(r"    invoke-static/range \{(v\d+) \.\. (v\d+)\}, " + re.escape(target) + "\n")
    hits = []
    prev = 0
    for m in pat.finditer(s):
        if re.search(r"L(?:bc|kc)/i;-><init>", s[prev:m.start()]):
            hits.append(m)
        prev = m.end()
    assert len(hits) == 1
    m = hits[0]
    sig = target[target.index("("):]
    return (s[:m.end()] + "\n    invoke-static/range {%s .. %s}, %s->%s%s\n" % (m.group(1), m.group(2), MENU, helper, sig)
            + s[m.end():])


def queue_button(s):
    return _queue_after(s, FAV_BUTTON, "queueAfterButton")


FG = "Lcom/chq/fix/FrameGen;"


def framegen_output(s):
    """ExoPlayerImpl's single video-output setter (d6.g0.T): frame generation may swap in its own
    surface first, and shuts down pipelines the player stopped using afterwards."""
    head = ".method public final T(Ljava/lang/Object;)V\n    .locals 10\n"
    assert s.count(head) == 1
    i = s.index(head) + len(head)
    s = (s[:i] + "\n    invoke-static {p0, p1}, " + FG + "->output(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;\n\n"
         "    move-result-object p1\n" + s[i:])
    store = "    iput-object p1, p0, Ld6/g0;->U:Ljava/lang/Object;\n"
    assert s.count(store) == 1
    j = s.index(store) + len(store)
    return s[:j] + "\n    invoke-static {p0, p1}, " + FG + "->outputSet(Ljava/lang/Object;Ljava/lang/Object;)V\n" + s[j:]


def framegen_early_release(s):
    """VideoFrameReleaseControl (v6.v): frames may be released up to FrameGen.earlyUs() ahead
    (50 ms as before, 120 ms while generating frames)."""
    old = "    const-wide/32 v3, 0xc350\n"
    assert s.count(old) == 1
    return s.replace(old, "    invoke-static {}, " + FG + "->earlyUs()J\n\n    move-result-wide v3\n")


def framegen_settings(s):
    """Settings screen (ic.d0): a Video section with the Frame generation row, after Player."""
    i = s.index("    const v1, 0x7f120339\n")
    call = "    invoke-static/range {v1 .. v6}, Lic/s0;->s(Ljava/lang/String;ZLj1/o;Lb1/u;II)V\n"
    j = s.index(call, i)
    assert j - i < 1200
    j += len(call)
    return (s[:j] + "\n    invoke-static/range {v1 .. v6}, " + FG
            + "->settingsSection(Ljava/lang/String;ZLj1/o;Lb1/u;II)V\n" + s[j:])


UPDATE = "Lcom/chq/fix/Update;"


def _swap_const(s, old, call, result):
    assert s.count(old) == 1, old
    return s.replace(old, "    invoke-static {}, " + UPDATE + "->" + call + "\n\n    " + result + "\n")


def update_check_url(s):
    """Update check (d.i): read version.json from this fork's repository, not cinemahq.app."""
    return _swap_const(s, '    const-string v1, "https://cinemahq.app/v/version.json"\n',
                       "versionUrl()Ljava/lang/String;", "move-result-object v1")


def update_download_url(s):
    """Update download (ad.a): fetch the APK from this fork's repository."""
    return _swap_const(s, '    const-string v0, "https://chq-api.ddns.me/chqdl/release.apk"\n',
                       "apkUrl()Ljava/lang/String;", "move-result-object v0")


def update_installed_version(s):
    """Update check result (i0.b1): compare version.json's Version with this build's, not 901."""
    anchor = "    iget v1, v2, Lsb/a1;->a:I\n"
    i = s.index(anchor)
    old = "    const/16 v3, 0x385\n"
    j = s.index(old, i)
    assert j - i < 200 and s.count(old) == 1
    return s[:j] + "    invoke-static {}, " + UPDATE + "->installed()I\n\n    move-result v3\n" + s[j + len(old):]


LOOK = "Lcom/chq/fix/Look;"


def look_root(s):
    """Root screen (a0.u2): always the built-in C-flix layout, never an installed skin."""
    read = ('    invoke-interface {v4, v5, v14}, Landroid/content/SharedPreferences;->getString'
            '(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;\n')
    assert s.count(read) == 1 and s.count('    const-string v5, "skin_id"\n') == 1
    i = s.index(read) + len(read)
    res = "    move-result-object v4\n"
    j = s.index(res, i)
    assert j - i < 80
    j += len(res)
    s = s[:j] + "\n    invoke-static {v4}, " + LOOK + "->skinId(Ljava/lang/String;)Ljava/lang/String;\n\n" \
        "    move-result-object v4\n" + s[j:]
    load = "Lnc/p;->e(Landroid/content/Context;Ljava/lang/String;)Lnc/k;"
    assert s.count(load) == 1
    return s.replace(load, LOOK + "->installedSkin(Landroid/content/Context;Ljava/lang/String;)Lnc/k;")


def look_no_installed_skins(s):
    """Start-up skin updates (bb.t), skin deep links (lb.h) and Settings (ic.s0) see no installed skins."""
    old = "Lnc/p;->f(Landroid/content/Context;)Ljava/util/List;"
    assert s.count(old) == 1
    return s.replace(old, LOOK + "->installedSkins(Landroid/content/Context;)Ljava/util/List;")


def look_settings_rows(s):
    """Settings (ic.n0): the Skin, Skin manifest URL, Install / refresh skins and Update skins at
    startup rows (between Language and Card Size) are replaced by calls that draw nothing."""
    a = s.index("    const v2, 0x7f12034c\n")  # Skin
    b = s.index("    const v2, 0x7f1202d6\n", a)  # Card Size
    assert s.count("    const v2, 0x7f12034c\n") == 1
    block = s[a:b]
    row = "Lic/s0;->p(Ljava/lang/String;Ljava/lang/String;Lc2/f;Lp1/r;Lkotlin/jvm/functions/Function0;Lb1/u;II)V"
    field = ("Lic/s0;->u(Ljava/lang/String;Ljava/lang/String;Lkotlin/jvm/functions/Function1;Lc2/f;Lp1/r;"
             "Ljava/lang/String;Le3/f0;Li0/p0;Ljava/lang/String;Ljava/lang/String;Lb1/u;II)V")
    toggle = "Lic/s0;->t(Ljava/lang/String;Ljava/lang/String;ZLkotlin/jvm/functions/Function1;Lc2/f;ZLb1/u;II)V"
    assert block.count(row) == 2 and block.count(field) == 1 and block.count(toggle) == 1
    block = (block.replace(row, LOOK + "->hiddenRow" + row[len("Lic/s0;->p"):])
             .replace(field, LOOK + "->hiddenField" + field[len("Lic/s0;->u"):])
             .replace(toggle, LOOK + "->hiddenToggle" + toggle[len("Lic/s0;->t"):]))
    assert "Lic/s0;->" not in block.replace("Lic/n0;", "")
    return s[:a] + block + s[b:]


# ---- Media-HQ name and artwork -------------------------------------------------------------

BRAND = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "brand", "res")
APP_NAME = "Media-HQ"

# Artwork (drawn by brand/make_brand.py) -> the obfuscated file it replaces in the official v9.1
# APK, with the first 12 hex digits of that file's md5 so a different APK fails loudly.
BRAND_FILES = [
    ("raw/splash.mp4", "cl.mp4", "ae6ab2ec7484"),  # opening animation (MainActivity's VideoView)
    ("drawable/splashlogo.png", "Ao.png", "f70c6c953ea1"),
    ("drawable/splashlogo_xmas.png", "6b.png", "bfe44dbbf551"),
    ("drawable/tv_banner.png", "gU.png", "dd6c9a11b289"),
    ("drawable/tv_banner_trans.png", "1w.png", "e72bdc339359"),
    ("drawable/tv_banner_trans_xmas.png", "6s.png", "c626384fb634"),
    ("drawable/tv_banner_xmas.png", "tG.png", "a4327c4c914a"),
    ("mipmap-mdpi/ic_banner.png", "Zc.png", "ea510279f9b2"),
    ("mipmap-hdpi/ic_banner.png", "rb.png", "50c0494b35f3"),
    ("mipmap-xhdpi/ic_banner.png", "aC.png", "271a56d15694"),
    ("mipmap-xxhdpi/ic_banner.png", "A4.png", "2c99ea678fb3"),
    ("mipmap-xxxhdpi/ic_banner.png", "dh.png", "33834f1d97df"),
    ("mipmap-mdpi/ic_launcher.png", "9w.png", "c090c54e7508"),
    ("mipmap-hdpi/ic_launcher.png", "yn.png", "d83b69c50af5"),
    ("mipmap-xhdpi/ic_launcher.png", "FS.png", "036be5ede3fa"),
    ("mipmap-xxhdpi/ic_launcher.png", "RJ.png", "cc031e57633e"),
    ("mipmap-xxxhdpi/ic_launcher.png", "o-.png", "de310f67282c"),
    ("mipmap-mdpi/ic_launcher_round.png", "zR.png", "70019aa6c2b1"),
    ("mipmap-hdpi/ic_launcher_round.png", "8c.png", "8deb329c7c10"),
    ("mipmap-xhdpi/ic_launcher_round.png", "wb.png", "6229f9879162"),
    ("mipmap-xxhdpi/ic_launcher_round.png", "fO.png", "bbdc5ca432d6"),
    # xxxhdpi round icon and favicon are the same picture, stored twice
    ("mipmap-xxxhdpi/ic_launcher_round.png", "Gc.png", "10700f8dedc5"),
    ("mipmap-xxxhdpi/favicon.png", "ha.png", "10700f8dedc5"),
]
# drawable/favicon (notification icon) is a vector of the old logo; its table entry is pointed at
# a PNG instead (Android picks the loader by file extension).
FAVICON_XML, FAVICON_PNG = "res/R0.xml", "res/mhq_favicon.png"


def _md5(path):
    import hashlib
    return hashlib.md5(open(path, "rb").read()).hexdigest()


def brand_files(root):
    import shutil
    for src, dst, md5 in BRAND_FILES:
        target = os.path.join(root, "res", dst)
        assert _md5(target).startswith(md5), "unexpected file at res/" + dst
        shutil.copyfile(os.path.join(BRAND, src), target)
    assert _md5(os.path.join(root, FAVICON_XML)).startswith("278246fc7e8b")
    os.remove(os.path.join(root, FAVICON_XML))
    shutil.copyfile(os.path.join(BRAND, "drawable/favicon.png"), os.path.join(root, FAVICON_PNG))
    print("patched artwork (%d files)" % (len(BRAND_FILES) + 1))


def brand_name(s):
    """Every shown "CinemaHQ" / "Cinema HQ" (all languages) becomes Media-HQ. Lower-case
    cinemahq (the cinemahq.app account site, Firebase ids) is an address, not the name, and stays."""
    return re.sub(r"Cinema ?HQ", APP_NAME, s)


def brand_strings(root):
    import arsc_strings
    path = os.path.join(root, "resources.arsc")
    data = open(path, "rb").read()
    _, _, strings, _ = arsc_strings.parse(data)
    assert strings.count("CinemaHQ") == 1 and strings.count(FAVICON_XML) == 1 and FAVICON_PNG not in strings
    new = [FAVICON_PNG if s == FAVICON_XML else brand_name(s) for s in strings]
    changed = sum(a != b for a, b in zip(strings, new))
    assert changed > 250, changed
    open(path, "wb").write(arsc_strings.rebuild(data, new))
    print("patched resources.arsc (%d strings)" % changed)


def brand_title(s):
    """The C-flix top bar title text (sb.x), drawn in code rather than from strings."""
    old = '    const-string v5, "CinemaHQ"\n'
    assert s.count(old) == 1
    return s.replace(old, '    const-string v5, "%s"\n' % APP_NAME)


def brand_consent(s):
    """bb.d records the consent text the user agreed to; keep it the same as the shown text."""
    old = '"Cinema HQ uses a small portion'
    assert s.count(old) == 1
    return s.replace(old, '"%s uses a small portion' % APP_NAME)


# ---- Netflix-style touches (v7.0) ----------------------------------------------------------

ACTION_BUTTON = "Lbc/a;->b(Ljava/lang/String;Lc2/f;Lkotlin/jvm/functions/Function0;Lp1/r;ZLb1/u;II)V"
WATCH_LABELS = ("0x7f120031", "0x7f12002a")  # action_watch, action_play


def brand_nav(s):
    """C-flix top bar (a.a.b): the red brand text."""
    old = '    const-string v8, "CINEMA HQ"\n'
    assert s.count(old) == 1
    return s.replace(old, '    const-string v8, "MEDIA HQ"\n')


def primary_watch(s):
    """The action button right after the Watch / Play label goes through Look.primaryButton, which
    marks it as the page's main button (drawn white)."""
    m = re.search(r"    const v\d+, (?:%s)\n" % "|".join(WATCH_LABELS), s)
    assert m and len(re.findall(r"    const v\d+, (?:%s)\n" % "|".join(WATCH_LABELS), s)) == 1
    j = s.index(ACTION_BUTTON, m.end())
    assert j - m.end() < 20000
    return s[:j] + LOOK + "->primaryButton" + ACTION_BUTTON[len("Lbc/a;->b"):] + s[j + len(ACTION_BUTTON):]


def primary_fill(s):
    """bc.a.b: the button's background colour (palette field c) passes through Look.buttonFill with
    the label (v1)."""
    get = "    iget-wide v7, v7, Lmc/d;->c:J\n"
    assert s.count(get) == 1
    i = s.index(get) + len(get)
    assert "move-object/from16 v1, p0" in s[:i]
    return s[:i] + "\n    invoke-static {v7, v8, v1}, " + LOOK + "->buttonFill(JLjava/lang/String;)J\n\n" \
        "    move-result-wide v7\n" + s[i:]


def primary_ink(s):
    """bc.l case 0 (the shared button's content): spinner, icon and label colours (palette field l)
    pass through Look.buttonInk with the label (v43)."""
    a = s.index("    :pswitch_6\n")
    b = s.index(".end method", a)
    block = s[a:b]
    ink = "    invoke-static {%s}, " + LOOK + "->buttonInk(JLjava/lang/String;)J\n\n    move-result-wide %s\n"
    wide = "    iget-wide v1, v1, Lmc/d;->l:J\n"  # spinner, then label text
    icon = "    iget-wide v4, v0, Lmc/d;->l:J\n"
    assert block.count(wide) == 2 and block.count(icon) == 1 and "check-cast v43, Ljava/lang/String;" in block
    block = block.replace(wide, wide + "\n    move-object/from16 v3, v43\n\n" + ink % ("v1, v2, v3", "v1"))
    block = block.replace(icon, icon + "\n    move-object/from16 v0, v43\n\n" + ink % ("v4, v5, v0", "v4"))
    return s[:a] + block + s[b:]


def cflix_metrics(s):
    """Per-layout default sizes (android.support.v4.media.session.b.k): the C-flix branch goes
    through Look.cflixMetrics."""
    old = "    invoke-direct/range {v0 .. v11}, Lnc/j;-><init>(FFFFFFFFFFF)V\n"
    assert s.count(old) == 1
    return s.replace(old, old + "\n    invoke-static {v0}, " + LOOK + "->cflixMetrics(Lnc/j;)Lnc/j;\n\n"
                     "    move-result-object v0\n")


ROWS = "Lcom/chq/fix/Rows;"
ROW_CALL = "Lvd/g;->d(Ljava/util/List;Lkotlin/jvm/functions/Function1;Lp1/r;FFLkotlin/jvm/functions/Function0;ILa0/t1;Lj1/o;Lb1/u;II)V"


def movie_rows(s):
    """bc.y case 0 (the Movies page row, page model oc.t0 in field e): the single row call goes to
    Rows.movies with the same arguments plus the page model (v6 is free there), which adds the
    Trending Now / Most Popular / New Releases rows above it."""
    a = s.index("    check-cast v1, Loc/t0;\n")
    call = "    invoke-static/range {v7 .. v18}, " + ROW_CALL + "\n"
    i = s.index(call, a)
    assert s.count(call) == 2 and s.count(call, a) == 1  # TV case first, then Movies
    new = "    iget-object v6, v0, Lbc/y;->e:Ljava/lang/Object;\n\n    invoke-static/range {v6 .. v18}, " + ROWS + \
        "->movies(Ljava/lang/Object;" + ROW_CALL[ROW_CALL.index("(") + 1:] + "\n"
    return s[:i] + new + s[i + len(call):]


def frame_rows(s):
    """sb.x.e (the C-flix page frame): the filters and row slots pass their rectangles (from the skin
    layout nc.a, or the computed sb.p) through Rows, and the banner and caption slots ask Rows
    whether to draw, with the layout (v1), so on the Movies page the rows can lift the one-row cap,
    draw the caption themselves and hide the banner once scrolled down."""
    m = re.search(r"\.method public static final e\(Lnc/a;FFZ.*?\n\.end method", s, re.S)
    body = m.group(0)
    assert "    move-object/from16 v1, p0\n" in body
    for reg, name in (("v5", "hero"), ("v6", "caption")):
        pat = re.compile(r"    if-eqz %s, (:cond_\w+)\n((?:\s*\.line \d+\n)*\s*)const-string v12, \"%s\"" % (reg, name))
        assert len(pat.findall(body)) == 1, name
        body = pat.sub(lambda g: "    invoke-static {%s, v1}, %s->%s(Lkotlin/jvm/functions/Function2;Lnc/a;)Z\n\n"
                       "    move-result v12\n\n    if-eqz v12, %s\n%sconst-string v12, \"%s\""
                       % (reg, ROWS, name, g.group(1), g.group(2), name), body)
    for name, reg, call, fn in (("filters", "v12", "    invoke-static {v12, v2, v13, v0, v3}, Lsb/x;->C(", "filtersRect"),
                                ("row", "v10", "    invoke-static {v10, v2, v11, v0, v3}, Lsb/x;->C(", "rowRect")):
        a = body.index('const-string v12, "%s"' % name)
        i = body.index(call, a)
        body = body[:i] + "    invoke-static {v1, %s}, %s->%s(Lnc/a;Lnc/c;)Lnc/c;\n\n    move-result-object %s\n\n" \
            % (reg, ROWS, fn, reg) + body[i:]
    return s[:m.start()] + body + s[m.end():]


def movies_layout(s):
    """bc.a.e (the Movies page): its skin layout (nc.i.a(.., "movies")) is handed to Rows, so the page
    frame hooks know which frame is the Movies page."""
    get = "    invoke-static {v0, v9}, Lnc/i;->a(Lnc/h;Ljava/lang/String;)Lnc/a;\n"
    assert s.count(get) == 1 and 'const-string v9, "movies"' in s
    i = s.index(get) + len(get)
    res = re.match(r"(\s*(?:\.line \d+\s*)*)    move-result-object v20\n", s[i:])
    assert res
    j = i + res.end()
    return s[:j] + "\n    invoke-static/range {v20 .. v20}, " + ROWS + "->moviesLayout(Lnc/a;)Lnc/a;\n\n" \
        "    move-result-object v20\n" + s[j:]


def banner_play(s):
    """vd.g.b (the C-flix banner's Play button): white fill (keeping its focus dimming) and black
    icon and text, via Look."""
    m = re.search(r"\.method public static final b\(Lkotlin/jvm/functions/Function0;Lb1/u;I\)V.*?\n\.end method", s, re.S)
    body = m.group(0)
    fill = re.compile(r"(    :goto_5\n(?:\s*\.line \d+\n)*)(\s*if-eqz v10, :cond_8\n)")
    ink = re.compile(r"(    :goto_7\n)")
    assert len(fill.findall(body)) == 1 and len(ink.findall(body)) == 1
    assert "iget-wide v12, v12, Lmc/d;->c:J" in body and "move-wide/from16 v17, v14" in body
    body = fill.sub(lambda g: g.group(1) + "    invoke-static {v12, v13}, " + LOOK + "->bannerFill(J)J\n\n"
                    "    move-result-wide v12\n" + g.group(2), body)
    body = ink.sub(lambda g: g.group(1) + "    invoke-static/range {v17 .. v18}, " + LOOK + "->bannerInk(J)J\n\n"
                   "    move-result-wide v17\n\n", body)
    return s[:m.start()] + body + s[m.end():]


def player_red_progress(s):
    """Player seek bar (ec.n0): the played part is the red accent all the time, not only while the
    bar has focus (it was dark grey otherwise)."""
    old = "    :cond_2\n    sget-wide v3, Lw1/u;->c:J\n"
    assert s.count(old) == 1 and s.count("iget-wide v3, v3, Lmc/d;->f:J") == 1
    return s.replace(old, "    :cond_2\n    invoke-static {}, Lmc/b;->k()Lmc/d;\n\n    move-result-object v3\n\n"
                     "    iget-wide v3, v3, Lmc/d;->f:J\n")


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
    edit(root, "ub/y.smali", menu_items)
    edit(root, "gb/k2.smali", saved_menu_order)
    edit(root, "a/b.smali", menu_text_compose)
    edit(root, "bg/t1.smali", menu_text_context)
    edit(root, "pb/n.smali", menu_routes)
    edit(root, "oc/x.smali", history_list)
    edit(root, "zb/a.smali", history_screen_mode)
    edit(root, "kc/g.smali", history_remove)
    edit(root, "ac/l0.smali", history_clear)
    for rel in ("bc/d.smali", "ac/j.smali", "ac/a0.smali"):
        edit(root, rel, queue_button)
    edit(root, "d6/g0.smali", framegen_output)
    edit(root, "v6/v.smali", framegen_early_release)
    edit(root, "ic/d0.smali", framegen_settings)
    edit(root, "d/i.smali", update_check_url)
    edit(root, "ad/a.smali", update_download_url)
    edit(root, "i0/b1.smali", update_installed_version)
    edit(root, "a0/u2.smali", look_root)
    for rel in ("bb/t.smali", "lb/h.smali", "ic/s0.smali"):
        edit(root, rel, look_no_installed_skins)
    edit(root, "ic/n0.smali", look_settings_rows)
    edit(root, "sb/x.smali", brand_title)
    edit(root, "bb/d.smali", brand_consent)
    edit(root, "a/a.smali", brand_nav)
    for rel in ("bc/d.smali", "kc/e.smali", "ic/p0.smali", "ic/m0.smali", "ac/k.smali", "yb/e.smali"):
        edit(root, rel, primary_watch)
    edit(root, "bc/a.smali", primary_fill)
    edit(root, "bc/l.smali", primary_ink)
    edit(root, "android/support/v4/media/session/b.smali", cflix_metrics)
    edit(root, "ec/n0.smali", player_red_progress)
    edit(root, "bc/y.smali", movie_rows)
    edit(root, "sb/x.smali", frame_rows)
    edit(root, "bc/a.smali", movies_layout)
    edit(root, "vd/g.smali", banner_play)
    brand_files(root)
    brand_strings(root)


if __name__ == "__main__":
    main()
