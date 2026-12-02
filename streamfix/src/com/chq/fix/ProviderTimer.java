package com.chq.fix;

import android.util.Log;
import kotlin.ResultKt;
import kotlin.Unit;
import kotlin.collections.CollectionsKt;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import kotlin.coroutines.jvm.internal.ContinuationImpl;
import kotlin.coroutines.jvm.internal.SuspendLambda;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.TimeoutKt;

/**
 * Time limit for one provider search. The app runs its scrapers a few at a time and waits for
 * each to finish, so one that chains slow requests held a slot for minutes. Patched in place of
 * every call to the provider interface (com.app.mlounge.data.providers.x.a): a provider that
 * runs past {@link #LIMIT_MS} counts as having found nothing, freeing its slot.
 */
public final class ProviderTimer {
    static final long LIMIT_MS = Long.getLong("chq.providerLimitMs", 30_000L);
    static final String TAG = "CHQ-Providers";

    private ProviderTimer() {
    }

    /** Same contract as x.a(tmdbId, type, season, episode, continuation): a List, or SUSPENDED. */
    public static Object a(com.app.mlounge.data.providers.x provider, String id, String type, Integer season,
                           Integer episode, ContinuationImpl continuation) {
        return new Guard(provider, id, type, season, episode, continuation).invokeSuspend(Unit.INSTANCE);
    }

    /** withTimeoutOrNull(LIMIT_MS) { provider.a(...) } ?: emptyList() */
    static final class Guard extends ContinuationImpl {
        private final com.app.mlounge.data.providers.x provider;
        private final String id;
        private final String type;
        private final Integer season;
        private final Integer episode;
        private final long startedAt = System.currentTimeMillis();
        private int label;

        Guard(com.app.mlounge.data.providers.x provider, String id, String type, Integer season, Integer episode,
              Continuation completion) {
            super(completion);
            this.provider = provider;
            this.id = id;
            this.type = type;
            this.season = season;
            this.episode = episode;
        }

        @Override
        public Object invokeSuspend(Object result) {
            if (label == 0) {
                label = 1;
                result = TimeoutKt.withTimeoutOrNull(LIMIT_MS, new Call(this), this);
                if (result == IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
                    return result;
                }
            } else {
                ResultKt.throwOnFailure(result);
            }
            long ms = System.currentTimeMillis() - startedAt;
            if (result == null) {
                Log.w(TAG, provider.getName() + " gave up after " + ms + " ms");
                return CollectionsKt.emptyList();
            }
            Log.d(TAG, provider.getName() + " answered in " + ms + " ms");
            return result;
        }
    }

    static final class Call extends SuspendLambda implements Function2<Object, Object, Object> {
        private final Guard g;
        private int label;

        Call(Guard g) {
            this(g, null);
        }

        Call(Guard g, Continuation completion) {
            super(2, completion);
            this.g = g;
        }

        @Override
        public Continuation create(Object value, Continuation completion) {
            return new Call(g, completion);
        }

        @Override
        public Object invoke(Object scope, Object completion) {
            return ((Call) create(scope, (Continuation) completion)).invokeSuspend(Unit.INSTANCE);
        }

        @Override
        public Object invokeSuspend(Object result) {
            if (label == 0) {
                label = 1;
                return g.provider.a(g.id, g.type, g.season, g.episode, this);
            }
            ResultKt.throwOnFailure(result);
            return result;
        }
    }
}
