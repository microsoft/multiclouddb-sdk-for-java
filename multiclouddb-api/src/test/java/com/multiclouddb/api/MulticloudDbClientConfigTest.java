// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api;

import com.multiclouddb.api.changefeed.ChangeFeedConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MulticloudDbClientConfigTest {

    @Test
    void minimalConfig() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .build();

        assertEquals(ProviderId.COSMOS, config.provider());
        assertTrue(config.connection().isEmpty());
        assertTrue(config.auth().isEmpty());
        assertNotNull(config.defaultOptions());
    }

    @Test
    void configuredTimeoutMustBePositiveOrUnset() {
        for (var invalid : List.of(Duration.ZERO, Duration.ofNanos(-1))) {
            assertThrows(IllegalArgumentException.class, () -> OperationOptions.withTimeout(invalid));
            assertThrows(IllegalArgumentException.class, () -> OperationOptions.builder().timeout(invalid));
        }
        assertNull(OperationOptions.withTimeout(null).timeout());
    }

    @Test
    void clientDefaultsRejectItemTtlAtBuildTime() {
        var ttl = OperationOptions.builder().ttlSeconds(60).build();
        var mixed = OperationOptions.builder().timeout(Duration.ofSeconds(2))
                .includeMetadata(true).ttlSeconds(60).build();
        for (var options : List.of(ttl, mixed)) {
            var builder = MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS).defaultOptions(options);
            var error = assertThrows(IllegalArgumentException.class, builder::build);
            assertTrue(error.getMessage().contains("ttlSeconds"));
            assertTrue(error.getMessage().contains("create() or upsert()"));
        }
    }

    @Test
    void fullConfig() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.DYNAMO)
                .connection("endpoint", "http://localhost:8000")
                .connection("region", "us-east-1")
                .auth("accessKeyId", "test")
                .auth("secretAccessKey", "secret")
                .build();

        assertEquals(ProviderId.DYNAMO, config.provider());
        assertEquals("http://localhost:8000", config.connection().get("endpoint"));
        assertEquals("us-east-1", config.connection().get("region"));
        assertEquals("test", config.auth().get("accessKeyId"));
    }

    @Test
    void configWithoutProviderThrows() {
        assertThrows(NullPointerException.class, () ->
                MulticloudDbClientConfig.builder().build());
    }

    @Test
    void serviceLoadedAdapterCanDefineItsOwnConnectionAndAuthKeys() throws Exception {
        var config = MulticloudDbClientConfig.builder().provider(FakeCapabilityGateAdapter.FAKE_PROVIDER)
                .connection("customEndpoint", "local")
                .auth("customCredential", "fixture")
                .build();
        try (var client = MulticloudDbClientFactory.create(config)) {
            assertEquals(FakeCapabilityGateAdapter.FAKE_PROVIDER, client.providerId());
        }
    }

    @Test
    void userAgentSuffixDefaultsToNull() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .build();

        assertNull(config.userAgentSuffix());
    }

    @Test
    void userAgentSuffixRoundTrip() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .userAgentSuffix("my-app/1.0")
                .build();

        assertEquals("my-app/1.0", config.userAgentSuffix());
    }

    @Test
    void userAgentSuffixAcceptsNullToClear() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .userAgentSuffix("first")
                .userAgentSuffix(null)
                .build();

        assertNull(config.userAgentSuffix());
    }

    @Test
    void userAgentSuffixAllowsPrintableAsciiAndTab() {
        String suffix = "app/1.0\t(extra info; build=abc)";
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .userAgentSuffix(suffix)
                .build();

        assertEquals(suffix, config.userAgentSuffix());
    }

    @Test
    void userAgentSuffixRejectsCarriageReturn() {
        MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> builder.userAgentSuffix("evil\rInjected: header"));
        assertTrue(ex.getMessage().contains("invalid character"));
    }

    @Test
    void userAgentSuffixRejectsLineFeed() {
        MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS);

        assertThrows(IllegalArgumentException.class,
                () -> builder.userAgentSuffix("evil\nInjected: header"));
    }

    @Test
    void userAgentSuffixRejectsNullByte() {
        MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS);

        assertThrows(IllegalArgumentException.class,
                () -> builder.userAgentSuffix("evil\u0000bytes"));
    }

    @Test
    void userAgentSuffixRejectsNonAscii() {
        MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS);

        assertThrows(IllegalArgumentException.class,
                () -> builder.userAgentSuffix("café"));
    }

    @Test
    void userAgentSuffixRejectsOversizedInput() {
        MulticloudDbClientConfig.Builder builder = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS);
        String tooLong = "a".repeat(257);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> builder.userAgentSuffix(tooLong));
        assertTrue(ex.getMessage().contains("length"));
    }

    @Test
    void userAgentSuffixAcceptsMaxLength() {
        String maxLen = "a".repeat(256);
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .userAgentSuffix(maxLen)
                .build();

        assertEquals(maxLen, config.userAgentSuffix());
    }
    // --- ChangeFeedConfig wiring (PR #84 extended retention) ---

    @Test
    void changeFeedDefaultsWhenNotSet() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .build();
        assertNotNull(config.changeFeed(),
                "changeFeed() must never return null — defaults() is the floor");
        assertSame(ChangeFeedConfig.defaults(), config.changeFeed(),
                "unset changeFeed must be the cached DEFAULTS singleton");
        assertFalse(config.changeFeed().hasExtendedRetention());
    }

    @Test
    void changeFeedRoundTrip() {
        ChangeFeedConfig cf = ChangeFeedConfig.builder()
                .extendedRetention(Duration.ofDays(7))
                .build();
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.SPANNER)
                .changeFeed(cf)
                .build();
        assertSame(cf, config.changeFeed(),
                "changeFeed() must return the exact instance the builder was given");
        assertTrue(config.changeFeed().hasExtendedRetention());
        assertEquals(Duration.ofDays(7), config.changeFeed().extendedRetention().orElseThrow());
    }

    @Test
    void changeFeedNullSetterFallsBackToDefaults() {
        MulticloudDbClientConfig config = MulticloudDbClientConfig.builder()
                .provider(ProviderId.COSMOS)
                .changeFeed(null)
                .build();
        assertSame(ChangeFeedConfig.defaults(), config.changeFeed(),
                "passing null to changeFeed() must fall back to DEFAULTS, never store null");
    }
}