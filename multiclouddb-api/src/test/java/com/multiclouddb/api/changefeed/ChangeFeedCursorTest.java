// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.api.changefeed;

import com.multiclouddb.api.MulticloudDbClient;

import com.multiclouddb.api.TestJson;

import com.multiclouddb.api.changefeed.internal.CursorToken;
import com.multiclouddb.api.changefeed.internal.CursorAnchor;
import com.multiclouddb.api.changefeed.internal.PartitionPosition;
import com.multiclouddb.api.ProviderId;
import com.multiclouddb.api.ResourceAddress;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChangeFeedCursorTest {
    private final MulticloudDbClient client = TestJson.client();

    @Test
    @DisplayName("now() returns an unhydrated sentinel with the sentinel provider id")
    void nowReturnsUnhydratedSentinel() {
        ChangeFeedCursor c = ChangeFeedCursor.now();
        assertTrue(c.isUnhydratedSentinel(),
                "now() must be classified as an unhydrated sentinel");
        assertEquals(ChangeFeedCursor.SENTINEL_PROVIDER, c.token().providerId(),
                "sentinel must carry the SENTINEL_PROVIDER id, not any real provider");
        assertNull(c.token().resource(),
                "sentinel must not carry a resource binding (bound on first read)");
        assertTrue(c.token().partitions().isEmpty(),
                "sentinel must have no partition positions");
    }

    @Test
    @DisplayName("now() returns a fresh instance each call but all are unhydrated sentinels")
    void nowReturnsFreshInstances() {
        ChangeFeedCursor a = ChangeFeedCursor.now();
        ChangeFeedCursor b = ChangeFeedCursor.now();
        assertNotSame(a, b);
        assertTrue(a.isUnhydratedSentinel() && b.isUnhydratedSentinel());
    }

    @Test
    @DisplayName("client encode/decode round-trip into an equal CursorToken")
    void clientTokenRoundTrip() {
        ChangeFeedCursor original = ChangeFeedCursor.now();
        String wire = client.encodeChangeFeedCursor(original);
        ChangeFeedCursor decoded = client.decodeChangeFeedCursor(wire);
        assertEquals(original.token().providerId(), decoded.token().providerId());
        assertEquals(original.token().anchor(), decoded.token().anchor());
        assertEquals(original.token().partitions(), decoded.token().partitions());
        assertNull(decoded.token().resource(), "sentinel must remain unbound after round-trip");
    }

    @Test
    @DisplayName("client decode on garbage raises CursorExpiredException")
    void clientDecodeGarbageThrows() {
        assertThrows(CursorExpiredException.class, () -> client.decodeChangeFeedCursor("not-a-real-token"));
    }

    @Test
    @DisplayName("constructor rejects null token")
    void constructorRejectsNull() {
        assertThrows(NullPointerException.class, () -> new ChangeFeedCursor((CursorToken) null));
    }

    @Test
    void persistencePreservesAllProviderPositionsAndDoesNotRefreshIssuedAt() {
        long issuedAt = System.currentTimeMillis() - 60_000;
        var address = new ResourceAddress("db", "collection");
        for (ProviderId provider : List.of(ProviderId.COSMOS, ProviderId.DYNAMO, ProviderId.SPANNER)) {
            for (CursorAnchor anchor : CursorAnchor.values()) {
                var state = new CursorToken(provider, address, issuedAt, anchor,
                        List.of(new PartitionPosition("p0", "@@ITER:opaque/\ud800"),
                                new PartitionPosition("p1", null)), 604_800_000);
                var cursor = new ChangeFeedCursor(state);
                String saved = client.encodeChangeFeedCursor(cursor);
                var restored = client.decodeChangeFeedCursor(saved);
                assertEquals(state, restored.token());
                assertEquals(saved, client.encodeChangeFeedCursor(restored));
                assertFalse(restored.isUnhydratedSentinel());
            }
        }
    }

    @Test
    void oldUnhydratedSentinelStillResumesAsLiveTipNotAsCheckpoint() {
        var state = new CursorToken(ChangeFeedCursor.SENTINEL_PROVIDER, null, 0,
                CursorAnchor.NOW, List.of());
        var restored = client.decodeChangeFeedCursor(client.encodeChangeFeedCursor(new ChangeFeedCursor(state)));
        assertTrue(restored.isUnhydratedSentinel());
        assertEquals(state, restored.token());
    }
}
