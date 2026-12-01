// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.multiclouddb.api.internal;

import com.multiclouddb.api.*;
import com.multiclouddb.api.changefeed.ChangeFeedCursor;
import com.multiclouddb.api.changefeed.ChangeFeedPage;
import com.multiclouddb.api.changefeed.CursorExpiredException;
import com.multiclouddb.api.changefeed.internal.CursorAnchor;
import com.multiclouddb.api.changefeed.internal.CursorToken;
import com.multiclouddb.api.changefeed.internal.PartitionPosition;
import com.multiclouddb.spi.MulticloudDbProviderClient;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultMulticloudDbClientCursorSerializationTest {
    private static final ResourceAddress ADDRESS = new ResourceAddress("db", "feed");
    private static final String SECRET = "private-application-json-detail";

    @Test
    void pairReplacementIsAtomicAndBuiltConfigurationsAreIndependent() throws Exception {
        var writes = new AtomicInteger();
        var reads = new AtomicInteger();
        Function<Object, String> writer = value -> { writes.incrementAndGet(); return TestJson.write(value); };
        BiFunction<String, Class<?>, Object> reader = (json, type) -> {
            reads.incrementAndGet();
            assertSame(Object.class, type);
            return TestJson.read(json, type);
        };
        var builder = MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO)
                .changeFeedCursorSerialization(writer, reader);
        var configured = builder.build();
        Function<Object, String> wrongWriter = value -> { throw new AssertionError("wrong writer"); };
        BiFunction<String, Class<?>, Object> wrongReader = (json, type) -> {
            throw new AssertionError("wrong reader");
        };
        assertThrows(NullPointerException.class, () -> builder.changeFeedCursorSerialization(wrongWriter, null));
        assertThrows(NullPointerException.class, () -> builder.changeFeedCursorSerialization(null, wrongReader));
        var afterInvalid = builder.build();
        builder.changeFeedCursorSerialization(wrongWriter, wrongReader);
        var provider = mock(MulticloudDbProviderClient.class);
        try (var first = new DefaultMulticloudDbClient(provider, configured);
             var second = new DefaultMulticloudDbClient(provider, afterInvalid)) {
            var sentinel = ChangeFeedCursor.now();
            String token = first.encodeChangeFeedCursor(sentinel);
            assertEquals(sentinel.token(), second.decodeChangeFeedCursor(token).token());
            assertEquals(1, writes.get());
            assertEquals(1, reads.get());
            verifyNoInteractions(provider);
        }
    }

    @Test
    void optionalCallbacksDoNotAffectInMemoryReadsAndNeverAttachToCursors() throws Exception {
        var provider = mock(MulticloudDbProviderClient.class);
        when(provider.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.CHANGE_FEED_CAP)));
        var cursor = new ChangeFeedCursor(new CursorToken(ProviderId.DYNAMO, ADDRESS,
                System.currentTimeMillis(), CursorAnchor.CONTINUING, List.of(new PartitionPosition("p", "seq"))));
        var page = new ChangeFeedPage(List.of(), cursor, false, false);
        when(provider.listCursors(ADDRESS)).thenReturn(List.of(cursor));
        when(provider.readChanges(eq(ADDRESS), same(cursor), any())).thenReturn(page);
        try (var unconfigured = new DefaultMulticloudDbClient(provider,
                MulticloudDbClientConfig.builder().provider(ProviderId.DYNAMO).build());
             var configured = TestJson.client()) {
            assertEquals(List.of(cursor), unconfigured.listCursors(ADDRESS));
            assertSame(page, unconfigured.readChanges(ADDRESS, cursor));
            IllegalStateException encode = assertThrows(IllegalStateException.class,
                    () -> unconfigured.encodeChangeFeedCursor(cursor));
            IllegalStateException decode = assertThrows(IllegalStateException.class,
                    () -> unconfigured.decodeChangeFeedCursor("e30"));
            assertTrue(encode.getMessage().contains("changeFeedCursorSerialization"));
            assertTrue(decode.getMessage().contains("changeFeedCursorSerialization"));
            // A separately configured client can encode the pure state without a provider call.
            assertEquals(cursor.token(),
                    configured.decodeChangeFeedCursor(configured.encodeChangeFeedCursor(cursor)).token());
        }
    }

    @Test
    void closedClientFailsBeforeConfigurationValidationOrCallbacks() throws Exception {
        var calls = new AtomicInteger();
        var config = MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                .changeFeedCursorSerialization(value -> {
                    calls.incrementAndGet(); return TestJson.write(value);
                }, (json, type) -> {
                    calls.incrementAndGet(); return TestJson.read(json, type);
                }).build();
        var provider = mock(MulticloudDbProviderClient.class);
        var client = new DefaultMulticloudDbClient(provider, config);
        client.close();
        for (var action : List.<org.junit.jupiter.api.function.Executable>of(
                () -> client.encodeChangeFeedCursor(null), () -> client.decodeChangeFeedCursor(null))) {
            var failure = assertThrows(MulticloudDbException.class, action);
            assertEquals(MulticloudDbErrorCategory.CLIENT_CLOSED, failure.error().category());
        }
        assertEquals(0, calls.get());
        verify(provider).close();
        verifyNoMoreInteractions(provider);
        var missing = new DefaultMulticloudDbClient(mock(MulticloudDbProviderClient.class),
                MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS).build());
        missing.close();
        assertEquals(MulticloudDbErrorCategory.CLIENT_CLOSED,
                assertThrows(MulticloudDbException.class,
                        () -> missing.decodeChangeFeedCursor(null)).error().category());
    }

    @Test
    void restoredCursorOwnsStateAndBindingIsCheckedAtReadNotDecode() throws Exception {
        var partition = new LinkedHashMap<String, Object>(Map.of("id", "p", "c", "seq"));
        var partitions = new ArrayList<>(List.of(partition));
        var graph = new LinkedHashMap<String, Object>(Map.of("v", 1, "p", "dynamo",
                "r", "db/feed", "i", System.currentTimeMillis(), "a", "CONTINUING", "s", partitions));
        var provider = mock(MulticloudDbProviderClient.class);
        when(provider.capabilities()).thenReturn(new CapabilitySet(List.of(Capability.CHANGE_FEED_CAP)));
        try (var client = new DefaultMulticloudDbClient(provider,
                MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                        .changeFeedCursorSerialization(TestJson::write, (json, type) -> graph).build())) {
            var cursor = client.decodeChangeFeedCursor("e30");
            graph.clear();
            partition.clear();
            partitions.clear();
            assertEquals(List.of(new PartitionPosition("p", "seq")), cursor.token().partitions());
            var failure = assertThrows(CursorExpiredException.class, () -> client.readChanges(ADDRESS, cursor));
            assertEquals("PROVIDER_MISMATCH", failure.error().providerDetails().get("reason"));
            verify(provider, never()).readChanges(any(), any(), any());
        }
    }

    @Test
    void callbackFailuresStaySanitizedWithoutProviderErrorWrapping() throws Exception {
        for (RuntimeException original : List.of(
                new UncheckedIOException(new IOException(SECRET)),
                new IllegalArgumentException(SECRET))) {
            original.addSuppressed(new IllegalStateException(SECRET));
            var provider = mock(MulticloudDbProviderClient.class);
            try (var client = new DefaultMulticloudDbClient(provider,
                    MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                            .changeFeedCursorSerialization(value -> { throw original; },
                                    (json, type) -> { throw original; }).build())) {
                var encode = assertThrows(IllegalStateException.class,
                        () -> client.encodeChangeFeedCursor(ChangeFeedCursor.now()));
                assertSanitized(encode);
                RuntimeException decode = original instanceof UncheckedIOException
                        ? assertThrows(CursorExpiredException.class, () -> client.decodeChangeFeedCursor("e30"))
                        : assertThrows(IllegalStateException.class, () -> client.decodeChangeFeedCursor("e30"));
                assertSanitized(decode);
                if (decode instanceof CursorExpiredException expired) {
                    assertEquals("MALFORMED", expired.error().providerDetails().get("reason"));
                    assertEquals(OperationNames.DECODE_CHANGE_FEED_CURSOR, expired.error().operation());
                }
                verifyNoInteractions(provider);
            }
        }
    }

    @Test
    void nullWriterResultAndHostileReaderContainersFailExplicitly() throws Exception {
        var hostile = new LinkedHashMap<String, Object>(Map.of("v", 1)) {
            @Override public Object get(Object key) { throw new IllegalArgumentException(SECRET); }
        };
        try (var client = new DefaultMulticloudDbClient(mock(MulticloudDbProviderClient.class),
                MulticloudDbClientConfig.builder().provider(ProviderId.COSMOS)
                        .changeFeedCursorSerialization(value -> null, (json, type) -> hostile).build())) {
            assertSanitized(assertThrows(IllegalStateException.class,
                    () -> client.encodeChangeFeedCursor(ChangeFeedCursor.now())));
            var failure = assertThrows(IllegalStateException.class, () -> client.decodeChangeFeedCursor("e30"));
            assertTrue(failure.getMessage().contains("result access"));
            assertSanitized(failure);
        }
    }

    private static void assertSanitized(Throwable failure) {
        assertFalse(failure.toString().contains(SECRET));
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
