// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.spi;

import com.multiclouddb.api.MulticloudDbError;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.ProviderId;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One monotonic budget shared by the public call and its native requests. */
public final class OperationDeadline {
    private static final ThreadLocal<OperationDeadline> CURRENT = new ThreadLocal<>();

    private final ProviderId provider;
    private final String operation;
    private final Duration timeout;
    private final long endNanos;
    private final LongSupplier nanoTime;

    private OperationDeadline(ProviderId provider, String operation, Duration timeout, long start, LongSupplier nanoTime) {
        this.provider = provider;
        this.operation = operation;
        this.timeout = timeout;
        // TimeUnit saturates even for a Duration too large for Duration.toNanos().
        this.endNanos = start + TimeUnit.NANOSECONDS.convert(timeout);
        this.nanoTime = nanoTime;
    }

    /** Scope the native deadline to this synchronous call, including nested calls on the same thread. */
    public static <T> T call(ProviderId provider, String operation, Duration timeout, long start,
                             LongSupplier nanoTime, Supplier<T> action) {
        var previous = CURRENT.get();
        if (previous == null && timeout == null) return action.get();
        var deadline = timeout == null ? null : new OperationDeadline(provider, operation, timeout, start, nanoTime);
        CURRENT.set(deadline);
        try {
            if (deadline != null) deadline.check();
            T result = action.get();
            if (deadline != null) deadline.check();
            return result;
        } catch (RuntimeException e) {
            if (deadline != null && !(e instanceof MulticloudDbException nativeError
                    && MulticloudDbErrorCategory.TIMEOUT.equals(nativeError.error().category()))) {
                deadline.remainingNanos(e);
            }
            throw e;
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    /** Deadline for this call, or null when native defaults apply. */
    public static OperationDeadline current() {
        return CURRENT.get();
    }

    /** Remaining time for native I/O, including any retries. */
    public Duration remaining() {
        return Duration.ofNanos(remainingNanos(null));
    }

    /** Stop local iteration when its call budget is exhausted. */
    public void check() {
        remainingNanos(null);
    }

    /** A local timeout has no native response or status code. */
    public MulticloudDbException expired(Throwable cause) {
        return new MulticloudDbException(new MulticloudDbError(MulticloudDbErrorCategory.TIMEOUT,
                operation + " exceeded its timeout of " + timeout, provider, operation, false,
                Map.of("timeout", timeout.toString())), cause);
    }

    private long remainingNanos(Throwable cause) {
        long remaining = endNanos - nanoTime.getAsLong();
        if (remaining <= 0) throw expired(cause);
        return remaining;
    }
}
