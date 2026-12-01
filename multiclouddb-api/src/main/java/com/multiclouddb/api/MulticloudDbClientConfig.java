// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import com.multiclouddb.api.changefeed.ChangeFeedConfig;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Immutable configuration for creating a {@link MulticloudDbClient}.
 * <p>
 * Selects the provider and supplies connection and auth details plus portable
 * operation defaults. Once built, all map accessors return
 * <em>unmodifiable</em> views — any attempt to mutate them will throw
 * {@link UnsupportedOperationException}.
 * <p>
 * Use {@link #builder()} to construct instances.
 */
public final class MulticloudDbClientConfig {

    private final ProviderId provider;
    private final Map<String, String> connection;
    private final Map<String, String> auth;
    private final OperationOptions defaultOptions;

    /**
     * When true, providers log the full native diagnostics object on every
     * operation (e.g., {@code CosmosDiagnostics} for Cosmos DB).
     * Disabled by default to avoid the per-call string-serialisation overhead.
     * Enable via {@link Builder#nativeDiagnosticsEnabled(boolean)}.
     */
    private final boolean nativeDiagnosticsEnabled;

    /**
     * Optional suffix appended to the SDK's user agent string.
     * When set, outgoing requests include the user agent
     * {@code multiclouddb-sdk-java/<version> <userAgentSuffix>}.
     * {@code null} when no custom suffix is configured.
     */
    private final String userAgentSuffix;

    /**
     * Change-feed configuration (e.g. extended-retention opt-in).
     * Defaults to {@link ChangeFeedConfig#defaults()} (no opt-in) so callers
     * that never touch this knob behave identically to v1.
     */
    private final ChangeFeedConfig changeFeed;
    private final Function<Object, String> changeFeedCursorSerializer;
    private final BiFunction<String, Class<?>, Object> changeFeedCursorDeserializer;

    private MulticloudDbClientConfig(Builder builder) {
        this.provider = Objects.requireNonNull(builder.provider, "provider is required");
        this.connection = builder.connection != null ? Map.copyOf(builder.connection) : Collections.emptyMap();
        this.auth = builder.auth != null ? Map.copyOf(builder.auth) : Collections.emptyMap();
        this.defaultOptions = builder.defaultOptions != null ? builder.defaultOptions : OperationOptions.defaults();
        this.nativeDiagnosticsEnabled = builder.nativeDiagnosticsEnabled;
        this.userAgentSuffix = builder.userAgentSuffix;
        this.changeFeed = builder.changeFeed != null ? builder.changeFeed : ChangeFeedConfig.defaults();
        this.changeFeedCursorSerializer = builder.changeFeedCursorSerializer;
        this.changeFeedCursorDeserializer = builder.changeFeedCursorDeserializer;
    }

    /** The target provider. */
    public ProviderId provider() {
        return provider;
    }

    /**
     * Connection properties (endpoint URL, region, database name, etc.).
     * <p>
     * The returned map is <em>unmodifiable</em>; mutations throw
     * {@link UnsupportedOperationException}.
     */
    public Map<String, String> connection() {
        return connection;
    }

    /**
     * Authentication properties (keys, credentials, tenant ID, etc.).
     * <p>
     * The returned map is <em>unmodifiable</em>; mutations throw
     * {@link UnsupportedOperationException}.
     */
    public Map<String, String> auth() {
        return auth;
    }

    /** Default operation options applied when per-call options are omitted. */
    public OperationOptions defaultOptions() {
        return defaultOptions;
    }

    /**
     * Whether the full native diagnostics object is logged on every operation.
     * Disabled by default; enable via {@link Builder#nativeDiagnosticsEnabled(boolean)}.
     */
    public boolean nativeDiagnosticsEnabled() {
        return nativeDiagnosticsEnabled;
    }

    /**
     * Optional customer-provided suffix appended to the SDK user agent string.
     * Returns {@code null} when no custom suffix is configured.
     *
     * @see Builder#userAgentSuffix(String)
     */
    public String userAgentSuffix() {
        return userAgentSuffix;
    }

    /**
     * Change-feed configuration (extended-retention opt-in, etc.).
     * Never {@code null}; an unset config returns {@link ChangeFeedConfig#defaults()}.
     */
    public ChangeFeedConfig changeFeed() {
        return changeFeed;
    }

    /** Application-owned change-feed cursor JSON writer, or {@code null} when not configured. */
    public Function<Object, String> changeFeedCursorSerializer() {
        return changeFeedCursorSerializer;
    }

    /** Application-owned change-feed cursor JSON reader, or {@code null} when not configured. */
    public BiFunction<String, Class<?>, Object> changeFeedCursorDeserializer() {
        return changeFeedCursorDeserializer;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Fluent builder for {@link MulticloudDbClientConfig}.
     * <p>
     * All bulk {@code Map}-accepting setters make a defensive copy of the supplied
     * map so subsequent mutations by the caller do not affect the builder state.
     */
    public static final class Builder {
        private ProviderId provider;
        private Map<String, String> connection;
        private Map<String, String> auth;
        private OperationOptions defaultOptions;
        private boolean nativeDiagnosticsEnabled = false;
        private String userAgentSuffix;
        private ChangeFeedConfig changeFeed;
        private Function<Object, String> changeFeedCursorSerializer;
        private BiFunction<String, Class<?>, Object> changeFeedCursorDeserializer;

        /** Set the target provider. */
        public Builder provider(ProviderId provider) {
            this.provider = provider;
            return this;
        }

        /** Add a single connection property. */
        public Builder connection(String key, String value) {
            if (this.connection == null)
                this.connection = new HashMap<>();
            this.connection.put(key, value);
            return this;
        }

        /**
         * Replace all connection properties with the given map.
         * A defensive copy is made immediately.
         */
        public Builder connection(Map<String, String> connection) {
            this.connection = connection != null ? new HashMap<>(connection) : null;
            return this;
        }

        /** Add a single auth property. */
        public Builder auth(String key, String value) {
            if (this.auth == null)
                this.auth = new HashMap<>();
            this.auth.put(key, value);
            return this;
        }

        /**
         * Replace all auth properties with the given map.
         * A defensive copy is made immediately.
         */
        public Builder auth(Map<String, String> auth) {
            this.auth = auth != null ? new HashMap<>(auth) : null;
            return this;
        }

        /** Set the default operation options. */
        public Builder defaultOptions(OperationOptions options) {
            this.defaultOptions = options;
            return this;
        }

        /**
         * When set to true, providers log the full native diagnostics string on every
         * operation (e.g., Cosmos {@code CosmosDiagnostics.toString()}).
         * This is an opt-in due to the per-call string-serialisation cost.
         * Portability is preserved — the portable API is unaffected; diagnostics are
         * captured and logged internally without leaking provider types into application
         * code.
         */
        public Builder nativeDiagnosticsEnabled(boolean enabled) {
            this.nativeDiagnosticsEnabled = enabled;
            return this;
        }

        /** Maximum allowed length for {@link #userAgentSuffix}. */
        private static final int USER_AGENT_SUFFIX_MAX_LENGTH = 256;

        /**
         * Set a custom suffix that is appended to the SDK's user agent string.
         * <p>
         * The resulting user agent sent with every request is:
         * {@code multiclouddb-sdk-java/<version> <suffix>}.
         * Pass {@code null} to clear a previously set suffix.
         * <p>
         * The suffix is trimmed of leading/trailing whitespace; an empty
         * (or whitespace-only) suffix is omitted from the resulting user agent.
         * <p>
         * The suffix must contain only printable ASCII characters (0x20-0x7E)
         * or HTAB (0x09), and must not exceed {@value #USER_AGENT_SUFFIX_MAX_LENGTH}
         * characters. Control characters such as CR, LF, and NUL are rejected to
         * prevent HTTP header injection.
         *
         * @param suffix the application-specific identifier to append
         * @return this builder
         * @throws IllegalArgumentException if {@code suffix} exceeds the maximum
         *         length or contains disallowed characters
         */
        public Builder userAgentSuffix(String suffix) {
            if (suffix != null) {
                suffix = suffix.trim();
                if (suffix.length() > USER_AGENT_SUFFIX_MAX_LENGTH) {
                    throw new IllegalArgumentException(
                            "userAgentSuffix length must be <= " + USER_AGENT_SUFFIX_MAX_LENGTH
                                    + " characters (was " + suffix.length() + ")");
                }
                for (int i = 0; i < suffix.length(); i++) {
                    char c = suffix.charAt(i);
                    if (c == '\t') {
                        continue;
                    }
                    if (c < 0x20 || c > 0x7E) {
                        throw new IllegalArgumentException(
                                "userAgentSuffix contains invalid character at index " + i
                                        + " (0x" + Integer.toHexString(c)
                                        + "); only printable ASCII (0x20-0x7E) and HTAB are allowed");
                    }
                }
            }
            this.userAgentSuffix = suffix;
            return this;
        }

        /**
         * Set the change-feed configuration (extended-retention opt-in, etc.).
         * Pass {@code null} (or omit the call) to use the portable baseline —
         * {@link ChangeFeedConfig#defaults()}.
         * <p>
         * Validation runs at {@link ChangeFeedConfig.Builder#build()} time, so
         * an illegal request surfaces before this setter is reached.
         */
        public Builder changeFeed(ChangeFeedConfig changeFeed) {
            this.changeFeed = changeFeed;
            return this;
        }

        /**
         * Register the JSON writer and reader used only for change-feed cursor persistence.
         * <p>
         * Both callbacks are required together; validation precedes replacement of any
         * existing pair. Omit this method when cursor persistence is not needed.
         * No default JSON library is provided. This does not configure document mapping
         * or query continuation tokens.
         * <p>
         * The writer receives neutral Map/List/scalar values. The reader is called with
         * {@code Object.class} and must return neutral values using the established v1
         * cursor JSON parser/numeric profile (see {@code docs/guide.md}). Numeric results
         * must be exactly Byte, Short, Integer, Long, Float, Double, BigInteger or
         * BigDecimal, not subclasses or other Number implementations.
         * Callbacks must be thread-safe, preserve values, and must not mutate or retain
         * their arguments. Returned containers must not be modified until decoding
         * returns; the cursor retains only extracted immutable state.
         * Signal JSON processing failures with {@link java.io.UncheckedIOException};
         * other callback failures are treated as contract violations.
         * <p>
         * The immutable configuration retains callback references, not snapshots of a
         * mutable mapper. Finish mapper configuration before use. The SDK never closes
         * application-owned mappers.
         *
         * @param serializer JSON writer for the SDK-owned cursor envelope
         * @param deserializer JSON reader, separate from DTO mapping
         * @return this builder
         * @throws NullPointerException if either callback is null
         */
        public Builder changeFeedCursorSerialization(Function<Object, String> serializer,
                BiFunction<String, Class<?>, Object> deserializer) {
            Objects.requireNonNull(serializer, "change-feed cursor serializer is required");
            Objects.requireNonNull(deserializer, "change-feed cursor deserializer is required");
            this.changeFeedCursorSerializer = serializer;
            this.changeFeedCursorDeserializer = deserializer;
            return this;
        }

        /** Build and return an immutable {@link MulticloudDbClientConfig}. */

        public MulticloudDbClientConfig build() {
            return new MulticloudDbClientConfig(this);
        }
    }
}
