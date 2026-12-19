// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import java.time.Duration;
import java.util.Objects;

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
 * backward-compatible shortcuts. A request inherits unset timeout and metadata
 * settings from the client. An explicit {@code includeMetadata(false)} overrides
 * a client default of {@code true}. Item TTL is per write, never a client default.
 */
public final class OperationOptions {

    private static final OperationOptions DEFAULTS = new OperationOptions(null, null, null);

    private final Duration timeout;
    private final Integer ttlSeconds;
    private final Boolean includeMetadata;

    private OperationOptions(Duration timeout, Integer ttlSeconds, Boolean includeMetadata) {
        this.timeout = timeout;
        this.ttlSeconds = ttlSeconds;
        this.includeMetadata = includeMetadata;
    }

    /** Returns shared empty options. As request options, these inherit the client's defaults. */
    public static OperationOptions defaults() {
        return DEFAULTS;
    }

    /** Sets only the native request timeout; null leaves it unset. Nonpositive durations are rejected. */
    public static OperationOptions withTimeout(Duration timeout) {
        return new OperationOptions(checkedTimeout(timeout), null, null);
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
     * Fills unset timeout and metadata settings from the validated client defaults.
     * The TTL comes only from this request.
     *
     * @param defaults fallback values for unspecified fields
     * @return the combined options
     */
    OperationOptions withDefaults(OperationOptions defaults) {
        Objects.requireNonNull(defaults, "defaults");
        if (defaults == DEFAULTS) {
            return this;
        }
        if (timeout == null && ttlSeconds == null && includeMetadata == null) {
            return defaults;
        }
        return new OperationOptions(timeout != null ? timeout : defaults.timeout, ttlSeconds,
                includeMetadata != null ? includeMetadata : defaults.includeMetadata);
    }

    /**
     * Returns the specified timeout, or {@code null} if unset. A request with no
     * timeout uses the client timeout, if configured; otherwise native defaults apply.
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * Document TTL in seconds for create/upsert operations, or {@code null} if not set.
     * Providers that do not support {@link Capability#ROW_LEVEL_TTL} will ignore this field.
     */
    public Integer ttlSeconds() {
        return ttlSeconds;
    }

    /**
     * Whether to request {@link DocumentResult#metadata()} on reads. Returns
     * {@code false} for an unset flag; as a request override, an unset flag
     * inherits the client setting. Available metadata fields depend on the provider.
     */
    public boolean includeMetadata() {
        return Boolean.TRUE.equals(includeMetadata);
    }

    public static final class Builder {
        private Duration timeout;
        private Integer ttlSeconds;
        private Boolean includeMetadata;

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
         * Sets the document TTL for this create/upsert request. It cannot be
         * used as a client default or assigned by a partial update.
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
         * Requests or suppresses write metadata on read, overriding the client
         * setting even when {@code false}. Available fields depend on the provider.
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

