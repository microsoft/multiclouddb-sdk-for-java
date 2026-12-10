// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.spi;

import com.multiclouddb.api.MulticloudDbError;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.ProviderId;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    private final ThreadPoolExecutor workers;
    private volatile boolean abandoned;

    public OperationDeadline(ProviderId provider, String operation, Duration timeout, long start,
                             LongSupplier nanoTime, ThreadPoolExecutor workers) {
        this.provider = provider;
        this.operation = operation;
        this.timeout = timeout;
        // TimeUnit saturates even for a Duration too large for Duration.toNanos().
        this.endNanos = start + TimeUnit.NANOSECONDS.convert(timeout);
        this.nanoTime = nanoTime;
        this.workers = workers;
    }

    /** Bound the entire call, not just the wait for any individual native RPC. */
    public <T> T run(Supplier<T> action) {
        var task = new FutureTask<>(() -> {
            CURRENT.set(this);
            try {
                check();
                return action.get();
            } finally {
                CURRENT.remove();
            }
        });
        workers.execute(task);
        try {
            T result = task.get(remainingNanos(), TimeUnit.NANOSECONDS);
            check(); // A completed Future can still win get() after the deadline.
            return result;
        } catch (TimeoutException e) {
            throw expired(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MulticloudDbException(new MulticloudDbError(MulticloudDbErrorCategory.PROVIDER_ERROR,
                    "Interrupted while waiting for " + operation, provider, operation, false, Map.of()), e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Error error) throw error;
            if (cause instanceof MulticloudDbException nativeError
                    && MulticloudDbErrorCategory.TIMEOUT.equals(nativeError.error().category())) throw nativeError;
            if (nanosLeft() <= 0) throw expired(cause);
            if (cause instanceof RuntimeException exception) throw exception;
            throw new IllegalStateException(cause);
        } finally {
            if (!task.isDone()) {
                abandoned = true;
                if (task.cancel(true)) workers.remove(task);
            }
        }
    }

    /** Remaining native request budget, or null when the caller supplied no deadline. */
    public static Duration remaining() {
        var deadline = CURRENT.get();
        return deadline == null ? null : Duration.ofNanos(deadline.remainingNanos());
    }

    /** A reentrant, untimed public call must not inherit another call's scoped budget. */
    public static <T> T untimed(Supplier<T> action) {
        var outer = CURRENT.get();
        if (outer == null) return action.get();
        CURRENT.remove();
        try {
            return action.get();
        } finally {
            CURRENT.set(outer);
        }
    }

    /** Check the budget while preparing caller-owned input, before handing it to a worker. */
    public void check() {
        remainingNanos();
    }

    private long remainingNanos() {
        long remaining = nanosLeft();
        if (abandoned || remaining <= 0) throw expired(null);
        return remaining;
    }

    private long nanosLeft() {
        return endNanos - nanoTime.getAsLong();
    }

    private MulticloudDbException expired(Throwable cause) {
        return new MulticloudDbException(new MulticloudDbError(MulticloudDbErrorCategory.TIMEOUT,
                operation + " exceeded its timeout of " + timeout, provider, operation, false,
                Map.of("timeout", timeout.toString())), cause);
    }
}
