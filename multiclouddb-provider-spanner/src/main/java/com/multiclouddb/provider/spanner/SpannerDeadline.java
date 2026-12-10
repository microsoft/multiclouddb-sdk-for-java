// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.provider.spanner;

import com.multiclouddb.spi.OperationDeadline;
import io.grpc.Context;

import java.time.Duration;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Supplies the same absolute deadline to Spanner retries and resumed streams. */
final class SpannerDeadline implements AutoCloseable {
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, r -> {
        var thread = new Thread(null, r, "multiclouddb-spanner-deadline", 0, false);
        thread.setDaemon(true);
        return thread;
    });

    SpannerDeadline() {
        timer.setRemoveOnCancelPolicy(true);
    }

    <T> T call(Supplier<T> request) {
        Duration remaining = OperationDeadline.remaining();
        if (remaining == null) return request.get();
        try (var scoped = Context.current().withDeadlineAfter(remaining.toNanos(), TimeUnit.NANOSECONDS, timer)) {
            Context previous = scoped.attach();
            try {
                return request.get();
            } finally {
                scoped.detach(previous);
            }
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
