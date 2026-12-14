// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import com.multiclouddb.api.changefeed.ChangeFeedConfig;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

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
     * Opt-in logging of available provider-native details on supported paths.
     * Disabled by default; see {@link #nativeDiagnosticsEnabled()} for coverage.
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

    private MulticloudDbClientConfig(Builder builder) {
        this.provider = Objects.requireNonNull(builder.provider, "provider is required");
        this.connection = builder.connection != null ? Map.copyOf(builder.connection) : Collections.emptyMap();
        this.auth = builder.auth != null ? Map.copyOf(builder.auth) : Collections.emptyMap();
        this.defaultOptions = builder.defaultOptions != null ? builder.defaultOptions : OperationOptions.defaults();
        if (defaultOptions.ttlSeconds() != null) {
            throw new IllegalArgumentException(
                    "ttlSeconds is not allowed in defaultOptions; pass it to create() or upsert() instead");
        }
        this.nativeDiagnosticsEnabled = builder.nativeDiagnosticsEnabled;
        this.userAgentSuffix = builder.userAgentSuffix;
        this.changeFeed = builder.changeFeed != null ? builder.changeFeed : ChangeFeedConfig.defaults();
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

    /**
     * Default timeout and metadata settings for operations with omitted or
     * partially specified options. Requests can override either for one call.
     * An item TTL can only be set on an individual create or upsert request.
     */
    public OperationOptions defaultOptions() {
        return defaultOptions;
    }

    /**
     * Whether available native details are logged for Cosmos point/query responses
     * and DynamoDB point/query responses. Cosmos logs its native diagnostics object;
     * DynamoDB logs consumed capacity for point responses, and consumed capacity
     * plus HTTP response headers for query responses. Spanner exposes no
     * comparable native diagnostics object. This option does not enable native
     * logging for change-feed or cursor-discovery calls.
     * <p>
     * Disabled by default; enable via {@link Builder#nativeDiagnosticsEnabled(boolean)}.
     * Logging remains subject to the application's log levels. Existing Cosmos
     * slow-operation and error diagnostics are independent of this option;
     * an opted-in point response already logged at WARN is not repeated at INFO.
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

        /**
         * Set the default timeout and metadata settings. If {@link OperationOptions#ttlSeconds()}
         * is non-null, {@link #build()} throws {@link IllegalArgumentException}.
         */
        public Builder defaultOptions(OperationOptions options) {
            this.defaultOptions = options;
            return this;
        }

        /**
         * Enables logging of available native details on the paths documented by
         * {@link MulticloudDbClientConfig#nativeDiagnosticsEnabled()}.
         * Opt-in because native details can be expensive to render and may contain
         * sensitive information. This option does not add native-detail access to
         * portable responses or expose provider types to application code.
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
         * Build and return an immutable {@link MulticloudDbClientConfig}.
         *
         * @throws IllegalArgumentException if the default operation options specify an item TTL
         */
        public MulticloudDbClientConfig build() {
            return new MulticloudDbClientConfig(this);
        }
    }
}
