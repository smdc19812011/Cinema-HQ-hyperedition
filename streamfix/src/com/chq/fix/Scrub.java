package com.chq.fix;

import androidx.compose.ui.input.pointer.PointerInputEventHandler;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import kotlin.ResultKt;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import kotlin.coroutines.jvm.internal.SuspendLambda;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

/**
 * Drag-to-scrub for the player's seek bar (the composable ec.c.l).
 *
 * The app's bar only reacted to taps: dragging did nothing until the finger lifted. This handler
 * replaces its pointer input. While a finger (or mouse button) is down, the thumb follows it
 * through the bar's own scrub state (the same one the D-pad uses); one seek happens on release.
 * A mouse wheel over the bar scrubs too, and the bar's existing 1 s idle timer then seeks.
 *
 * Hooks, all patched in by apply_patches.py:
 *  - {@link #wrap} replaces the bar's tap handler (ec.t0) with {@link Handler};
 *  - {@link #position} records the play position each time the bar's key handler is rebuilt;
 *  - {@link #isTouching} stops the idle timer (ec.r0) seeking while a finger is still down.
 */
public final class Scrub {
    private static volatile boolean touching;
    private static final Map<Object, WeakReference<Handler>> WRAPPED = new WeakHashMap<>();
    private static final Map<Object, float[]> POSITION = new WeakHashMap<>();

    private Scrub() {
    }

    public static boolean isTouching() {
        return touching;
    }

    /** @param scrubbing the bar's Boolean "scrubbing" state; @param position played fraction 0..1 */
    public static void position(Object scrubbing, float position) {
        synchronized (POSITION) {
            POSITION.put(scrubbing, new float[] {position});
        }
    }

    private static float positionOf(Object scrubbing) {
        synchronized (POSITION) {
            float[] p = POSITION.get(scrubbing);
            return p == null ? 0f : p[0];
        }
    }

    /**
     * Returns the replacement for the bar's tap handler. The same instance comes back for the same
     * original so Compose doesn't restart pointer input (and cut off a drag) on every recomposition.
     */
    public static PointerInputEventHandler wrap(Object original, Object scrubbing, Object fraction) {
        if (!(original instanceof ec.t0) || !(scrubbing instanceof b1.g1) || !(fraction instanceof b1.m1)) {
            return (PointerInputEventHandler) original;
        }
        synchronized (WRAPPED) {
            WeakReference<Handler> ref = WRAPPED.get(original);
            Handler h = ref == null ? null : ref.get();
            if (h == null || h.scrubbing != scrubbing || h.fraction != fraction) {
                h = new Handler((ec.t0) original, (b1.g1) scrubbing, (b1.m1) fraction);
                WRAPPED.put(original, new WeakReference<>(h));
            }
            return h;
        }
    }

    static float clamp(float f) {
        return f < 0f ? 0f : (f > 1f ? 1f : f);
    }

    static final class Handler implements PointerInputEventHandler {
        final long duration;
        final boolean enabled;
        final Function1 onSeek;
        final Function0 onInteract;
        final b1.g1 scrubbing;
        final b1.m1 fraction;
        private boolean dragging;
        private long lastInteract;

        Handler(ec.t0 t, b1.g1 scrubbing, b1.m1 fraction) {
            this.duration = t.a;
            this.enabled = t.b;
            this.onSeek = t.c;
            this.onInteract = t.d;
            this.scrubbing = scrubbing;
            this.fraction = fraction;
        }

        @Override
        public Object invoke(j2.c0 scope, Continuation continuation) {
            j2.s0 node = (j2.s0) scope;
            Object r = node.O0(new Loop(this, node, null), continuation);
            return r == IntrinsicsKt.getCOROUTINE_SUSPENDED() ? r : Unit.INSTANCE;
        }

        private boolean isScrubbing() {
            Object v = ((b1.l3) scrubbing).getValue();
            return v instanceof Boolean && (Boolean) v;
        }

        private void interact(boolean force) {
            long now = System.currentTimeMillis();
            if (force || now - lastInteract > 300) {
                lastInteract = now;
                onInteract.invoke(); // keeps the controls from auto-hiding mid-drag
            }
        }

        void onEvent(j2.p event, j2.s0 node) {
            List changes = event.a;
            if (changes == null || changes.isEmpty() || !enabled || duration <= 0) {
                return;
            }
            j2.y c = (j2.y) changes.get(0);
            int width = (int) (node.S >> 32);
            if (width <= 0) {
                return;
            }
            float f = clamp(Float.intBitsToFloat((int) (c.c >> 32)) / width);
            boolean pressed = c.d;
            boolean wasPressed = c.h;
            if (!dragging) {
                if (pressed && !wasPressed) {
                    dragging = true;
                    touching = true;
                    fraction.h(f);
                    scrubbing.setValue(Boolean.TRUE);
                    c.a();
                    interact(true);
                } else if (!pressed && c.j != 0L) {
                    wheel(c);
                }
                return;
            }
            if (pressed) {
                if (f != fraction.g()) {
                    fraction.h(f);
                }
                c.a();
                interact(false);
                return;
            }
            dragging = false;
            touching = false;
            c.a();
            onSeek.invoke(Long.valueOf((long) (fraction.g() * duration)));
            scrubbing.setValue(Boolean.FALSE);
            interact(true);
        }

        /** Mouse wheel / trackpad scroll over the bar: 1% per notch; the bar's idle timer seeks. */
        private void wheel(j2.y c) {
            float dx = Float.intBitsToFloat((int) (c.j >> 32));
            float dy = Float.intBitsToFloat((int) (c.j & 0xffffffffL));
            float delta = Math.abs(dy) >= Math.abs(dx) ? -dy : dx; // wheel up or right = forward
            if (delta == 0f) {
                return;
            }
            float base = isScrubbing() ? fraction.g() : positionOf(scrubbing);
            fraction.h(clamp(base + Math.signum(delta) * 0.01f));
            scrubbing.setValue(Boolean.TRUE);
            c.a();
            interact(true);
        }

        void cancelled() {
            if (dragging) {
                dragging = false;
                touching = false;
                scrubbing.setValue(Boolean.FALSE);
            }
        }
    }

    /** The awaitPointerEventScope { while (true) awaitPointerEvent() } loop, as a coroutine. */
    static final class Loop extends SuspendLambda implements Function2<Object, Object, Object> {
        private final Handler handler;
        private final j2.s0 node;
        private j2.r0 scope;
        private int label;

        Loop(Handler handler, j2.s0 node, Continuation completion) {
            super(2, completion);
            this.handler = handler;
            this.node = node;
        }

        @Override
        public Continuation create(Object value, Continuation completion) {
            Loop l = new Loop(handler, node, completion);
            l.scope = (j2.r0) value;
            return l;
        }

        @Override
        public Object invoke(Object receiver, Object completion) {
            return ((Loop) create(receiver, (Continuation) completion)).invokeSuspend(Unit.INSTANCE);
        }

        @Override
        public Object invokeSuspend(Object result) {
            try {
                if (label == 1) {
                    ResultKt.throwOnFailure(result);
                    handler.onEvent((j2.p) result, node);
                }
                label = 1;
                Object suspended = IntrinsicsKt.getCOROUTINE_SUSPENDED();
                while (true) {
                    Object event = scope.b(j2.q.c, this); // PointerEventPass.Main
                    if (event == suspended) {
                        return suspended;
                    }
                    handler.onEvent((j2.p) event, node);
                }
            } catch (RuntimeException | Error e) {
                handler.cancelled();
                throw e;
            }
        }
    }
}
