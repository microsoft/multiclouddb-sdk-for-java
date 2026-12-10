// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.multiclouddb.conformance;

import com.multiclouddb.api.MulticloudDbClient;
import com.multiclouddb.api.MulticloudDbErrorCategory;
import com.multiclouddb.api.MulticloudDbException;
import com.multiclouddb.api.MulticloudDbKey;
import com.multiclouddb.api.ResourceAddress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static com.multiclouddb.api.OperationOutcome.FAILURE;
import static com.multiclouddb.api.OperationOutcome.NOT_FOUND;
import static com.multiclouddb.api.OperationOutcome.SUCCESS;
import static com.multiclouddb.conformance.ConformanceHarness.assertDiagnostics;
import static com.multiclouddb.conformance.ConformanceHarness.assertResponse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Point-operation contracts that require only create, read, and delete access. */
abstract class PointCrudConformanceTests {
    protected abstract MulticloudDbClient createClient();
    protected abstract ResourceAddress getAddress();

    protected MulticloudDbClient client;

    @BeforeEach
    void setUp() throws Exception {
        if (Boolean.getBoolean("packagedArtifacts")) ConformanceHarness.assertPackagedProviders();
        client = createClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (client != null) client.close();
    }

    /** Delete is idempotent; genuine cleanup failures are not suppressed. */
    protected void safeDelete(MulticloudDbKey key) {
        client.delete(getAddress(), key);
    }

    @Test @Order(3)
    @DisplayName("read miss returns a non-null response with null result and NOT_FOUND")
    void readNonExistent() {
        assertNull(assertResponse(client.read(getAddress(), uniqueKey()),
                client.providerId(), "read", NOT_FOUND), "Missing document must have a null result");
    }

    @Test @Order(4)
    @DisplayName("delete removes document")
    void deleteDocument() throws Exception {
        MulticloudDbKey key = uniqueKey();
        try (AutoCloseable cleanup = () -> safeDelete(key)) {
            client.create(getAddress(), key, Map.of("title", "To be deleted"));
            assertNotNull(client.read(getAddress(), key).result());
            assertNull(assertResponse(client.delete(getAddress(), key), client.providerId(), "delete", SUCCESS));
            assertNull(assertResponse(client.read(getAddress(), key), client.providerId(), "read", NOT_FOUND));
        }
    }

    @Test @Order(5)
    @DisplayName("delete of nonexistent key is a silent no-op (idempotent)")
    void deleteOfMissingKeyIsSilent() {
        MulticloudDbKey key = uniqueKey();
        assertNull(assertResponse(assertDoesNotThrow(() -> client.delete(getAddress(), key),
                "Delete of a nonexistent key must be silent — providers must not throw on missing"),
                client.providerId(), "delete", SUCCESS));
    }

    @Test @Order(15)
    @DisplayName("create of duplicate key throws MulticloudDbException with CONFLICT")
    void createDuplicateKeyThrowsConflict() throws Exception {
        MulticloudDbKey key = uniqueKey();
        try (AutoCloseable cleanup = () -> safeDelete(key)) {
            client.create(getAddress(), key, Map.of("title", "first"));
            MulticloudDbException ex = assertThrows(MulticloudDbException.class,
                    () -> client.create(getAddress(), key, Map.of("title", "second")),
                    "create of duplicate key must throw");
            assertEquals(MulticloudDbErrorCategory.CONFLICT, ex.error().category(),
                    "Duplicate-create must normalize to CONFLICT across providers");
            assertDiagnostics(ex.diagnostics(), client.providerId(), "create", FAILURE);
        }
    }

    private static MulticloudDbKey uniqueKey() {
        String id = "conf-point-" + UUID.randomUUID();
        return MulticloudDbKey.of(id, id);
    }
}
