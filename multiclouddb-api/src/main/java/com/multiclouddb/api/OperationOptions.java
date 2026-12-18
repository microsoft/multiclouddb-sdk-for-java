// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import java.time.Duration;

/**
 * Portable operation options: timeout, TTL, and metadata controls.
 * <p>
 * A positive timeout applies to the native request or RPC for supported CRUD
 * and query calls. It excludes work the Multicloud SDK does before and after
 * the request, so the public method can take longer and still succeed.
 * A per-call value overrides the client default; if neither is set, native defaults apply.
 * Change Feed is not covered. A timed-out write may already have committed.
 * Use {@link #builder()} for the full set of options; the static
 * factory methods {@link #defaults()} and {@link #withTimeout(Duration)} are
 * backward-compatible shortcuts.
 */
public final class OperationOptions {

    private static final OperationOptions DEFAULTS = new OperationOptions(null, null, false);

    private final Duration timeout;
    /** TTL in seconds for create/upsert operations; {@code null} means no TTL (FR-054). */
    private final Integer ttlSeconds;
    /** When {@code true}, providers that support {@link Capability#WRITE_TIMESTAMP} return {@link DocumentMetadata} (FR-058). */
    private final boolean includeMetadata;

    private OperationOptions(Duration timeout, Integer ttlSeconds, boolean includeMetadata) {
        this.timeout = timeout;
        this.ttlSeconds = ttlSeconds;
        this.includeMetadata = includeMetadata;
    }

    /** Returns the shared defaults instance (no timeout, no TTL, no metadata). */
    public static OperationOptions defaults() {
        return DEFAULTS;
    }

    /** Sets only the native request timeout; null leaves it unset. Nonpositive durations are rejected. */
    public static OperationOptions withTimeout(Duration timeout) {
        return new OperationOptions(checkedTimeout(timeout), null, false);
    }

    private static Duration checkedTimeout(Duration timeout) {
        if (timeout != null && (timeout.isNegative() || timeout.isZero())) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        return timeout;
    }

    /** Returns a new {@link Builder} for constructing options with full control. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns the specified timeout, or {@code null} if unset. A request with no
     * timeout uses the client timeout, if configured; otherwise native defaults apply.
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * Document TTL in seconds for create/upsert operations, or {@code null} if no TTL.
     * Providers that do not support {@link Capability#ROW_LEVEL_TTL} will ignore this field.
     */
    public Integer ttlSeconds() {
        return ttlSeconds;
    }

    /**
     * When {@code true}, the provider will attempt to populate {@link DocumentResult#metadata()}
     * on read responses. Providers that do not support {@link Capability#WRITE_TIMESTAMP} will
     * return {@code null} metadata regardless.
     */
    public boolean includeMetadata() {
        return includeMetadata;
    }

    public static final class Builder {
        private Duration timeout;
        private Integer ttlSeconds;
        private boolean includeMetadata = false;

        private Builder() {
        }

        /**
         * Sets the native request timeout, not a deadline for the entire client call.
         *
         * @param timeout positive native request timeout, or null to leave it unset
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            this.timeout = checkedTimeout(timeout);
            return this;
        }

        /**
         * Sets a document TTL for create/upsert operations.
         *
         * @param ttlSeconds time-to-live in seconds (must be >= 1)
         * @return this builder
         */
        public Builder ttlSeconds(int ttlSeconds) {
            if (ttlSeconds < 1) {
                throw new IllegalArgumentException("ttlSeconds must be >= 1");
            }
            this.ttlSeconds = ttlSeconds;
            return this;
        }

        /**
         * Requests write-metadata (last modified timestamp, TTL expiry, version) on read.
         * Providers that do not support {@link Capability#WRITE_TIMESTAMP} return {@code null}
         * metadata regardless.
         *
         * @param includeMetadata whether to request metadata
         * @return this builder
         */
        public Builder includeMetadata(boolean includeMetadata) {
            this.includeMetadata = includeMetadata;
            return this;
        }

        public OperationOptions build() {
            return new OperationOptions(timeout, ttlSeconds, includeMetadata);
        }
    }
}

