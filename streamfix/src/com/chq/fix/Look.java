package com.chq.fix;

import android.content.Context;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

/**
 * The interface is fixed to the app's built-in Netflix-style layout, "C-flix" (top navigation, a
 * billboard banner over the home screen, rows of wide landscape cards, near-black background and a
 * red accent). Skins are removed: the saved skin choice and any installed skin are ignored, no
 * skins are listed (so none are re-downloaded at start-up), and the skin rows are gone from
 * Settings.
 */
public final class Look {
    /** Compose colours (Color.value: ARGB in the top 32 bits). */
    static final long WHITE = 0xFFFFFFFFL << 32;
    static final long BLACK = 0xFF000000L << 32;

    /** C-flix landscape cards (dp): 156 x 88 instead of 220 x 124, so about six fit across a TV row. */
    static final float LANDSCAPE_W = 156f;
    static final float LANDSCAPE_H = 88f;

    /** Labels of the main play buttons (Watch, Play), which are drawn white with black text. */
    static final Set<String> PRIMARY = ConcurrentHashMap.newKeySet();

    /** The built-in layout every screen uses (mc.c "cflix"). */
    static final String LAYOUT = "cflix";

    private Look() {
    }

    /** Root screen (a0.u2): replaces the saved skin_id, so the layout is always C-flix. */
    public static String skinId(String saved) {
        return LAYOUT;
    }

    /** Root screen (a0.u2): installed skins are never loaded, so C-flix keeps its own colours and sizes. */
    public static nc.k installedSkin(Context ctx, String id) {
        return null;
    }

    /** Installed-skin list (nc.p.f) for start-up updates, deep links and Settings: always empty. */
    public static List installedSkins(Context ctx) {
        return Collections.emptyList();
    }

    /** Settings (ic.n0) Skin and Install / refresh skins rows (ic.s0.p): not drawn. */
    public static void hiddenRow(String title, String subtitle, c2.f icon, p1.r modifier, Function0 onClick,
                                 b1.u composer, int changed, int defaults) {
    }

    /** Settings (ic.n0) Skin manifest URL field (ic.s0.u): not drawn. */
    public static void hiddenField(String title, String value, Function1 onChange, c2.f icon, p1.r modifier,
                                   String placeholder, e3.f0 style, i0.p0 keyboard, String hint, String note,
                                   b1.u composer, int changed, int defaults) {
    }

    /** Settings (ic.d0) Resource Sharing section (ic.s0.s): not drawn, the sharing SDKs are gone. */
    public static void hiddenSection(String title, boolean open, j1.o content, b1.u composer, int changed, int defaults) {
    }

    /** Settings (ic.n0) Update skins at startup toggle (ic.s0.t): not drawn. */
    public static void hiddenToggle(String title, String subtitle, boolean on, Function1 onChange, c2.f icon,
                                    boolean enabled, b1.u composer, int changed, int defaults) {
    }

    /**
     * The Watch / Play button on movie, show, episode and billboard pages (bc.a.b, the app's shared
     * action button): remembers its label as a main button, then draws it as usual.
     */
    public static void primaryButton(String label, c2.f icon, Function0 onClick, p1.r modifier, boolean flag,
                                     b1.u composer, int changed, int defaults) {
        if (label != null) {
            PRIMARY.add(label);
        }
        bc.a.b(label, icon, onClick, modifier, flag, composer, changed, defaults);
    }

    /** Shared action button (bc.a.b) background: white for the main play button, else unchanged. */
    public static long buttonFill(long color, String label) {
        return label != null && PRIMARY.contains(label) ? WHITE : color;
    }

    /** Shared action button (bc.l) label, icon and spinner colour: black on the white main button. */
    public static long buttonInk(long color, String label) {
        return label != null && PRIMARY.contains(label) ? BLACK : color;
    }

    /** The banner's Play button (vd.g.b): white, keeping the original's alpha (its focus dimming). */
    public static long bannerFill(long color) {
        Rows.bannerPlay(color >>> 56 == 0xFF); // opaque only while focused
        return (color & 0xFF00000000000000L) | (WHITE & 0x00FFFFFFFFFFFFFFL);
    }
    /** The banner's Play button icon and text: black. */
    public static long bannerInk(long color) { return BLACK; }
    /** C-flix default sizes (SkinMetrics): smaller landscape cards, everything else as built in. */
    public static nc.j cflixMetrics(nc.j m) {
        return new nc.j(m.a, m.b, m.c, m.d, m.e, LANDSCAPE_W, LANDSCAPE_H, m.h, m.i, m.j, m.k);
    }
}
